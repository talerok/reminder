package dev.reminder.storage

import androidx.room.*
import java.time.LocalDateTime
import dev.reminder.ports.*

@Entity(tableName = "reminders")
internal data class ReminderRow(
    @PrimaryKey val id: String,
    val title: String,
    val atMillis: Long,
    val recurrence: String,
    val status: String,
    val revision: Long,
    val anchor: String,
    val snoozed: Boolean,
    val retryMillis: Long?,
)

@Dao
internal interface LegacyDao {
    @Query("SELECT * FROM reminders WHERE (:cursor IS NULL OR id > :cursor) ORDER BY id LIMIT 100")
    suspend fun page(cursor: String?): List<ReminderRow>
}

@Database(entities = [ReminderRow::class], version = 1, exportSchema = false)
internal abstract class LegacyDb : RoomDatabase() {
    abstract fun dao(): LegacyDao
}

internal suspend fun importLegacy(legacy: LegacyDb, de: DeviceDb, ce: PrivateDb) {
    val dao = de.dao()
    val content = RoomContent(ce)
    var cursor = dao.control()?.cursor
    while (true) {
        val page = legacy.dao().page(cursor)
        if (page.isEmpty()) break
        val rows = page.map { old ->
            require(old.revision > 0 && old.id.isNotBlank())
            val anchor = LocalDateTime.parse(old.anchor).toString()
            val rule = Rule.valueOf(old.recurrence)
            val text = content.prepare(SeriesKey(old.id), RequestKey("legacy/${old.id}"), PrivateTitle(old.title))
            val ref = (text as Preparation.Prepared).ref
            val state = when (old.status) {
                "DONE" -> "FINISHED"
                "RINGING" -> "RETRYING"
                "SCHEDULED" -> if (old.snoozed) "DEFERRED" else "CALENDAR"
                else -> error("Invalid legacy status")
            }
            val open = state != "FINISHED"
            val ringing = state == "RETRYING"
            SeriesRow(old.id, old.revision, ref.value, anchor, rule.name, state,
                1L.takeIf { open }, old.revision.takeIf { open }, anchor.takeIf { open }, anchor.takeIf { open },
                if (ringing) 1L else 0L.takeIf { open },
                if (ringing) old.retryMillis ?: old.atMillis else old.atMillis.takeIf { open },
                old.atMillis.takeIf { ringing }, null, null)
        }
        de.withTransaction {
            for (row in rows) {
                dao.save(row)
                if (row.state == "RETRYING") dao.attempt(AttemptRow(row.id, 1, 1, checkNotNull(row.intendedMs), null))
            }
            cursor = rows.last().id
            dao.control(checkNotNull(dao.control()).copy(cursor = cursor))
        }
    }
    cursor = null
    while (true) {
        val page = legacy.dao().page(cursor)
        if (page.isEmpty()) break
        for (old in page) {
            val row = checkNotNull(dao.series(old.id))
            check(row.version == old.revision && row.recurrence == old.recurrence)
            check(row.content == ce.dao().byRequest("legacy/${old.id}")?.id)
            check((content.matches(ContentKey(row.content), PrivateTitle(old.title)) as StoreResult.Success).value)
            if (old.status == "SCHEDULED") check(row.nextMs == old.atMillis)
        }
        cursor = page.last().id
    }
}
