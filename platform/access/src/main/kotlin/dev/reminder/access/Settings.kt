package dev.reminder.platform.access

import dev.reminder.ports.AccessKind
import dev.reminder.ports.CapabilityReader

public enum class Destination {
    NOTIFICATION_PERMISSION, APPLICATION_NOTIFICATIONS, CHANNEL, EXACT_ALARMS,
    FULL_SCREEN, SOUND, INTERRUPTION_FILTER, APPLICATION_DETAILS, OEM_HELP
}

public interface AccessAdapter : CapabilityReader {
    public fun destinations(kind: AccessKind): List<Destination>
}
