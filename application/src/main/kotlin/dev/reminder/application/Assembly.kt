package dev.reminder.application

import dev.reminder.api.EditReminders
import dev.reminder.api.FindReceipt
import dev.reminder.api.HandleWake
import dev.reminder.api.InspectReadiness
import dev.reminder.api.ObserveAgenda
import dev.reminder.api.ObserveAlarm
import dev.reminder.api.ReadDraft
import dev.reminder.api.ReadWidget
import dev.reminder.api.ReconcileSchedule
import dev.reminder.api.ReportSignal
import dev.reminder.api.RespondToReminder
import dev.reminder.ports.AlarmScheduler
import dev.reminder.ports.CapabilityReader
import dev.reminder.ports.DiagnosticSink
import dev.reminder.ports.NotificationOutput
import dev.reminder.ports.ScheduleStore
import dev.reminder.ports.SignalOutput
import dev.reminder.ports.TimeSource
import dev.reminder.ports.UnlockedContent
import dev.reminder.ports.WidgetRefresh

/** Only the composition root retains these groups. Consumers receive individual interfaces. */
public interface BootUseCases {
    public val wake: HandleWake
    public val reconcile: ReconcileSchedule
    public val respond: RespondToReminder
    public val alarm: ObserveAlarm
    public val widget: ReadWidget
    public val report: ReportSignal
}

public interface UnlockedUseCases {
    public val edit: EditReminders
    public val receipts: FindReceipt
    public val agenda: ObserveAgenda
    public val draft: ReadDraft
    public val readiness: InspectReadiness
}

public interface ReminderRuntime {
    public val boot: BootUseCases
    public fun unlocked(): UnlockedUseCases?
}

public interface Assembly {
    public fun create(
        schedule: ScheduleStore,
        content: UnlockedContent,
        time: TimeSource,
        capabilities: CapabilityReader,
        scheduler: AlarmScheduler,
        signal: SignalOutput,
        notifications: NotificationOutput,
        widgetFactory: (ReadWidget) -> WidgetRefresh,
        diagnostics: DiagnosticSink,
    ): ReminderRuntime
}
