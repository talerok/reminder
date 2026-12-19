package dev.reminder.api

import java.time.Instant

public data class WakeKey(val registration: String, val generation: Long)

/** Entry conditions are observed by the Android host, never supplied by a button. */
public enum class WakePath { SERVICE_READY, SERVICE_REFUSED, NOTIFICATION_ONLY }

public sealed interface WakeResult {
    public data class Processed(val attemptsCreated: Int) : WakeResult
    public data object Obsolete : WakeResult
    public data object RecoveryRequired : WakeResult
}

public fun interface HandleWake {
    public suspend fun handle(key: WakeKey, path: WakePath): WakeResult
}

public enum class ReconcileReason {
    LOCKED_BOOT, UNLOCKED, BOOT, PROCESS_START, PACKAGE_REPLACED, CLOCK_CHANGED,
    ZONE_CHANGED, ACCESS_CHANGED, RECOVERY
}

public data class Reconciliation(
    val examined: Int,
    val pendingOperations: Int,
    val quarantinedRecords: Int,
    val needsContinuation: Boolean,
)

public fun interface ReconcileSchedule {
    public suspend fun reconcile(reason: ReconcileReason): ReadResult<Reconciliation>
}

public enum class Observation {
    SERVICE_STARTED, FOCUS_DENIED,
    PLAYBACK_STARTED, PLAYBACK_FAILED, SCREEN_SHOWN, SESSION_ENDED
}

public data class AttemptRef(val occurrence: OccurrenceId, val number: Long)
public data class SessionRef(val id: String, val generation: Long)

public data class SignalObservation(
    val session: SessionRef?,
    val observedAt: Instant,
    val event: Observation,
    val attempt: AttemptRef?,
)

public fun interface ReportSignal {
    public suspend fun report(observation: SignalObservation): Unit
}
