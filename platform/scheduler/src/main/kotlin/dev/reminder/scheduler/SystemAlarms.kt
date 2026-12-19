package dev.reminder.platform.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import dev.reminder.ports.Applied
import dev.reminder.ports.Mode
import dev.reminder.ports.Refusal
import dev.reminder.ports.RegistrationKey
import java.time.Instant

public class SystemAlarms(
    context: Context,
    private val open: () -> PendingIntent,
    private val pending: (String) -> PendingIntent,
) : AlarmTransport {
    private val manager = checkNotNull(context.getSystemService(AlarmManager::class.java))
    private val route = Regex("reminder://wake/v1/(exact|approximate|recovery)/([1-9][0-9]{0,18})")
    private fun intent(key: RegistrationKey) = pending("reminder://wake/v1/${key.id}/${key.generation}")

    override fun decode(route: String): WakeEnvelope? {
        val match = this.route.matchEntire(route) ?: return null
        val (id, version) = match.destructured
        return WakeEnvelope(RegistrationKey(id, version.toLongOrNull() ?: return null), Mode.valueOf(id.uppercase()))
    }

    override suspend fun register(key: RegistrationKey, at: Instant, mode: Mode): Applied {
        require(key.id == mode.name.lowercase())
        val operation = intent(key)
        if (mode == Mode.EXACT) {
            if (!manager.canScheduleExactAlarms()) return Applied.Refused(Refusal.EXACT_ACCESS)
            try {
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(at.toEpochMilli(), open()), operation)
            } catch (_: SecurityException) {
                return Applied.Refused(Refusal.EXACT_ACCESS)
            }
        } else {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), operation)
        }
        return Applied.Accepted
    }

    override suspend fun cancel(key: RegistrationKey): Applied {
        manager.cancel(intent(key))
        return Applied.Accepted
    }
}
