package dev.reminder.api

import java.time.Instant
import java.time.LocalDateTime

@JvmInline public value class CommandId(public val value: String)
@JvmInline public value class ReminderId(public val value: String)

public data class OccurrenceId(val reminder: ReminderId, val ordinal: Long)
public data class ActionToken(val occurrence: OccurrenceId, val revision: Long)

public sealed interface EditToken {
    public data class Active(val action: ActionToken, val definitionVersion: Long) : EditToken
    public data class Finished(val reminder: ReminderId, val definitionVersion: Long) : EditToken
}

public enum class Frequency { ONCE, DAILY, WEEKDAYS, WEEKLY }
public data class ScheduleInput(val first: LocalDateTime, val frequency: Frequency)

public sealed interface Change<out T> {
    public data object Keep : Change<Nothing>
    public data class Replace<T>(val value: T) : Change<T>
}

public data class TitleText(val value: String) {
    override fun toString(): String = "TitleText(…)"
}

public data class Create(
    val id: CommandId,
    val title: TitleText,
    val schedule: ScheduleInput,
)

public data class Edit(
    val id: CommandId,
    val target: EditToken.Active,
    val title: Change<TitleText>,
    val schedule: Change<ScheduleInput>,
)

public data class Delete(val id: CommandId, val target: EditToken)
public enum class Answer { COMPLETE, DEFER }
public data class Respond(val id: CommandId, val target: ActionToken, val answer: Answer)

public enum class InputError {
    BLANK_TITLE, TITLE_TOO_LONG, NONEXISTENT_LOCAL_TIME, NOT_FUTURE, OUT_OF_RANGE
}

public sealed interface Preview {
    public data class Valid(val local: LocalDateTime, val at: Instant) : Preview
    public data class Invalid(val reason: InputError) : Preview
}

public sealed interface Rejection {
    public data class InvalidInput(val reason: InputError) : Rejection
    public enum class Conflict : Rejection {
        STALE_DEFINITION, STALE_OCCURRENCE, INVALID_TRANSITION, NOT_FOUND, COMMAND_ID_REUSED
    }
    public enum class Unavailable : Rejection { LOCKED, STORAGE, INVALID_POLICY, CORRUPT_RECORD }
}

public enum class Disposition { SAVED, RESCHEDULED, COMPLETED, DELETED, UNCHANGED }

/** Immutable receipt for the command. Current readiness is queried separately. */
public data class Receipt(
    val command: CommandId,
    val reminder: ReminderId,
    val disposition: Disposition,
    val currentAtCommit: EditToken?,
)

public sealed interface WriteResult {
    public data class Committed(val receipt: Receipt, val replayed: Boolean) : WriteResult
    public data class Rejected(val reason: Rejection) : WriteResult
    public data class OutcomeUnknown(val command: CommandId) : WriteResult
}

public interface EditReminders {
    public fun preview(schedule: ScheduleInput): Preview
    public suspend fun create(command: Create): WriteResult
    public suspend fun edit(command: Edit): WriteResult
    public suspend fun delete(command: Delete): WriteResult
}

public fun interface RespondToReminder {
    public suspend fun respond(command: Respond): WriteResult
}

public fun interface FindReceipt {
    public suspend fun find(id: CommandId): ReadResult<Receipt?>
}
