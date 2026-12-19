package dev.reminder.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import dev.reminder.app
import dev.reminder.api.*
import dev.reminder.application.ReminderRuntime
import dev.reminder.ports.*
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.launch

internal fun BroadcastReceiver.dispatch(context: Context, work: suspend (ReminderRuntime) -> Unit) {
    val pending = goAsync()
    context.app.applicationScope.launch {
        try {
            context.app.runtime()?.let { work(it) }
        } finally {
            pending.finish()
        }
    }
}

internal object Handoff {
    private val locks = ConcurrentHashMap<String, PowerManager.WakeLock>()

    fun acquire(context: Context, id: String) {
        val power = checkNotNull(context.getSystemService(PowerManager::class.java))
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Reminder:AlarmDelivery")
        lock.setReferenceCounted(false)
        lock.acquire(10_000L)
        locks.put(id, lock)?.let { if (it.isHeld) it.release() }
        android.os.Handler(context.mainLooper).postDelayed({ locks.remove(id, lock) }, 10_100)
    }

    fun release(id: String) {
        locks.remove(id)?.let { if (it.isHeld) it.release() }
    }
}

internal class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intents.WAKE) return
        val route = intent.dataString
        if (route == null) {
            dispatch(context) { context.app.restore(ReconcileReason.RECOVERY) }
            return
        }
        val envelope = context.app.alarms.decode(route) ?: return
        val key = WakeKey(envelope.key.id, envelope.key.generation)
        var path = WakePath.NOTIFICATION_ONLY
        if (envelope.mode == Mode.EXACT && context.app.notifications.allowed() &&
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true) {
            try {
                Handoff.acquire(context, route)
                context.startForegroundService(Intent(context, RingService::class.java).setData(intent.data))
                return
            } catch (e: RuntimeException) {
                Handoff.release(route)
                path = WakePath.SERVICE_REFUSED
                Log.w("Reminder", "Service refused: ${e.javaClass.simpleName}")
            }
        }
        dispatch(context) { runtime ->
            runtime.boot.wake.handle(key, path)
            if (path == WakePath.SERVICE_REFUSED) {
                context.app.storage.diagnostics.append(ObservationRecord(Instant.now(), EventCode.SERVICE_REFUSED, null, null, envelope.key))
            }
        }
    }
}

internal class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = Intents.parse(intent) ?: return
        dispatch(context) { runtime -> runtime.boot.respond.respond(command) }
    }
}

internal class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reason = when (intent.action) {
            Intent.ACTION_USER_UNLOCKED -> ReconcileReason.UNLOCKED
            Intent.ACTION_BOOT_COMPLETED -> ReconcileReason.BOOT
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> ReconcileReason.LOCKED_BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> ReconcileReason.PACKAGE_REPLACED
            Intent.ACTION_TIME_CHANGED -> ReconcileReason.CLOCK_CHANGED
            Intent.ACTION_TIMEZONE_CHANGED -> ReconcileReason.ZONE_CHANGED
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> ReconcileReason.ACCESS_CHANGED
            else -> return
        }
        dispatch(context) { context.app.restore(reason) }
    }
}
