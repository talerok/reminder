package dev.reminder.application

import dev.reminder.api.*
import dev.reminder.domain.*
import dev.reminder.ports.*
import kotlinx.coroutines.yield

internal class Recovery(
    private val store: ScheduleStore,
    private val time: TimeSource,
    private val rules: Rules,
    private val capabilities: CapabilityReader,
    private val outbox: Outbox,
    private val diagnostics: DiagnosticSink,
) : HandleWake, ReconcileSchedule {
    override suspend fun handle(key: WakeKey, path: WakePath): WakeResult {
        val registration = RegistrationKey(key.registration, key.generation)
        val now = time.sample().snapshot()
        safely(Unit) { diagnostics.append(ObservationRecord(now.now, EventCode.RECEIVED, null, null, registration)) }
        val exact = capabilities.inspect()[AccessKind.EXACT] == AccessLevel.ALLOWED
        var count = 0
        var first = true
        do {
            val result = store.write {
                if (first) {
                    val record = registrations().firstOrNull { it.key == registration && it.phase != Phase.CANCELLING }
                        ?: return@write Transaction.Rollback(-1)
                    forget(record.key)
                }
                val due = dueThrough(now.now, 64)
                val advanced = update(due, now, Command.Advance, path == WakePath.SERVICE_READY && exact, false,
                    allowFullScreen = count == 0)
                count += advanced.first
                plan(now.now, exact)
                queue(Effect.RefreshWidget, now.now)
                Transaction.Commit(due.size)
            }.value() ?: return WakeResult.RecoveryRequired
            if (result == -1) return WakeResult.Obsolete
            first = false
            outbox.flush()
        } while (result == 64)
        return WakeResult.Processed(count)
    }

    override suspend fun reconcile(reason: ReconcileReason): ReadResult<Reconciliation> {
        val now = time.sample().snapshot()
        val exact = capabilities.inspect()[AccessKind.EXACT] == AccessLevel.ALLOWED
        val command = when (reason) {
            // Restore the user's exact alarms, even if a deadline elapsed during boot.
            // Only the alarm receiver can hand playback to the foreground service.
            ReconcileReason.BOOT, ReconcileReason.LOCKED_BOOT, ReconcileReason.UNLOCKED ->
                if (exact) Command.RestoreSchedule else Command.Rebase
            ReconcileReason.CLOCK_CHANGED, ReconcileReason.ZONE_CHANGED, ReconcileReason.PROCESS_START ->
                Command.Rebase
            else -> Command.Advance
        }
        val restore = reason == ReconcileReason.BOOT || reason == ReconcileReason.LOCKED_BOOT ||
            reason == ReconcileReason.PACKAGE_REPLACED
        var cursor: SeriesKey? = null
        var examined = 0
        var bad = 0
        var attempts = 0
        do {
            val page = store.write {
                val ids = page(cursor, 128)
                val result = update(ids, now, command, false, restore && cursor == null,
                    allowFullScreen = attempts == 0)
                attempts += result.first
                bad += result.second
                examined += ids.size
                if (ids.size < 128) {
                    plan(now.now, exact, reinstall = reason != ReconcileReason.RECOVERY)
                    queue(Effect.RefreshWidget, now.now)
                }
                Transaction.Commit(ids)
            }.value() ?: return ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
            cursor = page.lastOrNull()
            yield()
        } while (page.size == 128)
        outbox.flush()
        val pending = store.read { pendingCount() }.value() ?: return ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
        return ReadResult.Available(Reconciliation(examined, pending, bad, pending > 0))
    }

    private suspend fun ScheduleWrite.update(
        ids: List<SeriesKey>, now: TimeSnapshot, command: Command, service: Boolean, restore: Boolean,
        allowFullScreen: Boolean,
    ): Pair<Int, Int> {
        var malformed = 0
        val started = mutableSetOf<AttemptKey>()
        for (id in ids) {
            val row = findRecord(id)
            val model = row?.domain(rules)
            if (model == null) {
                quarantine(id)
                malformed++
                continue
            }
            if (model.state !is State.Active) continue
            when (val decision = rules.decide(model, command, now)) {
                is Decision.Changed -> {
                    persist(row, decision, now)
                    for (event in decision.facts.filterIsInstance<Fact.AttemptRequested>()) {
                        started += AttemptKey(SlotKey(id, event.attempt.occurrence.ordinal), event.attempt.number)
                    }
                }
                is Decision.Rejected -> {
                    quarantine(id)
                    malformed++
                }
                is Decision.Unchanged -> Unit
            }
        }
        signals(now.now, started, service, restore, allowFullScreen)
        return started.size to malformed
    }
}
