package dev.reminder.storage

import dev.reminder.ports.DiagnosticSink
import dev.reminder.ports.ScheduleStore
import dev.reminder.ports.UnlockedContent

public enum class StoragePhase { NEEDS_UNLOCK, IMPORTING, ACTIVE, RECOVERY_REQUIRED }

public interface LocalStorage {
    public val phase: StoragePhase
    public val content: UnlockedContent
    public val diagnostics: DiagnosticSink
    public fun activeSchedule(): ScheduleStore?
    public suspend fun openAfterUnlock(): StoragePhase
}
