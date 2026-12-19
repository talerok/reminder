package dev.reminder.application

import dev.reminder.api.*
import dev.reminder.domain.missed
import dev.reminder.ports.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers

internal class Projections(
    private val store: ScheduleStore,
    private val content: UnlockedContent,
) {
    private data class Snapshot(
        val version: Long,
        val rows: List<SeriesRecord>,
        val registrations: List<RegistrationRecord>,
        val session: SignalPlan.Play?,
        val names: Map<ContentKey, PrivateTitle>? = null,
    ) {
        fun caption(row: SeriesRecord): Caption = if (names == null) Caption.Hidden else
            names[row.content]?.let { Caption.Visible(TitleText(it.text)) } ?: Caption.Missing

        fun status(timing: StoredTiming): Registration {
            val due = timing.next() ?: return Registration.NOT_REQUIRED
            val record = registrations.firstOrNull {
                it.at == due && it.phase != Phase.CANCELLING && it.mode != Mode.RECOVERY
            } ?: return Registration.QUEUED
            return when (record.phase) {
                Phase.APPLIED -> if (record.mode == Mode.EXACT) Registration.EXACT else Registration.APPROXIMATE
                Phase.FAILED -> Registration.FAILED
                else -> Registration.PENDING
            }
        }
    }

    private suspend fun <T> project(
        select: suspend ScheduleRead.() -> List<SeriesKey>,
        transform: (Snapshot) -> T,
    ): ReadResult<T> {
        repeat(3) {
            val snapshot = store.read {
                Snapshot(snapshotVersion(), select().mapNotNull { findRecord(it) }, registrations(), currentSession())
            }.value() ?: return ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
            val ce = content.current()
            val names = if (ce == null) null else ce.titles(snapshot.rows.mapTo(mutableSetOf()) { it.content }).value()
                ?: return ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
            if (store.read { snapshotVersion() }.value() == snapshot.version) {
                return ReadResult.Available(transform(snapshot.copy(names = names)))
            }
        }
        return ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
    }

    private fun <T> observe(load: suspend () -> ReadResult<T>): Flow<ReadResult<T>> =
        store.revisions().conflate().map { load() }.distinctUntilChanged()
            .catch { emit(ReadResult.Unavailable(Rejection.Unavailable.STORAGE)) }.flowOn(Dispatchers.IO)

    val agenda = ObserveAgenda {
        observe {
            project({ page(null, Int.MAX_VALUE) }) { snap ->
                val active = mutableListOf<AgendaItem>()
                val finished = mutableListOf<FinishedItem>()
                for (row in snap.rows) {
                    val slot = row.slot
                    if (slot != null) {
                        active += AgendaItem(row.editToken(), snap.caption(row), Frequency.valueOf(row.pattern.rule.name),
                            slot.timing.api(), snap.status(slot.timing), row.pattern.rule().missed(slot.anchor, slot.coveredThrough))
                    } else if (row.state == SeriesState.Finished) {
                        finished += FinishedItem(EditToken.Finished(ReminderId(row.key.value), row.definitionVersion), snap.caption(row))
                    }
                }
                Agenda(active, finished)
            }
        }
    }

    val alarm = ObserveAlarm {
        observe {
            project({ openAlerts() }) { snap ->
                snap.rows.mapNotNull { row ->
                    val slot = row.slot ?: return@mapNotNull null
                    val timing = slot.timing as? StoredTiming.Retrying ?: return@mapNotNull null
                    val key = AttemptKey(slot.key.slot, slot.lastAttempt)
                    val session = snap.session?.takeIf { key in it.deadlines }?.session
                    val token = slot.key.api()
                    AlarmItem(token, AttemptRef(token.occurrence, key.number), session?.let { SessionRef(it.id, it.generation) },
                        snap.caption(row), timing.intended, timing.retry)
                }
            }
        }
    }

    val widget = ReadWidget {
        project({ listOfNotNull(widgetCandidate()) }) { snap ->
            snap.rows.firstOrNull()?.let { row ->
                row.slot?.let { WidgetItem(it.key.api(), snap.caption(row), it.timing.api()) }
            }
        }
    }

    val draft = ReadDraft { id ->
        project({ listOf(SeriesKey(id.value)) }) { snap ->
            val row = snap.rows.firstOrNull() ?: return@project null
            val slot = row.slot ?: return@project null
            val time = slot.timing as? StoredTiming.Scheduled ?: return@project null
            val name = snap.names?.get(row.content) ?: return@project null
            Draft(row.editToken(), TitleText(name.text), ScheduleInput(row.pattern.first,
                Frequency.valueOf(row.pattern.rule.name)), slot.anchor, time.due, time.deferred)
        }
    }

    val receipts = FindReceipt { id ->
        when (val read = store.read { receipt(RequestKey(id.value)) }) {
            is StoreResult.Success -> ReadResult.Available(read.value?.toReceipt())
            else -> ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
        }
    }
}
