package dev.reminder.application

import dev.reminder.ports.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal suspend fun <T> safely(fallback: T, operation: suspend () -> T): T = try {
    operation()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    fallback
}

internal class Outbox(
    private val store: ScheduleStore,
    private val content: UnlockedContent,
    private val time: TimeSource,
    private val scheduler: AlarmScheduler,
    private val sound: SignalOutput,
    private val notifications: NotificationOutput,
    private val widget: WidgetRefresh,
    private val scope: CoroutineScope,
    private val contentLock: Mutex,
    private val diagnostics: DiagnosticSink,
) {
    private val alarmLock = Mutex()
    private val signalLock = Mutex()
    private val notificationLock = Mutex()
    private val widgetLock = Mutex()
    private val archiveLock = Mutex()

    suspend fun flush(): Unit = supervisorScope {
        val now = time.sample().now
        val pending = store.read { pending(now, 512) }.value() ?: return@supervisorScope
        if (pending.isEmpty()) return@supervisorScope
        val batches = pending.groupBy { work ->
            when (work.effect) {
                is Effect.Register, is Effect.Cancel -> alarmLock
                is Effect.Signal -> signalLock
                is Effect.Notify -> notificationLock
                Effect.RefreshWidget -> widgetLock
                else -> archiveLock
            }
        }
        batches.forEach { (lock, batch) ->
            launch {
                lock.withLock {
                    for (work in batch.sortedBy { it.effect is Effect.Cancel }) {
                        val fresh = store.read { this.work(work.key) }.value() ?: continue
                        if (fresh.availableAt > time.sample().now) continue
                        val result = safely<Applied>(Applied.Retryable) { execute(fresh.effect) }
                        acknowledge(fresh, result)
                    }
                }
            }
        }
        if (pending.size == 512) scope.launch { delay(100); flush() }
    }

    private suspend fun execute(effect: Effect): Applied = when (effect) {
        is Effect.Register -> with(effect.record) { scheduler.register(key, at, mode) }
        is Effect.Cancel -> scheduler.cancel(effect.registration)
        is Effect.Signal -> sound.apply(effect.plan)
        is Effect.Notify -> publish(effect.plan)
        Effect.RefreshWidget -> widget.refresh()
        is Effect.ExportHistory -> contentLock.withLock {
            val ce = content.current() ?: return@withLock Applied.Retryable
            val result = store.read { history(effect.slot) to findRecord(effect.slot.series)?.state }.value()
                ?: return@withLock Applied.Retryable
            val row = result.first
            when {
                row == null || result.second == SeriesState.Deleted -> Applied.Obsolete
                ce.archive(row) is StoreResult.Success -> Applied.Accepted
                else -> Applied.Retryable
            }
        }
        is Effect.EraseSeries -> contentLock.withLock {
            if (content.current()?.removeSeries(effect.series) is StoreResult.Success) Applied.Accepted else Applied.Retryable
        }
    }

    private suspend fun publish(plan: NoticePlan): Applied {
        if (plan is NoticePlan.Hide) return notifications.apply(plan, null)
        val target = (plan as NoticePlan.Show).target
        val snapshot = store.read { findRecord(target.attempt.slot.series) }
        if (snapshot !is StoreResult.Success) return Applied.Retryable
        val row = snapshot.value ?: return Applied.Obsolete
        val current = row.slot ?: return Applied.Obsolete
        if (current.key != target.button || current.lastAttempt != target.attempt.number ||
            current.timing !is StoredTiming.Retrying) return Applied.Obsolete
        val name = content.current()?.titles(setOf(row.content))?.value()?.get(row.content)
        return notifications.apply(plan, name)
    }

    private suspend fun acknowledge(work: PendingWork, result: Applied) {
        val now = time.sample().now
        val delaySeconds = 1L shl work.failures.coerceAtMost(6)
        var retry = false
        var changed = false
        val contentAvailable = content.current() != null
        val recorded = store.write {
            if (this.work(work.key) != work) return@write Transaction.Rollback(false)
            if (result == Applied.Retryable) {
                enqueue(work.copy(failures = work.failures + 1, availableAt = now.plusSeconds(delaySeconds)))
                retry = contentAvailable || work.effect !is Effect.ExportHistory && work.effect !is Effect.EraseSeries
                return@write Transaction.Commit(false)
            }
            acknowledge(work.key)
            when (val effect = work.effect) {
                is Effect.Register -> {
                    val refusal = (result as? Applied.Refused)?.reason
                    put(effect.record.copy(phase = if (refusal == null) Phase.APPLIED else Phase.FAILED, refusal = refusal))
                    if (refusal == Refusal.EXACT_ACCESS && effect.record.mode == Mode.EXACT) {
                        plan(now, exact = false)
                        changed = true
                    }
                }
                is Effect.Cancel -> forget(effect.registration)
                is Effect.ExportHistory -> archiveTransferred(effect.slot)
                else -> Unit
            }
            Transaction.Commit(true)
        }
        val registered = work.effect as? Effect.Register
        if (recorded.value() == true && registered != null && result == Applied.Accepted &&
            registered.record.mode != Mode.RECOVERY) {
            safely(Unit) {
                diagnostics.append(ObservationRecord(now, EventCode.REGISTERED, null, null, registered.record.key))
            }
        }
        if (changed || retry && work.failures < 5) scope.launch {
            if (retry) delay(delaySeconds * 1000)
            flush()
        }
    }
}
