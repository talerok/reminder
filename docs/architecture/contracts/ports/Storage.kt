package dev.reminder.ports

import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow

@JvmInline public value class SeriesKey(public val value: String)
@JvmInline public value class ContentKey(public val value: String)
@JvmInline public value class RequestKey(public val value: String)

public data class SlotKey(val series: SeriesKey, val ordinal: Long)
public data class AttemptKey(val slot: SlotKey, val number: Long)
public data class ButtonKey(val slot: SlotKey, val revision: Long)
public enum class Rule { ONCE, DAILY, WEEKDAYS, WEEKLY }
public data class Pattern(val first: LocalDateTime, val rule: Rule)

public sealed interface StoredTiming {
    public data class Scheduled(val due: Instant, val deferred: Boolean) : StoredTiming
    public data class Retrying(
        val intended: Instant,
        val decided: Instant?,
        val retry: Instant,
    ) : StoredTiming
    public data class Review(val missed: Instant, val resume: Instant?) : StoredTiming
}

public data class OpenSlot(
    val key: ButtonKey,
    val anchor: LocalDateTime,
    val coveredThrough: LocalDateTime,
    val lastAttempt: Long,
    val timing: StoredTiming,
)

public sealed interface SeriesState {
    public data class Active(val slot: OpenSlot) : SeriesState
    public data object Finished : SeriesState
    public data object Deleted : SeriesState
}

public data class SeriesRecord(
    val key: SeriesKey,
    val definitionVersion: Long,
    val content: ContentKey,
    val pattern: Pattern,
    val state: SeriesState,
)

public enum class Operation { CREATE, EDIT, DELETE, COMPLETE, DEFER }

/** Only references and scheduling information are permitted in device-protected storage. */
public data class RequestIdentity(
    val key: RequestKey,
    val operation: Operation,
    val series: SeriesKey,
    val expectedVersion: Long?,
    val expectedButton: ButtonKey?,
    val replacementText: ContentKey?,
    val replacementSchedule: Pattern?,
)

public enum class SavedOutcome { SAVED, RESCHEDULED, COMPLETED, DELETED, UNCHANGED }
public data class StoredReceipt(
    val request: RequestIdentity,
    val outcome: SavedOutcome,
    val versionAtCommit: Long,
    val buttonAtCommit: ButtonKey?,
)

public data class AttemptRecord(val key: AttemptKey, val intended: Instant, val decided: Instant?)
public enum class Closure { COMPLETED, REPLACED, DELETED }
public data class ClosedSlot(
    val key: SlotKey,
    val content: ContentKey,
    val anchor: LocalDateTime,
    val coveredThrough: LocalDateTime,
    val endedAt: Instant,
    val reason: Closure,
)

public sealed interface Lookup {
    public data class Found(val record: SeriesRecord) : Lookup
    public data object Missing : Lookup
    public data object Corrupt : Lookup
}

public interface ScheduleRead {
    public suspend fun snapshotVersion(): Long
    public suspend fun receipt(key: RequestKey): StoredReceipt?
    public suspend fun series(key: SeriesKey): Lookup
    public suspend fun page(after: SeriesKey?, limit: Int): List<SeriesKey>
    public suspend fun dueThrough(at: Instant, limit: Int): List<SeriesKey>
    public suspend fun earliestDistinct(limit: Int): List<Instant>
    public suspend fun currentSession(): SignalPlan.Play?
    public suspend fun openAlerts(): List<SeriesKey>
    public suspend fun widgetCandidate(): SeriesKey?
    public suspend fun registrations(): List<RegistrationRecord>
    public suspend fun pending(now: Instant, limit: Int): List<PendingWork>
    public suspend fun work(key: WorkKey): PendingWork?
    public suspend fun pendingCount(): Int
    public suspend fun history(key: SlotKey): ClosedSlot?
    public suspend fun references(key: ContentKey): Boolean
    public suspend fun lastTest(): ObservationRecord?
}

public interface ScheduleWrite : ScheduleRead {
    public suspend fun nextGeneration(): Long
    public suspend fun setSession(plan: SignalPlan.Play?): Unit
    public suspend fun put(record: SeriesRecord): Unit
    public suspend fun record(receipt: StoredReceipt): Unit
    public suspend fun record(attempt: AttemptRecord): Unit
    public suspend fun close(slot: ClosedSlot): Unit
    public suspend fun quarantine(key: SeriesKey): Unit
    public suspend fun put(registration: RegistrationRecord): Unit
    public suspend fun forget(key: RegistrationKey): Unit
    public suspend fun enqueue(work: PendingWork): Unit
    public suspend fun acknowledge(key: WorkKey): Unit
    public suspend fun archiveTransferred(key: SlotKey): Unit
    public suspend fun saveTest(result: ObservationRecord): Unit
}

public sealed interface StoreResult<out T> {
    public data class Success<T>(val value: T) : StoreResult<T>
    public data object Unavailable : StoreResult<Nothing>
    public data object CommitUnknown : StoreResult<Nothing>
}

public sealed interface Transaction<out T> {
    public data class Commit<T>(val result: T) : Transaction<T>
    public data class Rollback<T>(val result: T) : Transaction<T>
}

/** Successful writes expose one new revision. Rollback returns the supplied result without a write. */
public interface ScheduleStore {
    public fun revisions(): Flow<Long>
    public suspend fun <T> read(block: suspend ScheduleRead.() -> T): StoreResult<T>
    public suspend fun <T> write(block: suspend ScheduleWrite.() -> Transaction<T>): StoreResult<T>
}

/** Accessible only after unlock. Its printed form must not expose the reminder text. */
public data class PrivateTitle(val text: String) {
    override fun toString(): String = "PrivateTitle(…)"
}

public sealed interface Preparation {
    public data class Prepared(val ref: ContentKey) : Preparation
    public data object RequestMismatch : Preparation
    public data object Unavailable : Preparation
}

public interface ContentStore {
    public suspend fun prepare(series: SeriesKey, request: RequestKey, title: PrivateTitle): Preparation
    public suspend fun titles(keys: Set<ContentKey>): StoreResult<Map<ContentKey, PrivateTitle>>
    public suspend fun matches(key: ContentKey, title: PrivateTitle): StoreResult<Boolean>
    public suspend fun archive(slot: ClosedSlot): StoreResult<Unit>
    public suspend fun removeSeries(key: SeriesKey): StoreResult<Unit>
    public suspend fun versionsAfter(cursor: ContentKey?, limit: Int): StoreResult<List<ContentKey>>
    public suspend fun discardVersion(key: ContentKey): StoreResult<Unit>
}

public fun interface UnlockedContent {
    public fun current(): ContentStore?
}
