package dev.reminder.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

internal fun Schedule.align(value: LocalDateTime): LocalDateTime = when (repeat) {
    Recurrence.WEEKLY -> value.with(TemporalAdjusters.nextOrSame(first.dayOfWeek))
    Recurrence.WEEKDAYS -> when (value.dayOfWeek) {
        DayOfWeek.SATURDAY -> value.plusDays(2)
        DayOfWeek.SUNDAY -> value.plusDays(1)
        else -> value
    }
    else -> value
}

internal fun Schedule.next(after: LocalDateTime, time: TimeSnapshot): LocalDateTime {
    val today = time.now.atZone(time.zone).toLocalDate()
    var slot = align(maxOf(after.toLocalDate().plusDays(1), today).atTime(first.toLocalTime()))
    while (slot.atZone(time.zone).toInstant() <= time.now) slot = align(slot.plusDays(1))
    return slot
}

public fun Schedule.coveredUntil(previous: LocalDateTime, time: TimeSnapshot): LocalDateTime {
    if (repeat == Recurrence.ONCE) return previous
    var slot = time.now.atZone(time.zone).toLocalDate().atTime(first.toLocalTime())
    if (slot.atZone(time.zone).toInstant() > time.now) slot = slot.minusDays(1)
    if (repeat == Recurrence.WEEKLY) slot = slot.with(TemporalAdjusters.previousOrSame(first.dayOfWeek))
    while (repeat == Recurrence.WEEKDAYS && slot.dayOfWeek.value > 5) slot = slot.minusDays(1)
    return maxOf(previous, slot)
}

public fun Schedule.missed(anchor: LocalDateTime, covered: LocalDateTime): Long {
    val days = ChronoUnit.DAYS.between(anchor, covered)
    return when (repeat) {
        Recurrence.ONCE -> 0
        Recurrence.DAILY -> days
        Recurrence.WEEKLY -> days / 7
        Recurrence.WEEKDAYS -> days / 7 * 5 + (1..(days % 7).toInt()).count {
            anchor.plusDays(it.toLong()).dayOfWeek.value <= 5
        }
    }
}

public fun State.Active.wakeAt(): Instant? = when (val t = timing) {
    is Timing.Calendar -> t.at
    is Timing.Deferred -> t.at
    is Timing.Retrying -> t.retry
    is Timing.Review -> t.resume
}
