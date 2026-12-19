package dev.reminder.storage

import android.content.Context
import android.os.UserManager
import androidx.room.Room
import androidx.room.withTransaction
import dev.reminder.ports.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration

/** Opening user content is deliberately separate from opening the boot-time schedule. */
public class DatabaseStorage(private val context: Context, private val prefix: String = "") : LocalStorage, AutoCloseable {
    private val lock = Mutex()
    private val de by lazy {
        Room.databaseBuilder(context.createDeviceProtectedStorageContext(), DeviceDb::class.java, "${prefix}schedule.db").build()
    }
    private val ce by lazy { Room.databaseBuilder(context, PrivateDb::class.java, "${prefix}content.db").build() }
    private val schedule by lazy { RoomSchedule(de) }
    @Volatile private var opened: RoomContent? = null
    @Volatile override var phase: StoragePhase = StoragePhase.NEEDS_UNLOCK
        private set

    override val content: UnlockedContent = UnlockedContent { opened }
    override val diagnostics: DiagnosticSink = DiagnosticSink { record ->
        de.withTransaction {
            de.dao().log(record.row())
            de.dao().prune(record.at.minus(Duration.ofDays(7)).toEpochMilli())
        }
    }

    public suspend fun recent(): List<ObservationRecord> = de.dao().recent(20).map { it.record() }

    override fun close() {
        if (opened != null) ce.close()
        de.close()
    }

    override fun activeSchedule(): ScheduleStore? = if (phase == StoragePhase.ACTIVE) schedule else null

    override suspend fun openAfterUnlock(): StoragePhase = lock.withLock {
        val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
        val dao = de.dao()
        val state = dao.control() ?: Control().also { dao.control(it) }
        if (state.ready) phase = StoragePhase.ACTIVE
        if (!unlocked) return@withLock phase
        if (!state.ready) {
            phase = StoragePhase.IMPORTING
            try {
                if (context.getDatabasePath("${prefix}reminder.db").exists()) {
                    val old = Room.databaseBuilder(context, LegacyDb::class.java, "${prefix}reminder.db").build()
                    try { importLegacy(old, de, ce) } finally { old.close() }
                }
                de.withTransaction { dao.control(checkNotNull(dao.control()).copy(ready = true, cursor = null)) }
                phase = StoragePhase.ACTIVE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = StoragePhase.RECOVERY_REQUIRED
                android.util.Log.e("Migration", "Import failed: ${e.javaClass.simpleName}")
                return@withLock phase
            }
        }
        if (opened == null) opened = RoomContent(ce)
        phase
    }
}
