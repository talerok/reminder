package dev.reminder

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.ports.*
import dev.reminder.storage.DatabaseStorage
import java.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeliveryTest : DeliveryFixture() {
    @Test fun cancellingScreenDoesNotCancelStoppingSound() = runBlocking {
        val runtime = runtime()
        runtime.unlocked()!!.edit.create(create("cancel"))
        runtime.fire()
        val button = runtime.items().active.single().token.action
        stopGate = CompletableDeferred()
        val caller = launch { runtime.boot.respond.respond(Respond(CommandId("confirm"), button, Answer.COMPLETE)) }
        withTimeout(5_000) {
            stopping.await()
            caller.cancelAndJoin()
            stopGate!!.complete(Unit)
            stopped.await()
            while (storage.activeSchedule()!!.read { pendingCount() } != StoreResult.Success(0)) {
                kotlinx.coroutines.delay(10)
            }
        }
        assertTrue(runtime.items().active.isEmpty())
        assertTrue(times.isEmpty())
    }

    @Test fun fallbackWithoutServiceKeepsTheNextAttempt() = runBlocking {
        val runtime = runtime()
        runtime.unlocked()!!.edit.create(create("fallback"))
        val (key, deadline) = times.entries.single { it.value.second == Mode.EXACT }
        now = deadline.first
        times.remove(key)
        runtime.boot.wake.handle(WakeKey(key.id, key.generation), WakePath.SERVICE_REFUSED)
        assertEquals(NoticeMode.SYSTEM_SOUND, (notifications.single() as NoticePlan.Show).mode)
        assertTrue(sounds.isEmpty())
        assertEquals(now.plusSeconds(300), times.values.single { it.second == Mode.EXACT }.first)
    }

    @Test fun widgetFailureDoesNotLoseAlarmOrConfirmation() = runBlocking {
        val runtime = runtime()
        widgetFailure = true
        diagnosticFailure = true
        runtime.unlocked()!!.edit.create(create("widget"))
        assertEquals(1, times.values.count { it.second == Mode.EXACT })
        widgetFailure = false
        runtime.fire()
        val target = runtime.items().active.single().token.action
        runtime.boot.respond.respond(Respond(CommandId("finish"), target, Answer.COMPLETE))
        assertTrue(sounds.last() is SignalPlan.Stop)
        assertTrue(times.isEmpty())
    }

    @Test fun replayAfterRestartAndStaleButtons() = runBlocking {
        var runtime = runtime()
        val command = create("new")
        val receipt = runtime.unlocked()!!.edit.create(command) as WriteResult.Committed
        val first = runtime.fire()
        assertEquals(WakeResult.Obsolete, runtime.boot.wake.handle(first, WakePath.SERVICE_READY))
        val action = runtime.items().active.single().token.action
        val defer = Respond(CommandId("defer"), action, Answer.DEFER)
        val accepted = runtime.boot.respond.respond(defer) as WriteResult.Committed
        assertTrue(sounds.last() is SignalPlan.Stop)
        storage.close()
        storage = DatabaseStorage(context, prefix)
        runtime = runtime()
        now = now.plusSeconds(60)
        assertEquals(receipt.copy(replayed = true), runtime.unlocked()!!.edit.create(command))
        assertEquals(accepted.copy(replayed = true), runtime.boot.respond.respond(defer))
        assertEquals(WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED),
            runtime.boot.respond.respond(defer.copy(answer = Answer.COMPLETE)))
        assertEquals(WriteResult.Rejected(Rejection.Conflict.STALE_OCCURRENCE),
            runtime.boot.respond.respond(Respond(CommandId("old"), action, Answer.COMPLETE)))
        val saved = runtime.items().active.single()
        assertEquals(Instant.parse("2026-03-27T09:11:00Z"), (saved.timing as Timing.Scheduled).due)
    }

    @Test fun simultaneousRemindersAndAutomaticRetry() = runBlocking {
        val runtime = runtime()
        val user = runtime.unlocked()!!
        user.edit.create(create("a"))
        user.edit.create(create("b"))
        assertEquals(1, times.values.count { it.second == Mode.EXACT })
        runtime.fire()
        assertEquals(2, (sounds.last() as SignalPlan.Play).deadlines.size)
        assertEquals(1, notifications.filterIsInstance<NoticePlan.Show>().count { it.requestFullScreen })
        val token = runtime.items().active.first().token.action
        runtime.fire()
        assertEquals(4, notifications.filterIsInstance<NoticePlan.Show>().map { it.target.attempt }.distinct().size)
        val one = async { runtime.boot.respond.respond(Respond(CommandId("1"), token, Answer.COMPLETE)) }
        val two = async { runtime.boot.respond.respond(Respond(CommandId("2"), token, Answer.DEFER)) }
        assertEquals(1, listOf(one.await(), two.await()).count { it is WriteResult.Committed })
        assertEquals(1, (sounds.last() as SignalPlan.Play).deadlines.size)
    }

    @Test fun windowRecoveryAndPermissionLoss() = runBlocking {
        val runtime = runtime()
        for (i in 1..9) runtime.unlocked()!!.edit.create(create(i.toString(), i.toLong()))
        assertEquals(8, times.values.count { it.second == Mode.EXACT })
        assertEquals(1, times.values.count { it.second == Mode.RECOVERY })
        runtime.fire()
        assertTrue(times.values.any { it.first == Instant.parse("2026-03-27T09:09:00Z") })
        exact = false
        runtime.boot.reconcile.reconcile(ReconcileReason.ACCESS_CHANGED)
        assertEquals(setOf(Mode.APPROXIMATE), times.values.map { it.second }.toSet())
    }

    @Test fun transactionRollbackIsAtomic() = runBlocking {
        runtime()
        val db = storage.activeSchedule()!!
        val before = db.read { snapshotVersion() }
        val work = PendingWork(WorkKey(Resource.Widget, 55), Effect.RefreshWidget, 0, now)
        db.write {
            enqueue(work)
            Transaction.Rollback(Unit)
        }
        assertEquals(before, db.read { snapshotVersion() })
        assertEquals(StoreResult.Success(null), db.read { work(work.key) })
    }

    @Test fun importKeepsAnchorAndDeferral() = runBlocking {
        context.openOrCreateDatabase(prefix + "reminder.db", Context.MODE_PRIVATE, null).use {
            it.execSQL("""CREATE TABLE reminders (id TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,
                atMillis INTEGER NOT NULL, recurrence TEXT NOT NULL, status TEXT NOT NULL,
                revision INTEGER NOT NULL, anchor TEXT NOT NULL, snoozed INTEGER NOT NULL,retryMillis INTEGER)""")
            it.execSQL("""INSERT INTO reminders VALUES ('legacy','Reminder',?,'DAILY','SCHEDULED',4,
                '2026-03-27T09:00',1,NULL)""", arrayOf(now.plusSeconds(600).toEpochMilli()))
            it.version = 1
        }
        val runtime = runtime()
        val user = runtime.unlocked()!!
        val item = runtime.items().active.single()
        assertEquals("Reminder", (item.caption as Caption.Visible).title.value)
        assertEquals(4L, item.token.action.revision)
        user.edit.edit(Edit(CommandId("rename"), item.token, Change.Replace(TitleText("Updated")), Change.Keep))
        val updated = runtime.items().active.single()
        assertEquals(Timing.Scheduled(now.plusSeconds(600), true), updated.timing)
        runtime.boot.respond.respond(Respond(CommandId("ok"), updated.token.action, Answer.COMPLETE))
        assertEquals(Timing.Scheduled(now.plusSeconds(86400), false), runtime.items().active.single().timing)
    }
}
