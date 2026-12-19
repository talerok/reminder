package dev.reminder

import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.UserManager
import android.util.Log
import dev.reminder.alarm.Intents
import dev.reminder.alarm.RestoreReceiver
import dev.reminder.api.ReconcileReason
import dev.reminder.application.ReminderRuntime
import dev.reminder.application.RuntimeFactory
import dev.reminder.platform.access.SystemAccess
import dev.reminder.platform.scheduler.SystemAlarms
import dev.reminder.platform.signal.AlarmAudio
import dev.reminder.platform.signal.AlarmNotifications
import dev.reminder.ports.*
import dev.reminder.storage.DatabaseStorage
import dev.reminder.storage.StoragePhase
import dev.reminder.widget.DesktopWidget
import dev.reminder.widget.ReminderWidget
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ReminderApp : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
        Log.e("Reminder", "Background failure: ${error.javaClass.simpleName}")
    })
    private val bootstrap = Mutex()
    private var graph: ReminderRuntime? = null
    val storage by lazy { DatabaseStorage(this) }
    val intents by lazy { Intents(this) }
    val alarms by lazy { SystemAlarms(this, intents::home, intents::wake) }
    val notifications by lazy { AlarmNotifications(this, R.drawable.ic_alarm, intents) }
    val access by lazy { SystemAccess(this, AlarmNotifications.VISUAL, AlarmNotifications.FALLBACK) }
    val widget by lazy {
        DesktopWidget(this, ComponentName(this, ReminderWidget::class.java), dev.reminder.ui.R.drawable.sunrise, intents::widget)
    }
    var onPlaybackFinished: (() -> Unit)? = null
    val audio by lazy {
        AlarmAudio(this, notifications) { onPlaybackFinished?.invoke() }.apply {
            attach { record -> applicationScope.launch { storage.diagnostics.append(record) } }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (getSystemService(UserManager::class.java)?.isUserUnlocked == false) {
            registerReceiver(RestoreReceiver(), IntentFilter(Intent.ACTION_USER_UNLOCKED))
        }
    }

    suspend fun runtime(): ReminderRuntime? = withContext(Dispatchers.IO) {
        bootstrap.withLock {
            if (storage.content.current() == null && storage.openAfterUnlock() != StoragePhase.ACTIVE) return@withLock null
            graph ?: RuntimeFactory.create(
                checkNotNull(storage.activeSchedule()), storage.content,
                TimeSource { TimeReading(Instant.ofEpochMilli(System.currentTimeMillis()), ZoneId.systemDefault()) },
                access, alarms, audio.playback, notifications,
                widgetFactory = { query ->
                    WidgetRefresh { if (widget.updateAll(query.read())) Applied.Accepted else Applied.Retryable }
                },
                diagnostics = storage.diagnostics,
            ).also { graph = it }
        }
    }

    suspend fun restore(reason: ReconcileReason) {
        val runtime = runtime() ?: return
        val result = runtime.boot.reconcile.reconcile(reason)
        if (result is dev.reminder.api.ReadResult.Available) {
            getSystemService(AlarmManager::class.java)?.cancel(intents.legacyWake())
            notifications.clearLegacy()
        }
    }
}

internal val Context.app: ReminderApp get() = applicationContext as ReminderApp
