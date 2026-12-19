package dev.reminder

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.ports.*
import dev.reminder.storage.StoragePhase
import java.time.ZoneOffset
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ResilienceTest : DeliveryFixture() {
    @Test fun committedButLostReplyIsRecoverableAcrossRestart() = runBlocking {
        wrap = { real -> object : ScheduleStore by real {
            var loseResponse = true
            override suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>): StoreResult<T> {
                val result = real.write(block)
                if (!loseResponse) return result
                loseResponse = false
                return StoreResult.CommitUnknown
            }
        } }
        val command = create("lost")
        assertEquals(WriteResult.OutcomeUnknown(command.id), runtime().unlocked()!!.edit.create(command))
        storage.close()
        storage = dev.reminder.storage.DatabaseStorage(context, prefix)
        wrap = { it }
        val engine = runtime()
        val user = engine.unlocked()!!
        val receipt = checkNotNull(user.receipts.find(command.id).available())
        assertEquals(WriteResult.Committed(receipt, true), user.edit.create(command))
        assertEquals(receipt.currentAtCommit, engine.items().active.single().token)
        assertEquals(1, times.values.count { it.second == Mode.EXACT })
        assertEquals(WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED),
            user.edit.create(command.copy(title = TitleText("other"))))
        assertEquals(WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED), user.edit.create(create("lost", 2)))
    }

    @Test fun failureAfterReceiptRollsBackScheduleQueueAndPreparedTitle() = runBlocking {
        var failWrite = true
        wrap = { real -> object : ScheduleStore by real {
            override suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>) = real.write {
                val tx = this
                block(object : ScheduleWrite by tx {
                    override suspend fun record(receipt: StoredReceipt) {
                        tx.record(receipt)
                        if (failWrite) error("simulated disk failure")
                    }
                })
            }
        } }
        val engine = runtime()
        val user = engine.unlocked()!!
        val cmd = create("rollback")
        val version = db.read { snapshotVersion() }
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.STORAGE), user.edit.create(cmd))
        assertEquals(version, db.read { snapshotVersion() })
        assertNull(user.receipts.find(cmd.id).available())
        assertTrue(storage.content.current()!!.versionsAfter(null, 10).stored().isEmpty())
        assertTrue(engine.items().active.isEmpty())
        assertEquals(0, db.read { pendingCount() }.stored())
        assertTrue(times.isEmpty())
        failWrite = false
        assertTrue(user.edit.create(cmd) is WriteResult.Committed)
    }

    @Test fun unavailableScheduleNeverLooksLikeAnEmptyAgenda() = runBlocking {
        wrap = { real -> object : ScheduleStore by real {
            override suspend fun <T> read(block: suspend ScheduleRead.() -> T) = StoreResult.Unavailable
            override suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>) = StoreResult.Unavailable
        } }
        val engine = runtime()
        val user = engine.unlocked()!!
        val error = ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
        assertEquals(error, user.agenda.observe().first())
        assertEquals(error, user.receipts.find(CommandId("x")))
        assertEquals(error, engine.boot.widget.read())
        assertEquals(error, engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY))
        assertEquals(WakeResult.RecoveryRequired, engine.boot.wake.handle(WakeKey("exact", 1), WakePath.SERVICE_READY))
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.STORAGE), user.edit.create(create("x")))
    }

    @Test fun lockedAlarmCanBeAnsweredAndHistoryWaitsForUnlock() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        user.edit.create(create("hidden"))
        locked = true
        assertNull(engine.unlocked())
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.LOCKED), user.edit.create(create("blocked")))
        assertEquals(Caption.Hidden, engine.boot.widget.read().available()!!.caption)
        engine.fire()
        val alarm = engine.boot.alarm.observe().first().available().single()
        assertEquals(Caption.Hidden, alarm.caption)
        assertNull(names.single())
        assertNotNull(alarm.session)
        assertTrue(engine.boot.respond.respond(Respond(CommandId("done"), alarm.token, Answer.COMPLETE)) is WriteResult.Committed)
        assertTrue(sounds.last() is SignalPlan.Stop)
        assertEquals(1, db.read { pendingCount() }.stored())
        locked = false
        now = now.plusSeconds(2)
        assertFalse(engine.boot.reconcile.reconcile(ReconcileReason.UNLOCKED).available().needsContinuation)
        assertEquals(Caption.Visible(TitleText("Name hidden")), engine.items().finished.single().caption)
        assertNull(engine.boot.widget.read().available())
    }

    @Test fun lostPermissionDuringRegistrationFallsBackThenRecovers() = runBlocking {
        registerResult = { if (it == Mode.EXACT) Applied.Refused(Refusal.EXACT_ACCESS) else Applied.Accepted }
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("refused"))
        withTimeout(10_000) {
            while (db.read { pendingCount() }.stored() != 0) delay(10)
        }
        assertEquals(Mode.APPROXIMATE, times.values.single().second)
        assertEquals(Registration.APPROXIMATE, engine.items().active.single().registration)
        registerResult = { Applied.Accepted }
        engine.boot.reconcile.reconcile(ReconcileReason.ACCESS_CHANGED)
        assertEquals(Registration.EXACT, engine.items().active.single().registration)
        assertEquals(setOf(Mode.EXACT, Mode.RECOVERY), times.values.map { it.second }.toSet())
    }

    @Test fun retryableFailureHasBackoffAndIsSupersededByDeletion() = runBlocking {
        registerResult = { if (it == Mode.EXACT) error("transient alarm error") else Applied.Accepted }
        val engine = runtime()
        val edit = engine.unlocked()!!.edit
        edit.create(create("transient"))
        val item = engine.items().active.single()
        assertEquals(Registration.PENDING, item.registration)
        assertTrue(db.read { pending(now, 10) }.stored().isEmpty())
        val retry = db.read { pending(now.plusSeconds(1), 10) }.stored().single()
        assertEquals(1, retry.failures)
        assertEquals(now.plusSeconds(1), retry.availableAt)
        edit.delete(Delete(CommandId("erase"), item.token))
        registerResult = { Applied.Accepted }
        now = now.plusSeconds(10)
        engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY)
        assertEquals(0, db.read { pendingCount() }.stored())
        assertTrue(times.isEmpty())
    }

    @Test fun corruptRecordDoesNotBlockNextPageOrHealthyReminder() = runBlocking {
        val engine = runtime()
        val due = now.plusSeconds(60)
        val first = due.atOffset(ZoneOffset.UTC).toLocalDateTime()
        db.write {
            repeat(130) { n ->
                val key = SeriesKey("series-" + n.toString().padStart(3, '0'))
                val slot = OpenSlot(ButtonKey(SlotKey(key, 1), 1), first, first, 0,
                    StoredTiming.Scheduled(due, false))
                put(SeriesRecord(key, if (n == 128) 0 else 1, ContentKey("missing"), Pattern(first, Rule.ONCE),
                    SeriesState.Active(slot)))
            }
            Transaction.Commit(Unit)
        }.stored()
        val result = engine.boot.reconcile.reconcile(ReconcileReason.BOOT).available()
        assertEquals(130, result.examined)
        assertEquals(1, result.quarantinedRecords)
        assertEquals(Lookup.Corrupt, db.read { series(SeriesKey("series-128")) }.stored())
        assertEquals(129, engine.items().active.size)
        assertEquals(Caption.Missing, engine.boot.widget.read().available()!!.caption)
        assertEquals(1, times.values.count { it.second == Mode.EXACT })
        engine.fire()
        assertEquals(129, (sounds.last() as SignalPlan.Play).deadlines.size)
        val shown = notifications.filterIsInstance<NoticePlan.Show>()
        assertEquals(129, shown.map { it.target.attempt }.distinct().size)
        assertEquals(1, shown.count { it.requestFullScreen })
    }

    @Test fun incompatibleDatabaseBlocksImportWithoutChangingSource() = runBlocking {
        val name = prefix + "reminder.db"
        context.openOrCreateDatabase(name, 0, null).use {
            it.execSQL("CREATE TABLE old_data(value TEXT)")
            it.execSQL("INSERT INTO old_data VALUES ('safe')")
            it.version = 42
        }
        assertEquals(StoragePhase.RECOVERY_REQUIRED, storage.openAfterUnlock())
        assertNull(storage.activeSchedule())
        assertNull(storage.content.current())
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.rawQuery("SELECT value FROM old_data", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("safe", it.getString(0))
            }
        }
    }
}
