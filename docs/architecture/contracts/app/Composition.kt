package dev.reminder.host

import dev.reminder.api.ActionToken
import dev.reminder.api.Answer
import dev.reminder.api.Capability
import dev.reminder.api.CommandId
import dev.reminder.api.OccurrenceId
import dev.reminder.api.ReadWidget
import dev.reminder.api.ReminderId
import dev.reminder.api.Respond
import dev.reminder.api.WakeKey
import dev.reminder.application.Assembly
import dev.reminder.application.ReminderRuntime
import dev.reminder.platform.access.AccessAdapter
import dev.reminder.platform.scheduler.AlarmTransport
import dev.reminder.platform.scheduler.WakeEnvelope
import dev.reminder.platform.signal.SignalAdapter
import dev.reminder.ports.AccessKind
import dev.reminder.ports.Applied
import dev.reminder.ports.ButtonKey
import dev.reminder.ports.TimeSource
import dev.reminder.ports.WidgetRefresh
import dev.reminder.storage.LocalStorage
import dev.reminder.ui.Screens
import dev.reminder.widget.WidgetRenderer

internal fun WakeEnvelope.toKey(): WakeKey = WakeKey(key.id, key.generation)

internal fun ButtonKey.toCommand(id: CommandId, answer: Answer): Respond {
    val occurrence = OccurrenceId(ReminderId(slot.series.value), slot.ordinal)
    return Respond(id, ActionToken(occurrence, revision), answer)
}

internal fun Capability.toAccessKind(): AccessKind = when (this) {
    Capability.EXACT -> AccessKind.EXACT
    Capability.NOTIFICATIONS -> AccessKind.NOTIFICATIONS
    Capability.CHANNEL -> AccessKind.CHANNEL
    Capability.FULL_SCREEN -> AccessKind.FULL_SCREEN
    Capability.ALARM_VOLUME -> AccessKind.ALARM_VOLUME
    Capability.INTERRUPTION_FILTER -> AccessKind.INTERRUPTION_FILTER
    Capability.BACKGROUND -> AccessKind.BACKGROUND
}

internal interface Host {
    val runtime: ReminderRuntime
    val screens: Screens
}

internal fun assemble(
    assembly: Assembly,
    storage: LocalStorage,
    time: TimeSource,
    access: AccessAdapter,
    alarms: AlarmTransport,
    signal: SignalAdapter,
    renderer: WidgetRenderer,
): ReminderRuntime? {
    val schedule = storage.activeSchedule() ?: return null
    return assembly.create(
        schedule, storage.content, time, access, alarms, signal.playback, signal.notifications,
        widgetFactory = { query: ReadWidget ->
            WidgetRefresh {
                if (renderer.updateAll(query.read())) Applied.Accepted else Applied.Retryable
            }
        },
        diagnostics = storage.diagnostics,
    )
}
