package dev.reminder

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.ports.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FailurePathTest : DeliveryFixture() {
    @Test fun failedRegistrationNeverAppearsAsScheduled() = runBlocking {
        registerResult = { Applied.Refused(Refusal.BACKGROUND_START) }
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("failed"))
        assertTrue(times.isEmpty())
        assertEquals(Registration.FAILED, engine.items().active.single().registration)
        assertTrue(db.read { registrations() }.stored().all { it.refusal == Refusal.BACKGROUND_START })
        registerResult = { Applied.Accepted }
        engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY)
        assertEquals(Registration.EXACT, engine.items().active.single().registration)
    }

    @Test fun failingContentStoreIsNeitherMissingNorSuccessfulReplay() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        val initial = create("existing")
        user.edit.create(initial)
        wrapContent = { ce -> object : ContentStore by ce {
            override suspend fun matches(key: ContentKey, title: PrivateTitle) = StoreResult.Unavailable
            override suspend fun titles(keys: Set<ContentKey>) = StoreResult.Unavailable
            override suspend fun prepare(series: SeriesKey, request: RequestKey, title: PrivateTitle) =
                Preparation.Unavailable
        } }
        assertEquals(ReadResult.Unavailable(Rejection.Unavailable.STORAGE), engine.boot.widget.read())
        assertEquals(ReadResult.Unavailable(Rejection.Unavailable.STORAGE), user.agenda.observe().first())
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.STORAGE), user.edit.create(initial))
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.STORAGE), user.edit.create(create("fail")))
        wrapContent = { it }
        assertEquals(Caption.Visible(initial.title), engine.items().active.single().caption)
    }

    @Test fun unstableProjectionStopsAfterThreeSnapshots() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("moving"))
        var reads = 0
        wrapContent = { ce -> object : ContentStore by ce {
            override suspend fun titles(keys: Set<ContentKey>): StoreResult<Map<ContentKey, PrivateTitle>> {
                reads++
                db.write { Transaction.Commit(Unit) }.stored()
                return ce.titles(keys)
            }
        } }
        assertEquals(ReadResult.Unavailable(Rejection.Unavailable.STORAGE), engine.boot.widget.read())
        assertEquals(3, reads)
    }

    @Test fun nullLookupQuarantineAndGoneSeriesReturnDifferentErrors() = runBlocking {
        val engine = runtime()
        val edit = engine.unlocked()!!.edit
        val missing = EditToken.Finished(ReminderId("absent"), 1)
        assertEquals(WriteResult.Rejected(Rejection.Conflict.NOT_FOUND), edit.delete(Delete(CommandId("missing"), missing)))
        val create = edit.create(create("quarantine")) as WriteResult.Committed
        val token = checkNotNull(create.receipt.currentAtCommit)
        db.write {
            quarantine(SeriesKey(create.receipt.reminder.value))
            Transaction.Commit(Unit)
        }.stored()
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.CORRUPT_RECORD),
            edit.delete(Delete(CommandId("bad"), token)))
        assertNull(engine.boot.widget.read().available())
    }

    @Test fun exhaustedAttemptCounterIsIsolatedWithoutAnInfiniteWakeLoop() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("overflow"))
        val row = db.read { series(page(null, 1).single()) }.stored() as Lookup.Found
        val slot = (row.record.state as SeriesState.Active).slot
        db.write {
            put(row.record.copy(state = SeriesState.Active(slot.copy(lastAttempt = Long.MAX_VALUE))))
            Transaction.Commit(Unit)
        }.stored()
        now = now.plusSeconds(60)
        val result = engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY).available()
        assertEquals(1, result.quarantinedRecords)
        assertEquals(Lookup.Corrupt, db.read { series(row.record.key) }.stored())
        assertTrue(times.isEmpty())
        assertTrue(sounds.isEmpty())
    }

    @Test fun temporaryArchiveFailureKeepsHistoryUntilRetry() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("retry"))
        val token = engine.items().active.single().token.action
        val slot = SlotKey(SeriesKey(token.occurrence.reminder.value), token.occurrence.ordinal)
        wrapContent = { ce -> object : ContentStore by ce {
            override suspend fun archive(slot: ClosedSlot) = StoreResult.Unavailable
        } }
        val result = engine.boot.respond.respond(Respond(CommandId("complete"), token, Answer.COMPLETE))
        assertTrue(result is WriteResult.Committed)
        assertEquals(Closure.COMPLETED, db.read { history(slot) }.stored()?.reason)
        assertEquals(1, db.read { pendingCount() }.stored())
        wrapContent = { it }
        now = now.plusSeconds(2)
        assertEquals(0, engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY).available().pendingOperations)
        assertNull(db.read { history(slot) }.stored())
        assertEquals(1, engine.items().finished.size)
    }

    @Test fun cancelledWriteEscapesRoomAndDoesNotAdvanceGeneration() = runBlocking {
        runtime()
        val cancellation = CancellationException("lifecycle")
        val version = db.read { snapshotVersion() }
        val next = db.write { Transaction.Rollback(nextGeneration()) }.stored()
        try {
            db.write<Unit> {
                nextGeneration()
                throw cancellation
            }
            fail("Cancellation must escape the transaction")
        } catch (_: CancellationException) {
            assertEquals(version, db.read { snapshotVersion() })
            assertEquals(next, db.write { Transaction.Commit(nextGeneration()) }.stored())
        }
    }

    @Test fun systemSoundFallbackNeverCreatesPlaybackSession() = runBlocking {
        exact = false
        val engine = runtime()
        val user = engine.unlocked()!!
        val check = user.readiness.inspect().available()
        assertEquals(Availability.LIMITED, check.capabilities[Capability.EXACT])
        assertEquals(Availability.UNKNOWN, check.capabilities[Capability.CHANNEL])
        val cmd = create("approx")
        user.edit.create(cmd)
        val (key, deadline) = times.entries.single()
        now = deadline.first
        times.remove(key)
        val wake = WakeKey(key.id, key.generation)
        assertEquals(WakeResult.Processed(1), engine.boot.wake.handle(wake, WakePath.NOTIFICATION_ONLY))
        val current = engine.boot.alarm.observe().first().available().single()
        assertNull(current.session)
        assertNull(user.draft.read(current.token.occurrence.reminder).available())
        assertEquals(NoticeMode.SYSTEM_SOUND, (notifications.single() as NoticePlan.Show).mode)
        assertTrue(sounds.isEmpty())
        assertEquals(WakeResult.Obsolete, engine.boot.wake.handle(wake, WakePath.NOTIFICATION_ONLY))
        assertEquals(now.plusSeconds(300) to Mode.APPROXIMATE, times.values.single())
        assertEquals(WriteResult.Rejected(Rejection.Conflict.INVALID_TRANSITION),
            user.edit.edit(Edit(CommandId("blocked"), engine.items().active.single().token, Change.Keep, Change.Keep)))
    }
}
