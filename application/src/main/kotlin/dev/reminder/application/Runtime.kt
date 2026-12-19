package dev.reminder.application

import dev.reminder.api.*
import dev.reminder.domain.Rules
import dev.reminder.ports.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex

public object RuntimeFactory : Assembly {
    override fun create(
        schedule: ScheduleStore, content: UnlockedContent, time: TimeSource,
        capabilities: CapabilityReader, scheduler: AlarmScheduler, signal: SignalOutput,
        notifications: NotificationOutput, widgetFactory: (ReadWidget) -> WidgetRefresh,
        diagnostics: DiagnosticSink,
    ): ReminderRuntime {
        val projections = Projections(schedule, content)
        val rules = Rules()
        val lock = Mutex()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val effects = Outbox(schedule, content, time, scheduler, signal, notifications,
            widgetFactory(projections.widget), scope, lock, diagnostics)
        val commands = Commands(schedule, content, rules, time, capabilities, effects, lock, scope, diagnostics)
        val recovery = Recovery(schedule, time, rules, capabilities, effects, diagnostics)
        val afterUnlock = object : UnlockedUseCases {
            override val edit = commands
            override val receipts = projections.receipts
            override val agenda = projections.agenda
            override val draft = projections.draft
            override val readiness = InspectReadiness {
                val map = capabilities.inspect()
                ReadResult.Available(Readiness(time.sample().now, Capability.entries.associateWith {
                    when (map[AccessKind.valueOf(it.name)]) {
                        AccessLevel.ALLOWED -> Availability.AVAILABLE
                        AccessLevel.LIMITED -> Availability.LIMITED
                        else -> Availability.UNKNOWN
                    }
                }, null))
            }
        }
        return object : ReminderRuntime {
            override val boot = object : BootUseCases {
                override val wake = recovery
                override val reconcile = recovery
                override val respond = commands
                override val alarm = projections.alarm
                override val widget = projections.widget
                override val report = ReportSignal { item ->
                    val attempt = item.attempt?.let {
                        AttemptKey(SlotKey(SeriesKey(it.occurrence.reminder.value), it.occurrence.ordinal), it.number)
                    }
                    safely(Unit) {
                        diagnostics.append(ObservationRecord(item.observedAt, EventCode.valueOf(item.event.name),
                            item.session?.let { SessionKey(it.id, it.generation) }, attempt))
                    }
                }
            }

            override fun unlocked(): UnlockedUseCases? = if (content.current() == null) null else afterUnlock
        }
    }
}
