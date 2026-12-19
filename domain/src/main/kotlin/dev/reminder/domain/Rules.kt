package dev.reminder.domain

import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime

public sealed interface Command {
    public data class Edit(val token: EditToken, val content: ContentRef?, val schedule: Schedule?) : Command
    public data class Delete(val token: EditToken) : Command
    public data class Complete(val token: ActionToken) : Command
    public data class Defer(val token: ActionToken) : Command
    public data object Advance : Command
    public data object Rebase : Command
    /** Recalculate deadlines and missed slots. The actual wake owns any new attempt. */
    public data object RestoreSchedule : Command
}

private class Invalid(val reason: Failure) : RuntimeException()
private fun reject(reason: Failure): Nothing = throw Invalid(reason)
private fun Long.increment(): Long = Math.addExact(this, 1)
private fun LocalDateTime.instant(time: TimeSnapshot) = atZone(time.zone).toInstant()

private data class Aggregate(
    override val token: EditToken,
    override val content: ContentRef,
    override val schedule: Schedule,
    override val state: State,
) : Reminder {
    override val nextWake: WakeRequirement
        get() = when (val current = state) {
            State.Deleted -> WakeRequirement.None.DELETED
            State.Finished -> WakeRequirement.None.FINISHED
            is State.Active -> when (val t = current.timing) {
                is Timing.Calendar -> WakeRequirement.Due(t.at)
                is Timing.Deferred -> WakeRequirement.Due(t.at)
                is Timing.Retrying -> WakeRequirement.Retry(t.retry)
                is Timing.Review -> t.resume?.let(WakeRequirement::ResumeSeries) ?: WakeRequirement.None.AWAITING_REVIEW
            }
        }
}

