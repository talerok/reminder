package dev.reminder.application

import dev.reminder.api.*
import dev.reminder.domain.*
import dev.reminder.ports.*
import dev.reminder.api.ReminderId as ApiId
import dev.reminder.api.ActionToken as ApiAction
import dev.reminder.api.EditToken as ApiEdit
import dev.reminder.api.OccurrenceId as ApiOccurrence
import dev.reminder.domain.ReminderId as Id
import dev.reminder.domain.ActionToken as Action
import dev.reminder.domain.EditToken as Edit
import dev.reminder.domain.OccurrenceId as Occurrence
import dev.reminder.domain.Timing as Time
import java.time.Instant

internal fun TimeReading.snapshot() = TimeSnapshot(now, zone)
internal fun Pattern.rule() = Schedule(first, Recurrence.valueOf(rule.name))
internal fun ScheduleInput.pattern() = Pattern(first, Rule.valueOf(frequency.name))
internal fun ApiAction.key() = ButtonKey(SlotKey(SeriesKey(occurrence.reminder.value), occurrence.ordinal), revision)
internal fun ButtonKey.api() = ApiAction(ApiOccurrence(ApiId(slot.series.value), slot.ordinal), revision)
internal fun ButtonKey.action() = Action(Occurrence(Id(slot.series.value), slot.ordinal), revision)
internal fun Action.key() = ButtonKey(SlotKey(SeriesKey(occurrence.series.value), occurrence.ordinal), revision)
internal fun RequestIdentity.token() = Edit(Id(series.value), checkNotNull(expectedVersion), expectedButton?.action())
internal val SeriesRecord.slot get() = (state as? SeriesState.Active)?.slot
internal fun SeriesRecord.editToken() = ApiEdit.Active(checkNotNull(slot).key.api(), definitionVersion)
internal fun StoredReceipt.toReceipt(): Receipt {
    val id = ApiId(request.series.value)
    val token = when {
        outcome == SavedOutcome.DELETED -> null
        buttonAtCommit != null -> ApiEdit.Active(checkNotNull(buttonAtCommit).api(), versionAtCommit)
        else -> ApiEdit.Finished(id, versionAtCommit)
    }
    return Receipt(CommandId(request.key.value), id, Disposition.valueOf(outcome.name), token)
}

internal fun SeriesRecord.domain(rules: Rules): Reminder? {
    val state = when (val current = state) {
        SeriesState.Finished -> State.Finished
        SeriesState.Deleted -> State.Deleted
        is SeriesState.Active -> with(current.slot) {
            val value = when (val t = timing) {
                is StoredTiming.Retrying -> Time.Retrying(t.intended, t.decided, t.retry)
                is StoredTiming.Scheduled -> if (t.deferred) Time.Deferred(t.due) else Time.Calendar(t.due)
                is StoredTiming.Review -> Time.Review(t.missed, t.resume)
            }
            State.Active(key.action(), anchor, coveredThrough, lastAttempt, value)
        }
    }
    return rules.restore(Id(key.value), definitionVersion, ContentRef(content.value), pattern.rule(), state)
}

internal fun Reminder.record(): SeriesRecord {
    val stored = when (val current = state) {
        State.Finished -> SeriesState.Finished
        State.Deleted -> SeriesState.Deleted
        is State.Active -> with(current) {
            val value = when (val t = timing) {
                is Time.Calendar -> StoredTiming.Scheduled(t.at, false)
                is Time.Deferred -> StoredTiming.Scheduled(t.at, true)
                is Time.Retrying -> StoredTiming.Retrying(t.intended, t.decided, t.retry)
                is Time.Review -> StoredTiming.Review(t.missed, t.resume)
            }
            SeriesState.Active(OpenSlot(action.key(), anchor, coveredThrough, lastAttempt, value))
        }
    }
    return SeriesRecord(SeriesKey(token.series.value), token.version, ContentKey(content.value),
        Pattern(schedule.first, Rule.valueOf(schedule.repeat.name)), stored)
}

internal fun Failure.error(): Rejection = when (this) {
    Failure.STALE_DEFINITION -> Rejection.Conflict.STALE_DEFINITION
    Failure.STALE_OCCURRENCE -> Rejection.Conflict.STALE_OCCURRENCE
    Failure.INVALID_TRANSITION -> Rejection.Conflict.INVALID_TRANSITION
    Failure.INVALID_POLICY -> Rejection.Unavailable.INVALID_POLICY
    Failure.INVALID_SNAPSHOT -> Rejection.Unavailable.CORRUPT_RECORD
    else -> Rejection.InvalidInput(InputError.valueOf(name))
}

internal fun StoredTiming.next(): Instant? = when (this) {
    is StoredTiming.Scheduled -> due
    is StoredTiming.Retrying -> retry
    is StoredTiming.Review -> resume
}

internal fun StoredTiming.api(): dev.reminder.api.Timing = when (this) {
    is StoredTiming.Scheduled -> dev.reminder.api.Timing.Scheduled(due, deferred)
    is StoredTiming.Retrying -> dev.reminder.api.Timing.AwaitingAnswer(intended, retry)
    is StoredTiming.Review -> dev.reminder.api.Timing.Review(missed, resume)
}

internal fun <T> StoreResult<T>.value(): T? = (this as? StoreResult.Success)?.value
internal suspend fun ScheduleRead.findRecord(key: SeriesKey) = (series(key) as? Lookup.Found)?.record
