package dev.reminder.alarm

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import dev.reminder.app
import dev.reminder.api.WakeKey
import dev.reminder.api.WakePath
import kotlinx.coroutines.*

internal class RingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var starts = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val route = intent?.dataString.orEmpty()
        val envelope = app.alarms.decode(route)
        if (envelope == null) {
            Handoff.release(route)
            finishIfIdle()
            return START_NOT_STICKY
        }
        starts++
        app.onPlaybackFinished = ::finishIfIdle
        val path = try {
            startForeground(301, app.notifications.serviceStatus(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            app.audio.onServiceStarted()
            WakePath.SERVICE_READY
        } catch (e: RuntimeException) {
            Log.w("Reminder", "Foreground failed: ${e.javaClass.simpleName}")
            WakePath.SERVICE_REFUSED
        }

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.runtime()?.boot?.wake?.handle(WakeKey(envelope.key.id, envelope.key.generation), path)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("Reminder", "Wake failed: ${e.javaClass.simpleName}")
            } finally {
                Handoff.release(route)
                starts--
                finishIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    private fun finishIfIdle() {
        if (starts == 0 && !app.audio.isActive()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        app.onPlaybackFinished = null
        scope.cancel()
        app.audio.onServiceDestroyed()
        super.onDestroy()
    }
}
