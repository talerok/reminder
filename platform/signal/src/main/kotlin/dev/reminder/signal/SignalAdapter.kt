package dev.reminder.platform.signal

import dev.reminder.ports.NotificationOutput
import dev.reminder.ports.ObservationRecord
import dev.reminder.ports.SessionKey
import dev.reminder.ports.SignalOutput

public fun interface ObservationListener {
    public fun onObservation(record: ObservationRecord): Unit
}

public interface SignalAdapter {
    public val playback: SignalOutput
    public val notifications: NotificationOutput
    public fun attach(listener: ObservationListener)
    public fun releaseIfCurrent(session: SessionKey)
    public fun releaseAll()
}
