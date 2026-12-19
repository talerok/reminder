package dev.reminder.application

import dev.reminder.ports.Applied
import dev.reminder.ports.PendingWork
import dev.reminder.ports.ScheduleWrite
import dev.reminder.ports.TimeReading
import dev.reminder.ports.WorkKey

/** Runs inside one write transaction. Uses only local records and inputs sampled beforehand. */
internal fun interface PlanRegistrations {
    suspend fun plan(
        tx: ScheduleWrite,
        time: TimeReading,
        exactAllowed: Boolean,
        forceReinstall: Boolean,
    )
}

/** Runs after commit. Never receives a transaction or a DAO. */
internal fun interface ExecuteEffect {
    suspend fun apply(work: PendingWork): Applied
}

/** Checks generation again inside the acknowledgement transaction. */
internal fun interface RecordEffectResult {
    suspend fun record(tx: ScheduleWrite, key: WorkKey, result: Applied, time: TimeReading)
}
