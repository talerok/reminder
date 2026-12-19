package dev.reminder

import androidx.test.platform.app.InstrumentationRegistry
import dev.reminder.api.*
import dev.reminder.application.ReminderRuntime
import dev.reminder.application.RuntimeFactory
import dev.reminder.ports.*
import dev.reminder.storage.DatabaseStorage
import dev.reminder.storage.StoragePhase
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*

abstract class DeliveryFixture {
    protected val context = InstrumentationRegistry.getInstrumentation().targetContext
    protected val prefix = "integration-${UUID.randomUUID()}-"
    protected val de = context.createDeviceProtectedStorageContext()
    protected var storage = DatabaseStorage(context, prefix)
    protected var now = Instant.parse("2026-03-27T09:00:00Z")
    protected val times = mutableMapOf<RegistrationKey, Pair<Instant, Mode>>()
    protected val notifications = mutableListOf<NoticePlan>()
    protected val sounds = mutableListOf<SignalPlan>()
    protected var exact = true
    protected var widgetFailure = false
    protected var stopGate: CompletableDeferred<Unit>? = null
    protected val stopping = CompletableDeferred<Unit>()
    protected val stopped = CompletableDeferred<Unit>()

    protected var locked = false
    protected var zone = ZoneOffset.UTC
    protected var wrap: (ScheduleStore) -> ScheduleStore = { it }
    protected var wrapContent: (ContentStore) -> ContentStore = { it }
    protected var diagnosticFailure = false
    protected var onRegister: suspend (RegistrationKey) -> Unit = {}
    protected var adapterCall: () -> Unit = {}
    protected var registerResult: (Mode) -> Applied = { Applied.Accepted }
    protected val names = mutableListOf<PrivateTitle?>()
    protected val db get() = checkNotNull(storage.activeSchedule())
    protected fun <T> ReadResult<T>.available() = (this as ReadResult.Available).value
    protected fun <T> StoreResult<T>.stored() = (this as StoreResult.Success).value
    protected suspend fun runtime(): ReminderRuntime {
        assertEquals(StoragePhase.ACTIVE, storage.openAfterUnlock())
        return RuntimeFactory.create(
            wrap(db), UnlockedContent {
                adapterCall()
                if (locked) null else storage.content.current()?.let(wrapContent)
            },
            TimeSource { TimeReading(now, zone) },
            CapabilityReader { adapterCall(); mapOf(AccessKind.EXACT to if (exact) AccessLevel.ALLOWED else AccessLevel.LIMITED) },
            object : AlarmScheduler {
                override suspend fun register(key: RegistrationKey, at: Instant, mode: Mode): Applied {
                    adapterCall()
                    onRegister(key)
                    val result = registerResult(mode)
                    if (result != Applied.Accepted) return result
                    times[key] = at to mode
                    return Applied.Accepted
                }
                override suspend fun cancel(key: RegistrationKey): Applied {
                    adapterCall()
                    times.remove(key)
                    return Applied.Accepted
                }
            },
            SignalOutput {
                adapterCall()
                if (it is SignalPlan.Stop) {
                    stopping.complete(Unit)
                    stopGate?.await()
                    stopped.complete(Unit)
                }
                sounds += it
                Applied.Accepted
            },
            NotificationOutput { plan, title ->
                adapterCall()
                names += title
                notifications += plan
                Applied.Accepted
            },
            { WidgetRefresh { adapterCall(); if (widgetFailure) error("widget") else Applied.Accepted } },
            DiagnosticSink {
                adapterCall()
                if (diagnosticFailure) error("diagnostic failure")
                storage.diagnostics.append(it)
            },
        )
    }

    protected fun create(id: String, minutes: Long = 1) = Create(CommandId(id), TitleText("Name $id"),
        ScheduleInput(LocalDateTime.ofInstant(now.plusSeconds(60 * minutes), ZoneOffset.UTC), Frequency.ONCE))

    protected suspend fun ReminderRuntime.items() =
        (checkNotNull(unlocked()).agenda.observe().first() as ReadResult.Available).value

    protected suspend fun ReminderRuntime.fire(): WakeKey {
        val (key, value) = times.entries.filter { it.value.second == Mode.EXACT }.minBy { it.value.first }
        now = value.first
        times.remove(key)
        return WakeKey(key.id, key.generation).also {
            assertTrue(boot.wake.handle(it, WakePath.SERVICE_READY) is WakeResult.Processed)
        }
    }

    @After fun close() {
        stopGate?.complete(Unit)
        storage.close()
        de.deleteDatabase(prefix + "schedule.db")
        context.deleteDatabase(prefix + "content.db")
        context.deleteDatabase(prefix + "reminder.db")
    }

}
