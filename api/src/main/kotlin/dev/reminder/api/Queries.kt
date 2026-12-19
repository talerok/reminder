package dev.reminder.api

import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow

public sealed interface ReadResult<out T> {
    public data class Available<T>(val value: T) : ReadResult<T>
    public data class Unavailable(val reason: Rejection.Unavailable) : ReadResult<Nothing>
}

public sealed interface Caption {
    public data class Visible(val title: TitleText) : Caption
    public data object Hidden : Caption
    public data object Missing : Caption
}

public enum class Registration { QUEUED, PENDING, EXACT, APPROXIMATE, FAILED, NOT_REQUIRED }

public sealed interface Timing {
    public data class Scheduled(val due: Instant, val deferred: Boolean) : Timing
    public data class AwaitingAnswer(val intended: Instant, val retry: Instant) : Timing
    public data class Review(val missed: Instant, val resume: Instant?) : Timing
}

public data class AgendaItem(
    val token: EditToken.Active,
    val caption: Caption,
    val frequency: Frequency,
    val timing: Timing,
    val registration: Registration,
    val missedSlots: Long,
)

public data class FinishedItem(val token: EditToken.Finished, val caption: Caption)
public data class Agenda(val active: List<AgendaItem>, val finished: List<FinishedItem>)

public data class Draft(
    val token: EditToken.Active,
    val title: TitleText,
    val originalSchedule: ScheduleInput,
    val nominalSlot: LocalDateTime,
    val effectiveDue: Instant,
    val deferred: Boolean,
)

public data class AlarmItem(
    val token: ActionToken,
    val attempt: AttemptRef,
    val session: SessionRef?,
    val caption: Caption,
    val intended: Instant,
    val retry: Instant,
)

public data class WidgetItem(val token: ActionToken, val caption: Caption, val timing: Timing)

public fun interface ObserveAgenda {
    public fun observe(): Flow<ReadResult<Agenda>>
}

public fun interface ReadDraft {
    public suspend fun read(id: ReminderId): ReadResult<Draft?>
}

public fun interface ObserveAlarm {
    public fun observe(): Flow<ReadResult<List<AlarmItem>>>
}

public fun interface ReadWidget {
    public suspend fun read(): ReadResult<WidgetItem?>
}

public enum class Capability {
    EXACT, NOTIFICATIONS, CHANNEL, FULL_SCREEN, ALARM_VOLUME, INTERRUPTION_FILTER, BACKGROUND
}
public enum class Availability { AVAILABLE, LIMITED, UNKNOWN }

public data class Readiness(
    val inspectedAt: Instant,
    val capabilities: Map<Capability, Availability>,
    val lastTest: SignalObservation?,
)

public fun interface InspectReadiness {
    public suspend fun inspect(): ReadResult<Readiness>
}
