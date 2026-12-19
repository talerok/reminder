package dev.reminder.platform.scheduler

import dev.reminder.ports.AlarmScheduler
import dev.reminder.ports.Mode
import dev.reminder.ports.RegistrationKey

public data class WakeEnvelope(val key: RegistrationKey, val mode: Mode)

public interface AlarmTransport : AlarmScheduler {
    /** Strict decoding of the private wake route. The application still verifies its generation. */
    public fun decode(route: String): WakeEnvelope?
}
