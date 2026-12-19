package dev.reminder

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.alarm.*
import dev.reminder.api.*
import dev.reminder.platform.scheduler.WakeEnvelope
import dev.reminder.platform.signal.AlarmAudio
import dev.reminder.platform.signal.AlarmNotifications
import dev.reminder.ports.*
import dev.reminder.ui.AlarmActivity
import dev.reminder.widget.*
import java.time.Instant
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformTest {
    private val app get() = Emulator.app
    private val button = ButtonKey(SlotKey(SeriesKey("проверка"), 32), 7)
    private val attempt = AttemptKey(button.slot, 4)
    private val target = AlertTarget(attempt, button, Instant.now())

    @Before fun setup() = Emulator.checkTarget()

    @Suppress("DEPRECATION")
    @Test fun mergedManifestProtectsBootComponentsAndUserData() {
        val pm = app.packageManager
        val pkg = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        assertFalse(Manifest.permission.INTERNET in pkg.requestedPermissions.orEmpty())
        assertTrue(pkg.requestedPermissions.orEmpty().toSet().containsAll(setOf(
            Manifest.permission.SCHEDULE_EXACT_ALARM, Manifest.permission.WAKE_LOCK,
            Manifest.permission.RECEIVE_BOOT_COMPLETED, Manifest.permission.USE_FULL_SCREEN_INTENT,
            Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK)))
        assertEquals(37, app.applicationInfo.targetSdkVersion)
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val service = pm.getServiceInfo(ComponentName(app, RingService::class.java), 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, service.foregroundServiceType)
        val alarm = pm.getActivityInfo(ComponentName(app, AlarmActivity::class.java), 0)
        val receivers = listOf(ActionReceiver::class.java, AlarmReceiver::class.java,
            RestoreReceiver::class.java, ReminderWidget::class.java)
        for (info in receivers.map { pm.getReceiverInfo(ComponentName(app, it), 0) } + service + alarm) {
            assertFalse(info.name, info.exported)
            assertTrue(info.name, info.directBootAware)
        }
    }

    @Test fun parallelEntryPointsUseOneApplicationRuntime() = runBlocking {
        val engines = List(12) { async(Dispatchers.IO) { checkNotNull(app.runtime()) } }.awaitAll()
        assertTrue(engines.all { it === engines.first() })
    }

    @Test fun wakeRoutesRejectUnknownVersionsModesAndOverflow() {
        for (mode in Mode.entries) {
            val name = mode.name.lowercase()
            assertEquals(WakeEnvelope(RegistrationKey(name, Long.MAX_VALUE), mode),
                app.alarms.decode("reminder://wake/v1/$name/9223372036854775807"))
        }
        for (value in listOf("v2/exact/1", "v1/alarm/1", "v1/exact/-1", "v1/exact/01",
                "v1/exact/0", "v1/exact/9223372036854775808", "v1/exact/1?", "v1/exact/1/x")) {
            assertNull(value, app.alarms.decode("reminder://wake/$value"))
        }
    }

    @Test fun answersAreVersionedAndRequirePositiveCountersAndKnownVerbs() {
        fun parse(route: String, action: String = Intents.RESPOND) = Intents.parse(Intent(action, Uri.parse(route)))
        val token = ActionToken(OccurrenceId(ReminderId("a/b"), 3), 9)
        for (answer in Answer.entries) {
            val route = "reminder://answer/v2/a%2Fb/3/9/$answer"
            assertEquals(Respond(CommandId(route), token, answer), parse(route))
            assertNull(parse(route, Intents.WAKE))
        }
        assertNull(Intents.parse(Intent(Intents.RESPOND)))
        for (bad in listOf("v1/a/3/9/COMPLETE", "v2/a/1", "v2/%20/1/1/DEFER",
            "v2/a/0/1/DEFER", "v2/a/1/-1/DEFER", "v2/a/x/9/DEFER", "v2/a/3/9/DELETE",
            "v2/a/3/9223372036854775808/COMPLETE")) assertNull(bad, parse("reminder://answer/$bad"))
        assertNull(parse("https://answer/v2/a/3/9/DEFER"))
        assertNull(parse("reminder://other/v2/a/3/9/DEFER"))
    }

    @Test fun pendingIntentsAreImmutableAndDoNotAliasStaleActions() {
        val intents = app.intents
        val token = ActionToken(OccurrenceId(ReminderId("проверка"), 32), 7)
        val complete = intents.answer(button, false)
        val defer = intents.answer(button, true)
        assertEquals(complete, intents.widget(WidgetAction.Complete(token)))
        assertEquals(defer, intents.widget(WidgetAction.Defer(token)))
        val all = listOf(complete, defer, intents.answer(button.copy(revision = 8), false),
            intents.widget(WidgetAction.Open), intents.widget(WidgetAction.Create), intents.show(target),
            intents.wake("reminder://wake/v1/exact/1"), intents.wake("reminder://wake/v1/exact/2"), intents.legacyWake())
        assertEquals(all.size, all.toSet().size)
        assertTrue(all.all { it.isImmutable && it.creatorPackage == app.packageName })
    }

    @Test fun visualChannelIsSilentAndFallbackUsesAlarmStream() {
        val status = app.notifications.serviceStatus()
        assertTrue(status.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
        val visual = manager.getNotificationChannel(AlarmNotifications.VISUAL)
        val backup = manager.getNotificationChannel(AlarmNotifications.FALLBACK)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, visual.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, backup.importance)
        assertNull(visual.sound)
        assertNotNull(backup.sound)
        assertEquals(AudioAttributes.USAGE_ALARM, backup.audioAttributes.usage)
        assertTrue(backup.shouldVibrate())
        val access = app.access.current()
        assertEquals(AccessKind.entries.toSet(), access.keys)
        assertEquals(AccessLevel.ALLOWED, access[AccessKind.CHANNEL])
        for (kind in AccessKind.entries) assertTrue(app.access.destinations(kind).isNotEmpty())
    }

    @Test fun obsoleteBackupBroadcastDoesNotCreateAnAlarmOrService() = runBlocking {
        val runtime = checkNotNull(app.runtime())
        val key = RegistrationKey("recovery", Long.MAX_VALUE)
        val before = runtime.boot.widget.read()
        app.intents.wake("reminder://wake/v1/recovery/" + key.generation).send()
        withTimeout(5_000) {
            while (app.storage.recent().none { it.wake == key && it.code == EventCode.RECEIVED }) delay(50)
        }
        assertEquals(before, runtime.boot.widget.read())
        assertNull(app.onPlaybackFinished)
        val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
        assertTrue(manager.activeNotifications.none { it.id == 301 })
    }

    @Test fun playerRejectsBackgroundStartAndExpiredSession() = runBlocking {
        Emulator.allowNotifications()
        withContext(Dispatchers.Main) {
            var ended = 0
            val adapter = AlarmAudio(app, app.notifications) { ended++ }
            val play = SignalPlan.Play(SessionKey("expired", 1), mapOf(attempt to Instant.EPOCH))
            try {
                assertEquals(Applied.Refused(Refusal.BACKGROUND_START), adapter.playback.apply(play))
                adapter.onServiceStarted()
                assertEquals(Applied.Obsolete, adapter.playback.apply(play))
                assertFalse(adapter.isActive())
                assertEquals(Applied.Accepted, adapter.playback.apply(SignalPlan.Stop(play.session)))
                assertEquals(1, ended)
            } finally {
                adapter.onServiceDestroyed()
            }
        }
    }
}
