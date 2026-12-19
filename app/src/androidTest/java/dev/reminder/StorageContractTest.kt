package dev.reminder

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.ports.*
import dev.reminder.storage.DatabaseStorage
import dev.reminder.storage.StoragePhase
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageContractTest : DeliveryFixture() {
    @Test fun failedSecondImportPageResumesWithoutLosingFirstPageOrDuplicatingTitles() = runBlocking {
        val file = prefix + "reminder.db"
        context.openOrCreateDatabase(file, Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("""CREATE TABLE reminders (id TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,
                atMillis INTEGER NOT NULL, recurrence TEXT NOT NULL, status TEXT NOT NULL,
                revision INTEGER NOT NULL, anchor TEXT NOT NULL, snoozed INTEGER NOT NULL,retryMillis INTEGER)""")
            legacy.version = 1
            repeat(104) { index ->
                val state = when (index) {
                    100 -> "RINGING"
                    101 -> "DONE"
                    102 -> "UNKNOWN"
                    else -> "SCHEDULED"
                }
                legacy.execSQL("""INSERT INTO reminders VALUES (?,?,?,'ONCE',?,3,'2026-03-27T09:00',0,?)""",
                    arrayOf<Any?>(index.toString().padStart(3, '0'), "Title $index", now.toEpochMilli(), state,
                        if (state == "RINGING") now.plusSeconds(300).toEpochMilli() else null))
            }
        }
        assertEquals(StoragePhase.RECOVERY_REQUIRED, storage.openAfterUnlock())
        assertNull(storage.activeSchedule())
        storage.close()
        context.openOrCreateDatabase(file, Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("UPDATE reminders SET status='SCHEDULED' WHERE id='102'")
        }
        storage = DatabaseStorage(context, prefix)
        val engine = runtime()
        val agenda = engine.items()
        assertEquals(103, agenda.active.size)
        assertEquals(Caption.Visible(TitleText("Title 101")), agenda.finished.single().caption)
        val alert = engine.boot.alarm.observe().first().available().single()
        assertEquals(Caption.Visible(TitleText("Title 100")), alert.caption)
        assertEquals(now.plusSeconds(300), alert.retry)
        assertNull(alert.session)
        assertEquals(104, storage.content.current()!!.versionsAfter(null, 200).stored().distinct().size)
        assertTrue(context.getDatabasePath(file).exists())
        storage.close()
        storage = DatabaseStorage(context, prefix)
        assertEquals(agenda, runtime().items())
    }

    @Test fun parallelOpensUseOneContentStore() = runBlocking {
        val opened = List(12) {
            async {
                assertEquals(StoragePhase.ACTIVE, storage.openAfterUnlock())
                checkNotNull(storage.content.current())
            }
        }.awaitAll()
        assertTrue(opened.all { it === opened.first() })
    }

    @Test fun deviceProtectedDatabaseAndJournalNeverContainTheTitle() = runBlocking {
        val engine = runtime()
        val secret = "PRIVATE-" + UUID.randomUUID()
        engine.unlocked()!!.edit.create(create("private-id").copy(title = TitleText(secret)))
        engine.fire()
        val alarm = engine.boot.alarm.observe().first().available().single()
        assertEquals(Caption.Visible(TitleText(secret)), alarm.caption)
        engine.boot.report.report(SignalObservation(alarm.session, now, Observation.SCREEN_SHOWN, alarm.attempt))
        assertTrue(storage.recent().isNotEmpty())
        assertFalse(storage.recent().toString().contains(secret))
        storage.close()
        fun containsText(ctx: Context, dbName: String): Boolean {
            val file = ctx.getDatabasePath(prefix + dbName)
            assertTrue(file.exists())
            return listOf("", "-wal", "-journal").map { java.io.File(file.path + it) }.filter { it.exists() }
                .any { it.readBytes().toString(Charsets.ISO_8859_1).contains(secret) }
        }
        assertTrue(containsText(context, "content.db"))
        assertFalse(containsText(de, "schedule.db"))
    }

    @Test fun journalPreservesIdentityPrunesOldDataAndLimitsLatestEvents() = runBlocking {
        runtime()
        val attempt = AttemptKey(SlotKey(SeriesKey("record"), 55), 6)
        val wake = RegistrationKey("exact", 77)
        val row = ObservationRecord(now, EventCode.SCREEN_SHOWN, SessionKey("one", 4), attempt, wake)
        storage.diagnostics.append(row.copy(at = now.minusSeconds(8 * 86400)))
        storage.diagnostics.append(row)
        assertEquals(listOf(row), storage.recent())
        db.write {
            saveTest(row)
            Transaction.Commit(Unit)
        }.stored()
        assertEquals(row, db.read { lastTest() }.stored())
        val recent = (1L..25L).map { row.copy(at = now.plusSeconds(it)) }
        recent.forEach { storage.diagnostics.append(it) }
        assertEquals(recent.takeLast(20).reversed(), storage.recent())
        assertEquals(row, db.read { lastTest() }.stored())
    }

    @Test fun privateVersionsAndHistoryAreIdempotentAndSeriesScoped() = runBlocking {
        runtime()
        val ce = checkNotNull(storage.content.current())
        val first = SeriesKey("one")
        val request = RequestKey("replay")
        val title = PrivateTitle("content")
        val ref = (ce.prepare(first, request, title) as Preparation.Prepared).ref
        assertEquals(Preparation.Prepared(ref), ce.prepare(first, request, title))
        assertEquals(Preparation.RequestMismatch, ce.prepare(SeriesKey("two"), request, title))
        val other = (ce.prepare(SeriesKey("two"), RequestKey("2"), title) as Preparation.Prepared).ref
        val anchor = now.atOffset(ZoneOffset.UTC).toLocalDateTime()
        val history = ClosedSlot(SlotKey(first, 1), ref, anchor, anchor, now, Closure.COMPLETED)
        assertEquals(StoreResult.Success(Unit), ce.archive(history))
        assertEquals(StoreResult.Success(Unit), ce.archive(history))
        assertEquals(StoreResult.Unavailable, ce.archive(history.copy(reason = Closure.REPLACED)))
        assertEquals(StoreResult.Unavailable, ce.archive(history.copy(content = other)))
        ce.discardVersion(ref)
        assertEquals(setOf(ref, other), ce.titles(setOf(ref, other)).stored().keys)
        ce.removeSeries(first)
        assertEquals(setOf(other), ce.titles(setOf(ref, other)).stored().keys)
        assertTrue(ce.versionsAfter(other, 1).stored().isEmpty())
    }

    @Test fun lateWakeCreatesReviewAndPreservesItAcrossReopen() = runBlocking {
        var engine = runtime()
        engine.unlocked()!!.edit.create(create("missed"))
        val key = times.entries.single { it.value.second == Mode.EXACT }.key
        val intended = now.plusSeconds(60)
        now = intended.plusSeconds(3601)
        times.remove(key)
        assertEquals(WakeResult.Processed(0), engine.boot.wake.handle(WakeKey(key.id, key.generation), WakePath.SERVICE_READY))
        assertTrue(sounds.isEmpty())
        assertTrue(notifications.isEmpty())
        storage.close()
        storage = DatabaseStorage(context, prefix)
        engine = runtime()
        val item = engine.items().active.single()
        assertEquals(Timing.Review(intended, null), item.timing)
        assertEquals(Registration.NOT_REQUIRED, item.registration)
        assertNull(engine.unlocked()!!.draft.read(item.token.action.occurrence.reminder).available())
        assertEquals(item.timing, engine.boot.widget.read().available()!!.timing)
        engine.boot.respond.respond(Respond(CommandId("later"), item.token.action, Answer.DEFER))
        assertEquals(Timing.Scheduled(now.plusSeconds(600), true), engine.items().active.single().timing)
    }

    @Test fun zoneChangesMoveCalendarTimeButNeverDeferredDeadline() = runBlocking {
        val engine = runtime()
        val user = engine.unlocked()!!
        val cmd = create("zone", 300)
        assertEquals(Preview.Valid(cmd.schedule.first, now.plusSeconds(18000)), user.edit.preview(cmd.schedule))
        assertEquals(Preview.Invalid(InputError.NOT_FUTURE), user.edit.preview(create("past", -1).schedule))
        user.edit.create(cmd)
        val initial = engine.items().active.single()
        zone = ZoneOffset.ofHours(2)
        engine.boot.reconcile.reconcile(ReconcileReason.ZONE_CHANGED)
        val moved = engine.items().active.single()
        assertEquals(Timing.Scheduled(now.plusSeconds(10800), false), moved.timing)
        assertNotEquals(initial.token, moved.token)
        engine.boot.respond.respond(Respond(CommandId("later"), moved.token.action, Answer.DEFER))
        val deferred = engine.items().active.single()
        zone = ZoneOffset.ofHours(-5)
        engine.boot.reconcile.reconcile(ReconcileReason.CLOCK_CHANGED)
        assertEquals(deferred, engine.items().active.single())
        assertEquals(Timing.Scheduled(now.plusSeconds(11400), true), deferred.timing)
    }
}
