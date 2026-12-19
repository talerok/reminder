package dev.reminder.widget

import dev.reminder.api.ActionToken
import dev.reminder.api.ReadResult
import dev.reminder.api.WidgetItem

public enum class WidgetSize { COMPACT, STANDARD, EXPANDED }
public sealed interface WidgetAction {
    public data object Open : WidgetAction
    public data object Create : WidgetAction
    public data class Complete(val token: ActionToken) : WidgetAction
    public data class Defer(val token: ActionToken) : WidgetAction
}

public interface WidgetRenderer {
    public suspend fun updateAll(item: ReadResult<WidgetItem?>): Boolean
}
