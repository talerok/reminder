package dev.reminder

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.ports.*
import dev.reminder.storage.DatabaseStorage
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConsistencyTest : DeliveryFixture() {
    private fun intercept(change: (ScheduleWrite) -> ScheduleWrite) {
        wrap = { real -> object : ScheduleStore by real {
            override suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>) =
                real.write { block(change(this)) }
        } }
    }

    @Test fun U06_preparedContentSurvivesRestartWithoutBecomingVisible() = runBlocking {
        var engine = runtime()
        engine.unlocked()!!.edit.create(create("original"))
        val item = engine.items().active.single()
        val key = SeriesKey(item.token.action.occurrence.reminder.value)
        val change = Edit(CommandId("edit"), item.token, Change.Replace(TitleText("changed")), Change.Keep)
        val prepared = storage.content.current()!!.prepare(key, RequestKey("edit"), PrivateTitle("changed"))
        storage.close()
        storage = DatabaseStorage(context, prefix)
        engine = runtime()
        assertEquals(item, engine.items().active.single())
        assertEquals(WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED),
            engine.unlocked()!!.edit.edit(change.copy(title = Change.Replace(TitleText("other")))))
        assertTrue(engine.unlocked()!!.edit.edit(change) is WriteResult.Committed)
        val row = db.read { series(key) }.stored() as Lookup.Found
        assertEquals((prepared as Preparation.Prepared).ref, row.record.content)
        assertEquals(Caption.Visible(TitleText("changed")), engine.items().active.single().caption)
    }

    @Test fun U09_alarmBetweenPrepareAndCommitInvalidatesEditorToken() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        user.edit.create(create("ring"))
        val token = engine.items().active.single().token
        wrapContent = { ce -> object : ContentStore by ce {
            override suspend fun prepare(series: SeriesKey, request: RequestKey, title: PrivateTitle): Preparation {
                val prepared = ce.prepare(series, request, title)
                engine.fire()
                return prepared
            }
        } }
        val command = Edit(CommandId("race"), token, Change.Replace(TitleText("late")), Change.Keep)
        assertEquals(WriteResult.Rejected(Rejection.Conflict.STALE_OCCURRENCE), user.edit.edit(command))
        assertEquals("Name ring", names.single()?.text)
        assertNull(user.receipts.find(command.id).available())
        assertEquals(1, storage.content.current()!!.versionsAfter(null, 5).stored().size)
    }

    @Test fun U10_lastEnqueueFailureRollsBackClosureAndAttempts() = runBlocking {
        var fail = false
        intercept { tx -> object : ScheduleWrite by tx {
            override suspend fun enqueue(work: PendingWork) {
                tx.enqueue(work)
                if (fail && work.effect == Effect.RefreshWidget) error("queue full")
            }
        } }
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("before"))
        engine.fire()
        val previous = engine.items()
        val registration = times.toMap()
        val session = db.read { currentSession() }
        val action = previous.active.single().token.action
        val answer = Respond(CommandId("answer"), action, Answer.COMPLETE)
        fail = true
        assertEquals(WriteResult.Rejected(Rejection.Unavailable.STORAGE), engine.boot.respond.respond(answer))
        assertEquals(previous, engine.items())
        assertEquals(session, db.read { currentSession() })
        assertEquals(registration, times)
        assertEquals(0, db.read { pendingCount() }.stored())
        assertNull(engine.unlocked()!!.receipts.find(answer.id).available())
        assertNull(db.read { history(SlotKey(SeriesKey(action.occurrence.reminder.value), 1)) }.stored())
        assertTrue(sounds.single() is SignalPlan.Play)
        assertTrue(notifications.single() is NoticePlan.Show)
    }

    @Test fun U11_interruptionBeforeDispatchKeepsPendingCommandsAcrossRestart() = runBlocking {
        wrap = { real -> object : ScheduleStore by real {
            override suspend fun <T> read(block: suspend ScheduleRead.() -> T) = real.read {
                val tx = this
                block(object : ScheduleRead by tx {
                    override suspend fun pending(now: java.time.Instant, limit: Int) = emptyList<PendingWork>()
                })
            }
        } }
        var engine = runtime()
        engine.unlocked()!!.edit.create(create("restart"))
        assertTrue(times.isEmpty())
        assertEquals(Registration.PENDING, engine.items().active.single().registration)
        val keys = db.read { registrations().map { it.key }.toSet() }.stored()
        storage.close()
        storage = DatabaseStorage(context, prefix)
        wrap = { it }
        engine = runtime()
        val status = engine.boot.reconcile.reconcile(ReconcileReason.PROCESS_START).available()
        assertEquals(0, status.pendingOperations)
        assertEquals(keys, times.keys)
        assertEquals(Registration.EXACT, engine.items().active.single().registration)
    }

    @Test fun U12_lostAcknowledgementReusesSameGeneration() = runBlocking {
        var lose = true
        intercept { tx -> object : ScheduleWrite by tx {
            override suspend fun acknowledge(key: WorkKey) {
                if (lose && (key.resource as? Resource.Alarm)?.key?.id == "exact") {
                    lose = false
                    error("ack failed")
                }
                tx.acknowledge(key)
            }
        } }
        val calls = mutableListOf<RegistrationKey>()
        onRegister = { if (it.id == "exact") calls.add(it) }
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("ack"))
        assertEquals(Registration.PENDING, engine.items().active.single().registration)
        val original = calls.single()
        engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY)
        assertEquals(listOf(original, original), calls)
        assertEquals(1, times.values.count { it.second == Mode.EXACT })
        assertEquals(Registration.EXACT, engine.items().active.single().registration)
    }

    @Test fun U13_lateRegistrationCannotOverwriteReschedule() = runBlocking {
        val entered = CompletableDeferred<RegistrationKey>()
        val proceed = CompletableDeferred<Unit>()
        onRegister = { key -> if (key.id == "exact" && entered.complete(key)) proceed.await() }
        val engine = runtime()
        val edit = engine.unlocked()!!.edit
        withTimeout(10_000) {
            val creating = async { edit.create(create("blocked")) }
            val old = entered.await()
            val token = engine.items().active.single().token
            val change = Edit(CommandId("move"), token, Change.Keep, Change.Replace(create("later", 30).schedule))
            val move = async { edit.edit(change) }
            try {
                while (db.read { registrationIsCancelling(old) }.stored().not()) delay(10)
            } finally {
                proceed.complete(Unit)
            }
            assertTrue(creating.await() is WriteResult.Committed)
            assertTrue(move.await() is WriteResult.Committed)
            assertFalse(times.containsKey(old))
            assertEquals(now.plusSeconds(1800), times.values.single { it.second == Mode.EXACT }.first)
            assertEquals(WakeResult.Obsolete, engine.boot.wake.handle(WakeKey(old.id, old.generation), WakePath.SERVICE_READY))
        }
    }

    private suspend fun ScheduleRead.registrationIsCancelling(key: RegistrationKey) =
        registrations().any { it.key == key && it.phase == Phase.CANCELLING }

    @Test fun U17_widgetIsReadOnlyEvenWhenSignalIsOverdue() = runBlocking {
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("widget"))
        engine.fire()
        val before = db.read { snapshotVersion() }
        now = now.plusSeconds(301)
        repeat(5) {
            val item = engine.boot.widget.read().available()!!
            assertEquals(now.minusSeconds(1), (item.timing as Timing.AwaitingAnswer).retry)
        }
        assertEquals(before, db.read { snapshotVersion() })
        assertEquals(1, notifications.size)
        assertEquals(1, sounds.size)
    }

    @Test fun U18_U19_overlappingSessionsRetainDeadlineAndIgnoreOldEnd() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        user.edit.create(create("first", 1))
        user.edit.create(create("second", 2))
        val key = times.entries.single { it.value.first == now.plusSeconds(60) }.key
        now = now.plusSeconds(80)
        times.remove(key)
        engine.boot.wake.handle(WakeKey(key.id, key.generation), WakePath.SERVICE_READY)
        val first = engine.boot.alarm.observe().first().available().single()
        engine.fire()
        val second = sounds.last() as SignalPlan.Play
        assertEquals(listOf(20L, 60L), second.deadlines.values.map { Duration.between(now, it).seconds }.sorted())
        engine.boot.report.report(SignalObservation(first.session, now, Observation.SESSION_ENDED, first.attempt))
        assertEquals(second, db.read { currentSession() }.stored())
        assertEquals(2, engine.boot.alarm.observe().first().available().size)
        now = now.plusSeconds(20)
        engine.boot.reconcile.reconcile(ReconcileReason.RECOVERY)
        assertEquals(now.plusSeconds(40), (sounds.last() as SignalPlan.Play).deadlines.values.single())
    }

    @Test fun U21_deferralBeforeUnlockKeepsOriginalAnchorAndPrivateCaption() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        val cmd = create("private")
        val created = user.edit.create(cmd) as WriteResult.Committed
        locked = true
        engine.fire()
        val item = engine.boot.alarm.observe().first().available().single()
        assertEquals(Caption.Hidden, item.caption)
        val defer = Respond(CommandId("late"), item.token, Answer.DEFER)
        assertTrue(engine.boot.respond.respond(defer) is WriteResult.Committed)
        assertEquals(Caption.Hidden, engine.boot.widget.read().available()!!.caption)
        locked = false
        engine.boot.reconcile.reconcile(ReconcileReason.UNLOCKED)
        assertTrue((engine.boot.respond.respond(defer) as WriteResult.Committed).replayed)
        val draft = user.draft.read(created.receipt.reminder).available()!!
        assertEquals(cmd.title, draft.title)
        assertEquals(cmd.schedule.first, draft.nominalSlot)
        assertEquals(now.plusSeconds(600), draft.effectiveDue)
        assertTrue(draft.deferred)
    }

    @Test fun U22_concurrentDeleteCannotResurrectArchivedContent() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        user.edit.create(create("archive"))
        val item = engine.items().active.single()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        wrapContent = { ce -> object : ContentStore by ce {
            override suspend fun archive(slot: ClosedSlot): StoreResult<Unit> {
                started.complete(Unit)
                resume.await()
                return ce.archive(slot)
            }
        } }
        withTimeout(10_000) {
            val complete = async { engine.boot.respond.respond(Respond(CommandId("done"), item.token.action, Answer.COMPLETE)) }
            started.await()
            val finished = engine.items().finished.single()
            val erase = async { user.edit.delete(Delete(CommandId("erase"), finished.token)) }
            try {
                while (engine.items().finished.isNotEmpty()) delay(10)
            } finally {
                resume.complete(Unit)
            }
            assertTrue(complete.await() is WriteResult.Committed)
            assertTrue(erase.await() is WriteResult.Committed)
            assertTrue(storage.content.current()!!.versionsAfter(null, 5).stored().isEmpty())
            assertEquals(0, db.read { pendingCount() }.stored())
        }
    }

    @Test fun U25_neverCallAdaptersInsideScheduleTransaction() = runBlocking {
        val writing = ThreadLocal<Boolean>()
        val violations = AtomicInteger()
        val calls = AtomicInteger()
        wrap = { real -> object : ScheduleStore by real {
            override suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>) = real.write {
                val tx = this
                withContext(writing.asContextElement(true)) { tx.block() }
            }
        } }
        adapterCall = {
            calls.incrementAndGet()
            if (writing.get() == true) violations.incrementAndGet()
        }
        val engine = runtime()
        engine.unlocked()!!.edit.create(create("boundary"))
        engine.fire()
        val item = engine.items().active.single()
        engine.boot.respond.respond(Respond(CommandId("ok"), item.token.action, Answer.COMPLETE))
        assertTrue(calls.get() > 0)
        assertEquals(0, violations.get())
    }

    @Test fun U26_projectionRetriesWhenTitleAndOccurrenceChangeBetweenReads() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        user.edit.create(create("old"))
        val token = engine.items().active.single().token
        var reads = 0
        wrapContent = { ce -> object : ContentStore by ce {
            override suspend fun titles(keys: Set<ContentKey>): StoreResult<Map<ContentKey, PrivateTitle>> {
                val result = ce.titles(keys)
                if (++reads == 1) {
                    user.edit.edit(Edit(CommandId("change"), token, Change.Replace(TitleText("new")),
                        Change.Replace(create("later", 10).schedule)))
                }
                return result
            }
        } }
        val widget = engine.boot.widget.read().available()!!
        assertEquals(2, reads)
        assertEquals(Caption.Visible(TitleText("new")), widget.caption)
        assertEquals(token.action.occurrence.ordinal + 1, widget.token.occurrence.ordinal)
        assertEquals(Timing.Scheduled(now.plusSeconds(600), false), widget.timing)
    }
}
