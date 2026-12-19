package dev.reminder.platform.access

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import dev.reminder.ports.AccessKind
import dev.reminder.ports.AccessLevel

public class SystemAccess(
    private val context: Context,
    private val visual: String,
    private val fallback: String,
) : AccessAdapter {
    private val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))

    public fun blockedChannel(): String = listOf(visual, fallback).firstOrNull {
        (notifications.getNotificationChannel(it)?.importance ?: 0) < NotificationManager.IMPORTANCE_HIGH
    } ?: visual

    public fun batteryExempt(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    public fun current(): Map<AccessKind, AccessLevel> = AccessKind.entries.associateWith { kind ->
        try {
            val available = when (kind) {
                AccessKind.EXACT -> context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
                AccessKind.NOTIFICATIONS -> notifications.areNotificationsEnabled()
                AccessKind.CHANNEL -> listOf(visual, fallback).all {
                    (notifications.getNotificationChannel(it)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH
                }
                AccessKind.FULL_SCREEN -> Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()
                AccessKind.ALARM_VOLUME -> audio.getStreamVolume(AudioManager.STREAM_ALARM) > 0
                AccessKind.INTERRUPTION_FILTER -> when (notifications.currentInterruptionFilter) {
                    NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_ALARMS -> true
                    NotificationManager.INTERRUPTION_FILTER_NONE -> false
                    else -> return@associateWith AccessLevel.UNKNOWN
                }
                AccessKind.BACKGROUND -> context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == false
            }
            if (available) AccessLevel.ALLOWED else AccessLevel.LIMITED
        } catch (_: RuntimeException) {
            AccessLevel.UNKNOWN
        }
    }

    override suspend fun inspect(): Map<AccessKind, AccessLevel> = current()

    override fun destinations(kind: AccessKind): List<Destination> = when (kind) {
        AccessKind.EXACT -> listOf(Destination.EXACT_ALARMS)
        AccessKind.NOTIFICATIONS -> listOf(Destination.NOTIFICATION_PERMISSION, Destination.APPLICATION_NOTIFICATIONS)
        AccessKind.CHANNEL -> listOf(Destination.CHANNEL)
        AccessKind.FULL_SCREEN -> listOf(Destination.FULL_SCREEN)
        AccessKind.ALARM_VOLUME -> listOf(Destination.SOUND)
        AccessKind.INTERRUPTION_FILTER -> listOf(Destination.INTERRUPTION_FILTER)
        AccessKind.BACKGROUND -> listOf(Destination.APPLICATION_DETAILS, Destination.OEM_HELP)
    }
}
