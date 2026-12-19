package dev.reminder.application

import dev.reminder.domain.Decision
import dev.reminder.domain.Fact
import dev.reminder.domain.TimeSnapshot
import dev.reminder.domain.coveredUntil
import dev.reminder.ports.*
import java.time.Instant

internal suspend fun ScheduleWrite.queue(effect: Effect, at: Instant) {
    enqueue(PendingWork(WorkKey(effect.resource(), nextGeneration()), effect, 0, at))
}

/** A wake addresses a distinct instant. A separate approximate alarm guards the earliest deadline. */
internal suspend fun ScheduleWrite.plan(now: Instant, exact: Boolean, reinstall: Boolean = false) {
    val slots = earliestDistinct(8)
    val desired = slots.associateWith { if (exact) Mode.EXACT else Mode.APPROXIMATE }
    val requests = desired.map { it.key to it.value }.toMutableList()
    // A backup already in the past would race the restored exact alarm at boot.
    if (exact && slots.isNotEmpty()) requests += maxOf(now, slots.first()).plusSeconds(120) to Mode.RECOVERY
    val current = registrations()
    val retained = mutableSetOf<RegistrationKey>()
    for ((at, mode) in requests) {
        val existing = current.firstOrNull { it.at == at && it.mode == mode && it.phase != Phase.CANCELLING }
        val key = existing?.key ?: RegistrationKey(mode.name.lowercase(), nextGeneration())
        retained += key
        if (!reinstall && existing != null && existing.phase != Phase.FAILED) continue
        val row = RegistrationRecord(key, at, mode, Phase.REQUESTED)
        put(row)
        queue(Effect.Register(row), now)
    }
    for (record in current) {
        if (record.key in retained || record.phase == Phase.CANCELLING) continue
        put(record.copy(phase = Phase.CANCELLING))
        queue(Effect.Cancel(record.key), now)
    }
}

internal suspend fun ScheduleWrite.persist(
    previous: SeriesRecord?,
    decision: Decision.Changed,
    time: TimeSnapshot,
) {
    val row = decision.current.record()
    val old = previous?.slot
    val slot = row.slot
    put(row)
    if (old?.timing is StoredTiming.Retrying && (slot?.timing !is StoredTiming.Retrying ||
            old.lastAttempt != slot.lastAttempt || old.key.slot != slot.key.slot)) {
        queue(Effect.Notify(NoticePlan.Hide(AttemptKey(old.key.slot, old.lastAttempt))), time.now)
    }
    for (fact in decision.facts) {
        when (fact) {
            is Fact.Closed -> {
                val prior = checkNotNull(previous)
                val before = checkNotNull(old)
                val closure = Closure.valueOf(fact.reason.name)
                val covered = prior.pattern.rule().coveredUntil(before.coveredThrough, time)
                close(ClosedSlot(before.key.slot, prior.content, before.anchor, covered, time.now, closure))
                queue(Effect.ExportHistory(before.key.slot), time.now)
            }
            is Fact.AttemptRequested -> {
                val current = checkNotNull(slot)
                record(AttemptRecord(AttemptKey(current.key.slot, current.lastAttempt), fact.intended, fact.decided))
            }
            else -> Unit
        }
    }
    if (row.state == SeriesState.Deleted) queue(Effect.EraseSeries(row.key), time.now)
}

/** Merge simultaneous attempts into one audio session, retaining the original expiration of each. */
internal suspend fun ScheduleWrite.signals(
    now: Instant,
    started: Set<AttemptKey> = emptySet(),
    service: Boolean = false,
    restoreNotices: Boolean = false,
    allowFullScreen: Boolean = true,
) {
    val previous = currentSession()
    val members = mutableMapOf<AttemptKey, Instant>()
    val notices = mutableListOf<AlertTarget>()
    for (key in openAlerts()) {
        val slot = findRecord(key)?.slot ?: continue
        val timing = slot.timing as? StoredTiming.Retrying ?: continue
        val attempt = AttemptKey(slot.key.slot, slot.lastAttempt)
        val expiry = if (attempt in started && service) now.plusSeconds(60) else previous?.deadlines?.get(attempt)
        if (expiry != null && expiry > now && !expiry.isAfter(now.plusSeconds(60))) members[attempt] = expiry
        if (attempt in started || restoreNotices) notices += AlertTarget(attempt, slot.key, timing.intended)
    }
    if (previous?.deadlines.orEmpty() != members) {
        val play = if (members.isEmpty()) null else SignalPlan.Play(SessionKey("reminder", nextGeneration()), members)
        setSession(play)
        val change = play ?: SignalPlan.Stop(checkNotNull(previous).session)
        queue(Effect.Signal(change), now)
    }
    val fullScreen = if (allowFullScreen) notices.firstOrNull { it.attempt in started } else null
    for (target in notices) {
        val mode = if (target.attempt in members || target.attempt !in started) NoticeMode.SERVICE else NoticeMode.SYSTEM_SOUND
        queue(Effect.Notify(NoticePlan.Show(target, mode, target == fullScreen)), now)
    }
}
