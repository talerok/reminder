package dev.reminder.storage

import android.util.Log
import androidx.room.withTransaction
import dev.reminder.ports.*
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged

internal class RoomSchedule(private val db: DeviceDb) : ScheduleStore {
    private val dao = db.dao()
    override fun revisions() = dao.revisions().distinctUntilChanged()

    override suspend fun <T> read(block: suspend ScheduleRead.() -> T): StoreResult<T> = try {
        StoreResult.Success(db.withTransaction { Records(dao).block() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("Schedule", "Read failed: ${e.javaClass.simpleName}")
        StoreResult.Unavailable
    }

    private class Aborted(val result: Any?) : RuntimeException()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>): StoreResult<T> {
        var committing = false
        return try {
            StoreResult.Success(db.withTransaction {
                when (val outcome = Records(dao).block()) {
                    is Transaction.Rollback -> throw Aborted(outcome.result)
                    is Transaction.Commit -> {
                        dao.changed()
                        committing = true
                        outcome.result
                    }
                }
            })
        } catch (abort: Aborted) {
            StoreResult.Success(abort.result as T)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("Schedule", "Write failed: ${e.javaClass.simpleName}")
            if (committing) StoreResult.CommitUnknown else StoreResult.Unavailable
        }
    }
}

private class Records(private val dao: DeviceDao) : ScheduleWrite {
    override suspend fun snapshotVersion() = checkNotNull(dao.control()).revision
    override suspend fun nextGeneration(): Long {
        dao.advance()
        return checkNotNull(dao.control()).generation
    }
    override suspend fun series(key: SeriesKey): Lookup {
        val row = dao.series(key.value) ?: return Lookup.Missing
        if (row.quarantined) return Lookup.Corrupt
        return try { Lookup.Found(row.record()) } catch (_: RuntimeException) { Lookup.Corrupt }
    }
    override suspend fun put(record: SeriesRecord) = dao.save(record.row())
    override suspend fun quarantine(key: SeriesKey) = dao.isolate(key.value)
    override suspend fun page(after: SeriesKey?, limit: Int) = dao.page(after?.value, limit).map(::SeriesKey)
    override suspend fun dueThrough(at: Instant, limit: Int) = dao.due(at.toEpochMilli(), limit).map(::SeriesKey)
    override suspend fun earliestDistinct(limit: Int) = dao.earliest(limit).map(Instant::ofEpochMilli)
    override suspend fun openAlerts() = dao.ringing().map(::SeriesKey)
    override suspend fun widgetCandidate() = dao.first()?.let(::SeriesKey)
    override suspend fun references(key: ContentKey) = dao.references(key.value)
    override suspend fun receipt(key: RequestKey) = dao.receipt(key.value)?.record()
    override suspend fun record(receipt: StoredReceipt) = dao.receipt(receipt.row())
    override suspend fun record(attempt: AttemptRecord) = dao.attempt(AttemptRow(
        attempt.key.slot.series.value, attempt.key.slot.ordinal, attempt.key.number,
        attempt.intended.toEpochMilli(), attempt.decided?.toEpochMilli(),
    ))
    override suspend fun close(slot: ClosedSlot) = dao.close(slot.row())
    override suspend fun history(key: SlotKey) = dao.closed(key.series.value, key.ordinal)?.record()
    override suspend fun archiveTransferred(key: SlotKey) {
        dao.clearClosed(key.series.value, key.ordinal)
        dao.clearAttempts(key.series.value, key.ordinal)
    }
    override suspend fun registrations() = dao.alarms().map {
        RegistrationRecord(RegistrationKey(it.id, it.generation), Instant.ofEpochMilli(it.atMs),
            Mode.valueOf(it.mode), Phase.valueOf(it.phase), it.refusal?.let(Refusal::valueOf))
    }
    override suspend fun put(registration: RegistrationRecord) = dao.alarm(AlarmRow(
        registration.key.id, registration.key.generation, registration.at.toEpochMilli(),
        registration.mode.name, registration.phase.name, registration.refusal?.name,
    ))
    override suspend fun forget(key: RegistrationKey) = dao.forget(key.id, key.generation)
    override suspend fun currentSession() = dao.session()?.let {
        (WorkCodec.decode(it) as Effect.Signal).plan as SignalPlan.Play
    }
    override suspend fun setSession(plan: SignalPlan.Play?) {
        if (plan == null) dao.stop() else dao.session(PlaybackRow(payload = WorkCodec.encode(Effect.Signal(plan))))
    }
    override suspend fun enqueue(work: PendingWork) = dao.enqueue(WorkRow(
        WorkCodec.resource(work.key.resource), work.key.generation, work.availableAt.toEpochMilli(),
        work.failures, WorkCodec.encode(work.effect),
    ))
    override suspend fun pending(now: Instant, limit: Int) = dao.pending(now.toEpochMilli(), limit).map(WorkRow::record)
    override suspend fun work(key: WorkKey) = dao.work(WorkCodec.resource(key.resource), key.generation)?.record()
    override suspend fun pendingCount() = dao.count()
    override suspend fun acknowledge(key: WorkKey) = dao.ack(WorkCodec.resource(key.resource), key.generation)
    override suspend fun lastTest() = dao.lastTest()?.record()
    override suspend fun saveTest(result: ObservationRecord) = dao.log(result.row(test = true))
}
