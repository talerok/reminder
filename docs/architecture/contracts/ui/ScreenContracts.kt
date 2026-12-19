package dev.reminder.ui

import dev.reminder.api.ActionToken
import dev.reminder.api.Agenda
import dev.reminder.api.AlarmItem
import dev.reminder.api.Answer
import dev.reminder.api.Capability
import dev.reminder.api.CommandId
import dev.reminder.api.Draft
import dev.reminder.api.EditToken
import dev.reminder.api.Preview
import dev.reminder.api.Readiness
import dev.reminder.api.Receipt
import dev.reminder.api.Rejection
import dev.reminder.api.ReminderId
import dev.reminder.api.ScheduleInput
import dev.reminder.api.TitleText
import kotlinx.coroutines.flow.StateFlow

public interface Screen<State, in Event> {
    public val state: StateFlow<State>
    public fun accept(event: Event)
}

public sealed interface Route {
    public data object Agenda : Route
    public data class Editor(val id: ReminderId?) : Route
    public data object Diagnostics : Route
}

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

public sealed interface AgendaEvent {
    public data class Complete(val target: ActionToken) : AgendaEvent
    public data class ConfirmDelete(val target: EditToken) : AgendaEvent
    public data class Navigate(val route: Route) : AgendaEvent
    public data object RequestWidget : AgendaEvent
}

public data class AgendaState(
    val agenda: Agenda,
    val submissions: Map<ReminderId, Submission>,
)
public data class AlarmState(
    val items: List<AlarmItem>,
    val selected: ActionToken?,
    val submissions: Map<ActionToken, Submission>,
)
public data class AlarmEvent(val target: ActionToken, val answer: Answer)
public data class AccessEvent(val capability: Capability)

/** The host owns the activity and performs the Android-specific handoff. */
public interface Navigation {
    public fun show(route: Route)
    public fun openAlarm(target: ActionToken)
    public fun requestAccess(capability: Capability)
    public fun requestWidget()
}

public interface Screens {
    public fun agenda(): Screen<Load<AgendaState>, AgendaEvent>
    public fun editor(id: ReminderId?): Screen<Load<EditorState>, EditorEvent>
    public fun alarm(): Screen<Load<AlarmState>, AlarmEvent>
    public fun diagnostics(): Screen<Load<Readiness>, AccessEvent>
}
