package dev.reminder.storage

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "control")
internal data class Control(@PrimaryKey val id: Int = 1, val revision: Long = 0,
    val generation: Long = 0, val ready: Boolean = false, val cursor: String? = null)

@Entity(tableName = "series", indices = [Index("quarantined","nextMs","id"), Index("state","intendedMs"), Index("content")])
internal data class SeriesRow(
    @PrimaryKey val id: String, val version: Long, val content: String, val first: String,
    val recurrence: String, val state: String, val ordinal: Long?, val revision: Long?,
    val anchor: String?, val covered: String?, val attempts: Long?, val nextMs: Long?,
    val intendedMs: Long?, val decidedMs: Long?, val missedMs: Long?, val quarantined: Boolean = false,
)

@Entity(tableName = "receipts", indices = [Index("series")])
internal data class ReceiptRow(@PrimaryKey val id: String, val series: String, val operation: String,
    val expectedVersion: Long?, val expectedOrdinal: Long?, val expectedRevision: Long?,
    val replacement: String?, val first: String?, val recurrence: String?, val outcome: String,
    val version: Long, val ordinal: Long?, val revision: Long?)

@Entity(tableName = "attempts", primaryKeys = ["series","ordinal","number"])
internal data class AttemptRow(val series: String, val ordinal: Long, val number: Long,
    val intendedMs: Long, val decidedMs: Long?)

@Entity(tableName = "closed_slots", primaryKeys = ["series","ordinal"], indices = [Index("content")])
internal data class ClosedRow(val series: String, val ordinal: Long, val content: String,
    val anchor: String, val covered: String, val endedMs: Long, val reason: String)

@Entity(tableName = "registrations", primaryKeys = ["id","generation"])
internal data class AlarmRow(val id: String, val generation: Long, val atMs: Long,
    val mode: String, val phase: String, val refusal: String?)

@Entity(tableName = "outbox", indices = [Index("availableMs","generation")])
internal data class WorkRow(@PrimaryKey val resource: String, val generation: Long,
    val availableMs: Long, val failures: Int, val payload: String)

@Entity(tableName = "playback")
internal data class PlaybackRow(@PrimaryKey val id: Int = 1, val payload: String)

@Entity(tableName = "observations")
internal data class ObservationRow(@PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val atMs: Long, val code: String, val session: String?, val generation: Long?,
    val series: String?, val ordinal: Long?, val number: Long?, val wake: String?, val wakeGeneration: Long?,
    val test: Boolean = false)

@Dao
internal interface DeviceDao {
    @Query("SELECT * FROM control WHERE id=1") suspend fun control(): Control?
    @Upsert suspend fun control(value: Control)
    @Query("UPDATE control SET revision=revision+1 WHERE id=1") suspend fun changed()
    @Query("UPDATE control SET generation=generation+1 WHERE id=1") suspend fun advance()
    @Query("SELECT revision FROM control WHERE id=1") fun revisions(): Flow<Long>

    @Query("SELECT * FROM series WHERE id=:key") suspend fun series(key: String): SeriesRow?
    @Upsert suspend fun save(row: SeriesRow)
    @Query("UPDATE series SET quarantined=1 WHERE id=:key") suspend fun isolate(key: String)
    @Query("SELECT id FROM series WHERE quarantined=0 AND state!='DELETED' AND (:after IS NULL OR id>:after) ORDER BY id LIMIT :limit")
    suspend fun page(after: String?, limit: Int): List<String>
    @Query("SELECT id FROM series WHERE quarantined=0 AND nextMs<=:at ORDER BY nextMs,id LIMIT :limit")
    suspend fun due(at: Long, limit: Int): List<String>
    @Query("SELECT DISTINCT nextMs FROM series WHERE quarantined=0 AND nextMs IS NOT NULL ORDER BY nextMs LIMIT :limit")
    suspend fun earliest(limit: Int): List<Long>
    @Query("SELECT id FROM series WHERE quarantined=0 AND state='RETRYING' ORDER BY intendedMs,id")
    suspend fun ringing(): List<String>
    @Query("""SELECT id FROM series WHERE quarantined=0 AND state NOT IN ('FINISHED','DELETED')
        ORDER BY CASE state WHEN 'RETRYING' THEN 0 WHEN 'REVIEW' THEN 2 ELSE 1 END,
        COALESCE(intendedMs, missedMs, nextMs),id LIMIT 1""")
    suspend fun first(): String?
    @Query("SELECT EXISTS(SELECT 1 FROM series WHERE content=:key AND state!='DELETED') OR EXISTS(SELECT 1 FROM closed_slots WHERE content=:key)")
    suspend fun references(key: String): Boolean

    @Insert suspend fun receipt(row: ReceiptRow)
    @Query("SELECT * FROM receipts WHERE id=:key") suspend fun receipt(key: String): ReceiptRow?
    @Insert suspend fun attempt(row: AttemptRow)
    @Insert suspend fun close(row: ClosedRow)
    @Query("SELECT * FROM closed_slots WHERE series=:id AND ordinal=:ordinal") suspend fun closed(id: String, ordinal: Long): ClosedRow?
    @Query("DELETE FROM closed_slots WHERE series=:id AND ordinal=:ordinal") suspend fun clearClosed(id: String, ordinal: Long)
    @Query("DELETE FROM attempts WHERE series=:id AND ordinal=:ordinal") suspend fun clearAttempts(id: String, ordinal: Long)

    @Query("SELECT * FROM registrations") suspend fun alarms(): List<AlarmRow>
    @Upsert suspend fun alarm(row: AlarmRow)
    @Query("DELETE FROM registrations WHERE id=:id AND generation=:generation") suspend fun forget(id: String, generation: Long)
    @Upsert suspend fun enqueue(row: WorkRow)
    @Query("SELECT * FROM outbox WHERE resource=:resource AND generation=:generation") suspend fun work(resource: String, generation: Long): WorkRow?
    @Query("SELECT * FROM outbox WHERE availableMs<=:at ORDER BY availableMs,generation LIMIT :limit")
    suspend fun pending(at: Long, limit: Int): List<WorkRow>
    @Query("SELECT COUNT(*) FROM outbox") suspend fun count(): Int
    @Query("DELETE FROM outbox WHERE resource=:resource AND generation=:generation") suspend fun ack(resource: String, generation: Long)
    @Query("SELECT payload FROM playback WHERE id=1") suspend fun session(): String?
    @Upsert suspend fun session(row: PlaybackRow)
    @Query("DELETE FROM playback") suspend fun stop()

    @Insert suspend fun log(row: ObservationRow)
    @Query("SELECT * FROM observations WHERE test=1 ORDER BY seq DESC LIMIT 1") suspend fun lastTest(): ObservationRow?
    @Query("SELECT * FROM observations ORDER BY seq DESC LIMIT :limit") suspend fun recent(limit: Int): List<ObservationRow>
    @Query("DELETE FROM observations WHERE seq <= (SELECT MAX(seq)-500 FROM observations) OR atMs<:threshold")
    suspend fun prune(threshold: Long)
}

@Database(entities = [Control::class, SeriesRow::class, ReceiptRow::class, AttemptRow::class,
    ClosedRow::class, AlarmRow::class, WorkRow::class, PlaybackRow::class, ObservationRow::class],
    version = 1, exportSchema = true)
internal abstract class DeviceDb : RoomDatabase() {
    abstract fun dao(): DeviceDao
}
