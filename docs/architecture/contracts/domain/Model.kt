package dev.reminder.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@JvmInline public value class ReminderId(public val value: String)
@JvmInline public value class ContentRef(public val value: String)
public data class OccurrenceId(val series: ReminderId, val ordinal: Long)
public data class AttemptId(val occurrence: OccurrenceId, val number: Long)
public data class ActionToken(val occurrence: OccurrenceId, val revision: Long)
public data class EditToken(val series: ReminderId, val version: Long, val active: ActionToken?)
public data class TimeSnapshot(val now: Instant, val zone: ZoneId)
public data class ResponsePolicy(val retry: Duration, val defer: Duration, val grace: Duration)
public enum class Recurrence { ONCE, DAILY, WEEKDAYS, WEEKLY }
public data class Schedule(val first: LocalDateTime, val repeat: Recurrence)

public sealed interface Timing {
    public data class Calendar(val at: Instant) : Timing
    public data class Deferred(val at: Instant) : Timing
    public data class Retrying(val intended: Instant, val decided: Instant?, val retry: Instant) : Timing
    public data class Review(val missed: Instant, val resume: Instant?) : Timing
}

public sealed interface State {
    public data class Active(
        val action: ActionToken,
        val anchor: LocalDateTime,
        val coveredThrough: LocalDateTime,
        val lastAttempt: Long,
        val timing: Timing,
    ) : State
    public data object Finished : State
    public data object Deleted : State
}

public sealed interface WakeRequirement {
    public data class Due(val at: Instant) : WakeRequirement
    public data class Retry(val at: Instant) : WakeRequirement
    public data class ResumeSeries(val at: Instant) : WakeRequirement
    public enum class None : WakeRequirement { AWAITING_REVIEW, FINISHED, DELETED }
}

/** Read-only view of validated state. Construction and transitions belong to the domain. */
public sealed interface Reminder {
    public val token: EditToken
    public val content: ContentRef
    public val schedule: Schedule
    public val state: State
    public val nextWake: WakeRequirement
}

public sealed interface Fact {
    public data class Scheduled(val occurrence: OccurrenceId, val at: Instant) : Fact
    public data class AttemptRequested(val attempt: AttemptId, val intended: Instant, val decided: Instant) : Fact
    public data class Deferred(val target: ActionToken, val at: Instant) : Fact
    public data class Closed(val occurrence: OccurrenceId, val reason: EndReason) : Fact
    public data class ReviewRequired(val occurrence: OccurrenceId, val missed: Instant) : Fact
    public data class Rebased(val occurrence: OccurrenceId, val at: Instant) : Fact
    public data class DefinitionChanged(val reminder: ReminderId, val change: DefinitionChange) : Fact
}

public enum class EndReason { COMPLETED, DELETED, REPLACED }
public enum class DefinitionChange { CREATED, CONTENT_CHANGED, SCHEDULE_CHANGED, FINISHED, DELETED }
public enum class Failure {
    BLANK_TITLE, TITLE_TOO_LONG, NONEXISTENT_LOCAL_TIME, NOT_FUTURE, OUT_OF_RANGE,
    STALE_DEFINITION, STALE_OCCURRENCE, INVALID_TRANSITION, INVALID_POLICY, INVALID_SNAPSHOT
}

public sealed interface Decision {
    public data class Changed(val current: Reminder, val decidedAt: Instant, val facts: List<Fact>) : Decision
    public enum class Unchanged : Decision { NOT_DUE, ALREADY_CURRENT, NO_CHANGES }
    public data class Rejected(val failure: Failure) : Decision
}
