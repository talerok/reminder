package dev.reminder.platform.signal

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.media.AudioAttributes
import android.provider.Settings
import dev.reminder.ports.*

internal val alarmAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

public interface NotificationActions {
    public fun show(target: AlertTarget): PendingIntent
    public fun answer(target: ButtonKey, defer: Boolean): PendingIntent
    public fun home(): PendingIntent
}

public class AlarmNotifications(
    private val context: Context,
    private val icon: Int,
    private val actions: NotificationActions,
) : NotificationOutput {
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))

    init {
        manager.createNotificationChannels(listOf(
            NotificationChannel(STATUS, "Работа будильника", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
            },
            NotificationChannel(VISUAL, "Полноэкранный сигнал", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
            },
            NotificationChannel(FALLBACK, "Резервные сигналы", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, alarmAttributes)
                enableVibration(true)
            },
        ))
    }

    public fun serviceStatus(): Notification = Notification.Builder(context, STATUS)
        .setSmallIcon(icon).setContentTitle("Активное напоминание")
        .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(actions.home())
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()

    public fun allowed(): Boolean = manager.areNotificationsEnabled() &&
        (manager.getNotificationChannel(VISUAL)?.importance ?: 0) > NotificationManager.IMPORTANCE_NONE

    private fun tag(attempt: AttemptKey) =
        "attempt/${attempt.slot.series.value}/${attempt.slot.ordinal}/${attempt.number}"

    @SuppressLint("MissingPermission")
    override suspend fun apply(plan: NoticePlan, title: PrivateTitle?): Applied {
        if (plan is NoticePlan.Hide) {
            manager.cancel(tag(plan.attempt), ALARM_ID)
            return Applied.Accepted
        }
        plan as NoticePlan.Show
        if (!manager.areNotificationsEnabled()) return Applied.Refused(Refusal.NOTIFICATIONS)
        val channel = if (plan.mode == NoticeMode.SERVICE) VISUAL else FALLBACK
        if (manager.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE)
            return Applied.Refused(Refusal.CHANNEL)
        val open = actions.show(plan.target)
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(icon)
            .setContentTitle(title?.text ?: "Напоминание")
            .setContentText("Без ответа повторится через 5 минут")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Готово", actions.answer(plan.target.button, false)).build())
            .addAction(Notification.Action.Builder(null, "+10 мин", actions.answer(plan.target.button, true)).build())
        if (plan.requestFullScreen) builder.setFullScreenIntent(open, true)
        return try {
            manager.notify(tag(plan.target.attempt), ALARM_ID, builder.build())
            Applied.Accepted
        } catch (_: SecurityException) {
            Applied.Refused(Refusal.NOTIFICATIONS)
        }
    }

    public fun clearLegacy() {
        manager.activeNotifications.filter { it.id == 10 }.forEach { manager.cancel(it.tag, it.id) }
    }

    public companion object {
        public const val VISUAL: String = "alarm_visual_v1"
        public const val FALLBACK: String = "reminders_v1"
        private const val STATUS = "service_status_v1"
        private const val ALARM_ID = 101
    }
}
