package dev.reminder.storage

import androidx.room.*
import dev.reminder.ports.*
import kotlinx.coroutines.CancellationException
import java.util.UUID

@Entity(tableName = "content_versions", indices = [Index("request", unique = true), Index("series")])
internal data class TitleRow(@PrimaryKey val id: String, val series: String, val request: String, val title: String)

@Dao
internal interface PrivateDao {
    @Query("SELECT * FROM content_versions WHERE request=:request")
    suspend fun byRequest(request: String): TitleRow?
    @Insert suspend fun put(row: TitleRow)
    @Query("SELECT * FROM content_versions WHERE id IN (:ids)") suspend fun fetch(ids: List<String>): List<TitleRow>
    @Query("SELECT id FROM content_versions WHERE (:after IS NULL OR id>:after) ORDER BY id LIMIT :limit")
    suspend fun keys(after: String?, limit: Int): List<String>
    @Query("DELETE FROM content_versions WHERE id=:key AND NOT EXISTS(SELECT 1 FROM closed_slots WHERE content=:key)")
    suspend fun discard(key: String)
    @Query("DELETE FROM closed_slots WHERE series=:id") suspend fun eraseHistory(id: String)
    @Query("DELETE FROM content_versions WHERE series=:id") suspend fun eraseContent(id: String)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun archive(row: ClosedRow): Long
    @Query("SELECT * FROM closed_slots WHERE series=:id AND ordinal=:ordinal")
    suspend fun history(id: String, ordinal: Long): ClosedRow?
}

@Database(entities = [TitleRow::class, ClosedRow::class], version = 1, exportSchema = true)
internal abstract class PrivateDb : RoomDatabase() {
    abstract fun dao(): PrivateDao
}

internal class RoomContent(private val db: PrivateDb) : ContentStore {
    private val dao = db.dao()

    private suspend fun <T> access(block: suspend () -> T): StoreResult<T> = try {
        StoreResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        StoreResult.Unavailable
    }

    override suspend fun prepare(series: SeriesKey, request: RequestKey, title: PrivateTitle): Preparation {
        val result = access {
            db.withTransaction {
                val existing = dao.byRequest(request.value)
                when {
                    existing == null -> {
                        val key = UUID.randomUUID().toString()
                        dao.put(TitleRow(key, series.value, request.value, title.text))
                        Preparation.Prepared(ContentKey(key))
                    }
                    existing.title == title.text && existing.series == series.value -> Preparation.Prepared(ContentKey(existing.id))
                    else -> Preparation.RequestMismatch
                }
            }
        }
        return (result as? StoreResult.Success)?.value ?: Preparation.Unavailable
    }

    override suspend fun titles(keys: Set<ContentKey>) = access {
        keys.map { it.value }.chunked(500).flatMap { dao.fetch(it) }.associate { ContentKey(it.id) to PrivateTitle(it.title) }
    }
    override suspend fun matches(key: ContentKey, title: PrivateTitle) = access {
        dao.fetch(listOf(key.value)).singleOrNull()?.title == title.text
    }
    override suspend fun archive(slot: ClosedSlot) = access {
        db.withTransaction {
            val row = slot.row()
            check(dao.fetch(listOf(row.content)).single().series == row.series)
            if (dao.archive(row) == -1L) check(dao.history(row.series, row.ordinal) == row)
        }
    }
    override suspend fun removeSeries(key: SeriesKey) = access {
        db.withTransaction {
            dao.eraseHistory(key.value)
            dao.eraseContent(key.value)
        }
    }
    override suspend fun versionsAfter(cursor: ContentKey?, limit: Int) = access {
        dao.keys(cursor?.value, limit).map(::ContentKey)
    }
    override suspend fun discardVersion(key: ContentKey) = access { dao.discard(key.value) }
}
