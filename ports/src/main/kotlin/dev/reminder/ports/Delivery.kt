package dev.reminder.ports

import java.time.Instant
import java.time.ZoneId

public data class TimeReading(val now: Instant, val zone: ZoneId)
public fun interface TimeSource {
    public fun sample(): TimeReading
}

public data class RegistrationKey(val id: String, val generation: Long)
public enum class Mode { EXACT, APPROXIMATE, RECOVERY }
public enum class Phase { REQUESTED, APPLIED, FAILED, CANCELLING }

public data class RegistrationRecord(
    val key: RegistrationKey,
    val at: Instant,
    val mode: Mode,
    val phase: Phase,
    val refusal: Refusal? = null,
)

public data class SessionKey(val id: String, val generation: Long)
public data class AlertTarget(val attempt: AttemptKey, val button: ButtonKey, val intended: Instant)

public sealed interface SignalPlan {
    public data class Play(
        val session: SessionKey,
        val deadlines: Map<AttemptKey, Instant>,
    ) : SignalPlan
    public data class Stop(val session: SessionKey) : SignalPlan
}

public enum class NoticeMode { SERVICE, SYSTEM_SOUND }
public sealed interface NoticePlan {
    public data class Show(
        val target: AlertTarget,
        val mode: NoticeMode,
        val requestFullScreen: Boolean,
    ) : NoticePlan
    public data class Hide(val attempt: AttemptKey) : NoticePlan
}

/** Persistent intents contain no user-visible title and no framework object. */
public sealed interface Effect {
    public data class Register(val record: RegistrationRecord) : Effect
    public data class Cancel(val registration: RegistrationKey) : Effect
    public data class Signal(val plan: SignalPlan) : Effect
    public data class Notify(val plan: NoticePlan) : Effect
    public data object RefreshWidget : Effect
    public data class ExportHistory(val slot: SlotKey) : Effect
    public data class EraseSeries(val series: SeriesKey) : Effect
}

public sealed interface Resource {
    public data class Alarm(val key: RegistrationKey) : Resource
    public data class Notification(val key: AttemptKey) : Resource
    public data class History(val slot: SlotKey) : Resource
    public data class Erasure(val series: SeriesKey) : Resource
    public data object Speaker : Resource
    public data object Widget : Resource
}

public data class WorkKey(val resource: Resource, val generation: Long)
public data class PendingWork(
    val key: WorkKey,
    val effect: Effect,
    val failures: Int,
    val availableAt: Instant,
)

public sealed interface Applied {
    public data object Accepted : Applied
    public data object Obsolete : Applied
    public data class Refused(val reason: Refusal) : Applied
    public data object Retryable : Applied
}

public enum class Refusal { EXACT_ACCESS, NOTIFICATIONS, CHANNEL, BACKGROUND_START, AUDIO_FOCUS }

public interface AlarmScheduler {
    public suspend fun register(key: RegistrationKey, at: Instant, mode: Mode): Applied
    public suspend fun cancel(key: RegistrationKey): Applied
}

public fun interface SignalOutput {
    public suspend fun apply(plan: SignalPlan): Applied
}

public fun interface NotificationOutput {
    public suspend fun apply(plan: NoticePlan, title: PrivateTitle?): Applied
}

public fun interface WidgetRefresh {
    public suspend fun refresh(): Applied
}

public enum class AccessKind {
    EXACT, NOTIFICATIONS, CHANNEL, FULL_SCREEN, ALARM_VOLUME, INTERRUPTION_FILTER, BACKGROUND
}
public enum class AccessLevel { ALLOWED, LIMITED, UNKNOWN }

public fun interface CapabilityReader {
    public suspend fun inspect(): Map<AccessKind, AccessLevel>
}

public enum class EventCode {
    REQUESTED, REGISTERED, RECEIVED, SERVICE_STARTED, SERVICE_REFUSED, FOCUS_DENIED,
    PLAYBACK_STARTED, PLAYBACK_FAILED, SCREEN_SHOWN, SESSION_ENDED, ANSWERED
}

public data class ObservationRecord(
    val at: Instant,
    val code: EventCode,
    val session: SessionKey?,
    val attempt: AttemptKey?,
    val wake: RegistrationKey? = null,
)

public fun interface DiagnosticSink {
    public suspend fun append(record: ObservationRecord): Unit
}