public class Rules(
    private val policy: ResponsePolicy = ResponsePolicy(
        Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofHours(1),
    ),
) {
    public fun normalizeTitle(raw: String): String = raw.replace('\n', ' ').replace('\r', ' ').trim()

    public fun validateTitle(raw: String): Failure? = when (normalizeTitle(raw).length) {
        0 -> Failure.BLANK_TITLE
        in 1..120 -> null
        else -> Failure.TITLE_TOO_LONG
    }

    private inline fun attempt(block: () -> Decision): Decision = try {
        if (policy.retry <= Duration.ZERO || policy.defer <= Duration.ZERO || policy.grace.isNegative) {
            reject(Failure.INVALID_POLICY)
        }
        block()
    } catch (e: Invalid) {
        Decision.Rejected(e.reason)
    } catch (_: DateTimeException) {
        Decision.Rejected(Failure.OUT_OF_RANGE)
    } catch (_: ArithmeticException) {
        Decision.Rejected(Failure.OUT_OF_RANGE)
    }

    public fun restore(
        id: ReminderId, version: Long, content: ContentRef, schedule: Schedule, state: State,
    ): Reminder? {
        if (version <= 0 || id.value.isBlank() || content.value.isBlank()) return null
        val open = state as? State.Active
        if (open != null) {
            val a = open.action
            if (a.occurrence.series != id || a.occurrence.ordinal < 1 || a.revision < 1 ||
                open.lastAttempt < 0 || open.coveredThrough < open.anchor || open.anchor < schedule.first) return null
            if (listOf(open.anchor, open.coveredThrough).any {
                    it.toLocalTime() != schedule.first.toLocalTime() || schedule.align(it) != it ||
                        (schedule.repeat == Recurrence.ONCE && it != schedule.first)
                }) return null
            val t = open.timing
            if (t is Timing.Retrying && open.lastAttempt == 0L) return null
            if (t is Timing.Review && (t.resume == null) != (schedule.repeat == Recurrence.ONCE)) return null
        }
        if (state == State.Finished && schedule.repeat != Recurrence.ONCE) return null
        return Aggregate(EditToken(id, version, open?.action), content, schedule, state)
    }

    private fun first(input: Schedule, time: TimeSnapshot): Schedule {
        val slot = input.align(input.first.withNano(0).withSecond(0))
        if (time.zone.rules.getValidOffsets(slot).isEmpty()) reject(Failure.NONEXISTENT_LOCAL_TIME)
        if (slot.instant(time) <= time.now) reject(Failure.NOT_FUTURE)
        slot.instant(time).toEpochMilli()
        return input.copy(first = slot)
    }

    private fun scheduled(id: OccurrenceId, at: LocalDateTime, time: TimeSnapshot) =
        State.Active(ActionToken(id, 1), at, at, 0, Timing.Calendar(at.instant(time)))

    public fun create(id: ReminderId, content: ContentRef, input: Schedule, time: TimeSnapshot): Decision = attempt {
        val rule = first(input, time)
        val active = scheduled(OccurrenceId(id, 1), rule.first, time)
        val current = restore(id, 1, content, rule, active) ?: reject(Failure.INVALID_SNAPSHOT)
        Decision.Changed(current, time.now, listOf(
            Fact.DefinitionChanged(id, DefinitionChange.CREATED),
            Fact.Scheduled(active.action.occurrence, rule.first.instant(time)),
        ))
    }

    public fun decide(current: Reminder, command: Command, time: TimeSnapshot): Decision = attempt {
        val old = current as Aggregate
        val token = old.token
        val id = token.series
        val active = old.state as? State.Active
        val edit = when (command) {
            is Command.Edit -> command.token
            is Command.Delete -> command.token
            else -> null
        }
        if (edit != null && (token.version != edit.version || id != edit.series)) reject(Failure.STALE_DEFINITION)
        val expected = when (command) {
            is Command.Complete -> command.token
            is Command.Defer -> command.token
            is Command.Edit, is Command.Delete -> edit?.active
            else -> token.active
        }
        if (expected != token.active) reject(Failure.STALE_OCCURRENCE)
        if (old.state == State.Deleted) reject(Failure.INVALID_TRANSITION)
        if (command is Command.Delete) {
            val facts = buildList {
                active?.let { add(Fact.Closed(it.action.occurrence, EndReason.DELETED)) }
                add(Fact.DefinitionChanged(id, DefinitionChange.DELETED))
            }
            return@attempt Decision.Changed(old.copy(
                token = EditToken(id, token.version.increment(), null), state = State.Deleted,
            ), time.now, facts)
        }
        val slot = active ?: reject(Failure.INVALID_TRANSITION)
        val action = slot.action
        val occurrence = action.occurrence
        fun nextId() = occurrence.copy(ordinal = occurrence.ordinal.increment())
        fun revised() = action.copy(revision = action.revision.increment())
        var rule = old.schedule
        var content = old.content
        var version = token.version
        val facts = mutableListOf<Fact>()
        val state = when (command) {
            is Command.Edit -> {
                if (slot.timing !is Timing.Calendar && slot.timing !is Timing.Deferred) reject(Failure.INVALID_TRANSITION)
                if (command.content != null && content != command.content) {
                    content = command.content
                    facts += Fact.DefinitionChanged(id, DefinitionChange.CONTENT_CHANGED)
                }
                val replace = command.schedule != null &&
                    (command.schedule != rule || slot.timing is Timing.Deferred)
                if (!replace && facts.isEmpty()) return@attempt Decision.Unchanged.NO_CHANGES
                version = version.increment()
                if (replace) {
                    rule = first(checkNotNull(command.schedule), time)
                    val replacement = scheduled(nextId(), rule.first, time)
                    facts += Fact.Closed(occurrence, EndReason.REPLACED)
                    facts += Fact.DefinitionChanged(id, DefinitionChange.SCHEDULE_CHANGED)
                    facts += Fact.Scheduled(replacement.action.occurrence, rule.first.instant(time))
                    replacement
                } else slot.copy(action = revised())
            }
            is Command.Complete -> {
                facts += Fact.Closed(occurrence, EndReason.COMPLETED)
                if (rule.repeat == Recurrence.ONCE) {
                    facts += Fact.DefinitionChanged(id, DefinitionChange.FINISHED)
                    State.Finished
                } else {
                    val next = rule.next(slot.coveredThrough, time)
                    val future = scheduled(nextId(), next, time)
                    facts += Fact.Scheduled(future.action.occurrence, next.instant(time))
                    future
                }
            }
            is Command.Defer -> {
                val from = when (val t = slot.timing) {
                    is Timing.Calendar -> maxOf(t.at, time.now)
                    is Timing.Deferred -> maxOf(t.at, time.now)
                    else -> time.now
                }
                val at = from.plus(policy.defer)
                facts += Fact.Deferred(action, at)
                slot.copy(action = revised(), timing = Timing.Deferred(at), coveredThrough = rule.coveredUntil(slot.coveredThrough, time))
            }
            Command.Advance, Command.Rebase, Command.RestoreSchedule -> {
                val updated = advance(slot, rule, time, rebase = command != Command.Advance,
                    scheduleOnly = command == Command.RestoreSchedule, facts = facts)
                if (updated == slot) return@attempt if (command == Command.Advance) Decision.Unchanged.NOT_DUE
                    else Decision.Unchanged.ALREADY_CURRENT
                updated
            }
            is Command.Delete -> error("Handled above")
        }
        val next = state as? State.Active
        next?.wakeAt()?.toEpochMilli()
        Decision.Changed(old.copy(token = EditToken(id, version, next?.action),
            content = content, schedule = rule, state = state), time.now, facts)
    }

    private fun advance(
        slot: State.Active, rule: Schedule, time: TimeSnapshot, rebase: Boolean,
        scheduleOnly: Boolean, facts: MutableList<Fact>,
    ): State.Active {
        val id = slot.action.occurrence
        val t = slot.timing
        val oldDue = slot.wakeAt() ?: return slot
        val due = if (!rebase) oldDue else when (t) {
            is Timing.Calendar -> slot.anchor.instant(time)
            is Timing.Review -> rule.align(slot.coveredThrough.plusDays(1)).instant(time)
            is Timing.Retrying -> minOf(oldDue, time.now.plus(policy.retry))
            is Timing.Deferred -> oldDue
        }
        if (oldDue != due) facts += Fact.Rebased(id, due)
        fun retimed(): State.Active {
            if (due == oldDue) return slot
            if (t is Timing.Retrying) return slot.copy(timing = t.copy(retry = due))
            return slot.copy(action = slot.action.copy(revision = slot.action.revision.increment()),
                timing = if (t is Timing.Review) t.copy(resume = due) else Timing.Calendar(due))
        }
        if (due > time.now) return retimed()
        val through = rule.coveredUntil(slot.coveredThrough, time)
        val latest = if (time.now > due.plus(policy.grace) && through > slot.coveredThrough)
            maxOf(due, through.instant(time)) else due
        fun revised() = slot.action.copy(revision = slot.action.revision.increment())
        if (time.now > latest.plus(policy.grace)) {
            val resume = if (rule.repeat == Recurrence.ONCE) null else rule.next(through, time).instant(time)
            facts += Fact.ReviewRequired(id, latest)
            return slot.copy(action = revised(), timing = Timing.Review(latest, resume), coveredThrough = through)
        }
        if (scheduleOnly) return retimed()
        val n = slot.lastAttempt.increment()
        facts += Fact.AttemptRequested(AttemptId(id, n), latest, time.now)
        return slot.copy(
            action = if (t is Timing.Retrying) slot.action else revised(),
            lastAttempt = n, timing = Timing.Retrying(latest, time.now, time.now.plus(policy.retry)),
            coveredThrough = through,
        )
    }
}
