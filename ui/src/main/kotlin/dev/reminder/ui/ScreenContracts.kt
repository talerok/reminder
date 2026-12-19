package dev.reminder.ui

import dev.reminder.api.*

public sealed interface Load<out T> {
    public data object Loading : Load<Nothing>
    public data class Ready<T>(val value: T) : Load<T>
    public data class Error(val reason: Rejection.Unavailable) : Load<Nothing>
}

public sealed interface Submission {
    public data object Idle : Submission
    public data class Saving(val command: CommandId) : Submission
    public data class Resolving(val command: CommandId) : Submission
    public data class Refused(val reason: Rejection) : Submission
    public data class Saved(val receipt: Receipt) : Submission
}

public data class EditorState(
    val source: Draft?,
    val title: TitleText,
    val schedule: ScheduleInput,
    val scheduleEdited: Boolean,
    val preview: Preview?,
    val submission: Submission,
)

public sealed interface EditorEvent {
    public data class Rename(val title: TitleText) : EditorEvent
    public data class SetSchedule(val schedule: ScheduleInput) : EditorEvent
    public data object Save : EditorEvent
    public data object Reload : EditorEvent
}
