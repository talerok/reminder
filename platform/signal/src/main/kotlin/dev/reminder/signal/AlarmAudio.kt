package dev.reminder.platform.signal

import android.app.NotificationManager
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.*
import dev.reminder.ports.*
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** All player and focus callbacks are serialized on the main looper. */
public class AlarmAudio(
    private val context: Context,
    override val notifications: AlarmNotifications,
    private val finished: () -> Unit,
) : SignalAdapter {
    private val handler = Handler(Looper.getMainLooper())
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    private val vibrator = checkNotNull(context.getSystemService(VibratorManager::class.java)).defaultVibrator
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private var listener: ObservationListener? = null
    private var plan: SignalPlan.Play? = null
    private var deadlines = emptyMap<AttemptKey, Long>()
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var prepared = false
    private var paused = false
    private var foreground = false
    private val timeout = Runnable { expire() }

    override fun attach(listener: ObservationListener) { this.listener = listener }
    public fun onServiceStarted() { foreground = true }
    public fun onServiceDestroyed() {
        foreground = false
        releaseAll()
    }
    public fun isActive(): Boolean = plan != null

    override val playback: SignalOutput = SignalOutput { request ->
        withContext(Dispatchers.Main.immediate) {
            when (request) {
                is SignalPlan.Stop -> {
                    releaseIfCurrent(request.session)
                    Applied.Accepted
                }
                is SignalPlan.Play -> play(request)
            }
        }
    }

    private fun observe(event: EventCode) {
        val active = plan ?: return
        for (key in active.deadlines.keys) {
            listener?.onObservation(ObservationRecord(Instant.now(), event, active.session, key))
        }
    }

    private fun play(next: SignalPlan.Play): Applied {
        if (!foreground) return Applied.Refused(Refusal.BACKGROUND_START)
        if (!notifications.allowed()) return Applied.Refused(Refusal.NOTIFICATIONS)
        val uptime = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        deadlines = next.deadlines.mapValues { (id, end) ->
            deadlines[id] ?: uptime + (end.toEpochMilli() - now).coerceIn(0L, 60_000L)
        }.filterValues { it > uptime }
        plan = next
        if (deadlines.isEmpty()) {
            releaseAll()
            return Applied.Obsolete
        }
        expire()
        if (focus != null) return Applied.Accepted
        observe(EventCode.SERVICE_STARTED)
        if (manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            releaseAll()
            return Applied.Refused(Refusal.AUDIO_FOCUS)
        }
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(alarmAttributes)
            .setOnAudioFocusChangeListener(object : AudioManager.OnAudioFocusChangeListener {
                override fun onAudioFocusChange(change: Int) {
                    if (focus !== request) return
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> releaseAll()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            paused = true
                            if (prepared) player?.pause()
                            vibrator.cancel()
                        }
                        AudioManager.AUDIOFOCUS_GAIN -> if (paused) {
                            paused = false
                            startPrepared()
                            vibrate()
                        }
                    }
                }
            }, handler).build()
        focus = request
        val granted = runCatching { audio.requestAudioFocus(request) }.getOrNull()
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            observe(EventCode.FOCUS_DENIED)
            releaseAll()
            return Applied.Refused(Refusal.AUDIO_FOCUS)
        }
        vibrate()
        if (audio.getStreamVolume(AudioManager.STREAM_ALARM) > 0) {
            // Before the first unlock the system alarm URI can be absent or inaccessible.
            // The bundled tone needs no credential-protected storage or media provider.
            val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
            prepare(fallback = !unlocked)
        }
        return Applied.Accepted
    }

    private fun expire() {
        handler.removeCallbacks(timeout)
        val now = SystemClock.elapsedRealtime()
        deadlines = deadlines.filterValues { it > now }
        val end = deadlines.values.minOrNull()
        if (end == null) releaseAll() else handler.postDelayed(timeout, end - now)
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val pattern = VibrationEffect.createWaveform(longArrayOf(0, 400, 220, 400, 1750), 0)
        runCatching { vibrator.vibrate(pattern, alarmAttributes) }
    }

    private fun prepare(fallback: Boolean) {
        prepared = false
        player?.release()
        val candidate = MediaPlayer()
        player = candidate
        fun failed() {
            if (player !== candidate) return
            if (fallback) {
                observe(EventCode.PLAYBACK_FAILED)
                candidate.release()
                player = null
            } else prepare(true)
        }
        try {
            candidate.setAudioAttributes(alarmAttributes)
            candidate.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            if (fallback) {
                context.resources.openRawResourceFd(R.raw.reminder_chime).use {
                    candidate.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }
            } else {
                val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
                if (uri == null) {
                    candidate.release()
                    player = null
                    return
                }
                candidate.setDataSource(context, uri)
            }
            candidate.isLooping = true
            candidate.setOnPreparedListener {
                if (it === player) {
                    prepared = true
                    startPrepared()
                }
            }
            candidate.setOnErrorListener { _, _, _ -> failed(); true }
            candidate.prepareAsync()
        } catch (_: Exception) {
            failed()
        }
    }

    private fun startPrepared() {
        if (!prepared || paused || plan == null) return
        runCatching { player?.start() }
            .onSuccess { observe(EventCode.PLAYBACK_STARTED) }
            .onFailure { observe(EventCode.PLAYBACK_FAILED) }
    }

    override fun releaseIfCurrent(session: SessionKey) {
        if (plan?.session == session) releaseAll()
    }

    override fun releaseAll() {
        val active = plan != null
        handler.removeCallbacks(timeout)
        observe(EventCode.SESSION_ENDED)
        plan = null
        deadlines = emptyMap()
        prepared = false
        paused = false
        player?.release()
        player = null
        vibrator.cancel()
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
        if (active) finished()
    }
}
