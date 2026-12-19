package dev.reminder

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.ports.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BootRecoveryTest : DeliveryFixture() {
    @Test fun bootReinstallsAnElapsedDeadlineAndOnlyItsReceiverStartsAnAttempt() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("during-boot"))
        val due = now.plusSeconds(60)
        times.clear()
        locked = true
        now = due.plusSeconds(150)
        val boot = engine.boot
        boot.reconcile.reconcile(ReconcileReason.LOCKED_BOOT).available()
        val key = times.entries.single { it.value.second == Mode.EXACT }.key
        assertTrue(times.getValue(key).first <= now)
        assertEquals(now.plusSeconds(120), times.values.single { it.second == Mode.RECOVERY }.first)
        assertTrue(boot.alarm.observe().first().available().isEmpty())
        assertTrue(notifications.isEmpty())
        assertTrue(sounds.isEmpty())

        // AlarmManager removes one-shot registrations when it delivers the broadcast.
        assertNotNull(times.remove(key))
        val wake = WakeKey(key.id, key.generation)
        assertEquals(WakeResult.Processed(1), boot.wake.handle(wake, WakePath.SERVICE_READY))
        val active = boot.alarm.observe().first().available().single()
        assertEquals(Caption.Hidden, active.caption)
        assertEquals(due, active.intended)
        assertEquals(now.plusSeconds(300), active.retry)
        assertEquals(now.plusSeconds(60), (sounds.single() as SignalPlan.Play).deadlines.values.single())
        assertEquals(NoticeMode.SERVICE, (notifications.single() as NoticePlan.Show).mode)
        assertEquals(WakeResult.Obsolete, boot.wake.handle(wake, WakePath.SERVICE_READY))
        assertTrue(boot.respond.respond(Respond(CommandId("confirm"), active.token, Answer.COMPLETE)) is WriteResult.Committed)
        locked = false
        now = now.plusSeconds(2)
        boot.reconcile.reconcile(ReconcileReason.UNLOCKED).available()
        boot.reconcile.reconcile(ReconcileReason.BOOT).available()
        assertTrue(engine.items().active.isEmpty())
        assertEquals(1, engine.items().finished.size)
        assertEquals(1, sounds.filterIsInstance<SignalPlan.Play>().size)
        assertTrue(times.isEmpty())
    }

    @Test fun fastUnlockCannotConsumeAnAlarmWaitingForItsReceiver() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("quick"))
        now = now.plusSeconds(65)
        times.clear()
        for (reason in listOf(ReconcileReason.LOCKED_BOOT, ReconcileReason.UNLOCKED, ReconcileReason.BOOT)) {
            engine.boot.reconcile.reconcile(reason).available()
        }
        assertTrue(notifications.isEmpty())
        val key = times.entries.single { it.value.second == Mode.EXACT }.key
        assertNotNull(times.remove(key))
        assertEquals(WakeResult.Processed(1),
            engine.boot.wake.handle(WakeKey(key.id, key.generation), WakePath.SERVICE_READY))
        assertEquals(1, sounds.size)
        assertEquals(PrivateTitle("Name quick"), names.single())
    }

    @Test fun expiredOneOffIsReviewOnlyAfterBoot() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("old"))
        val due = now.plusSeconds(60)
        now = due.plusSeconds(3601)
        times.clear()
        engine.boot.reconcile.reconcile(ReconcileReason.BOOT).available()
        assertEquals(Timing.Review(due, null), engine.items().active.single().timing)
        assertTrue(sounds.isEmpty() && notifications.isEmpty() && times.isEmpty())
    }

    @Test fun noExactPermissionKeepsSystemSoundAndApproximateRetry() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("approximate"))
        now = now.plusSeconds(64)
        exact = false
        times.clear()
        engine.boot.reconcile.reconcile(ReconcileReason.LOCKED_BOOT).available()
        assertEquals(NoticeMode.SYSTEM_SOUND, (notifications.single() as NoticePlan.Show).mode)
        assertTrue(sounds.isEmpty())
        assertEquals(now.plusSeconds(300) to Mode.APPROXIMATE, times.values.single())
    }
}
