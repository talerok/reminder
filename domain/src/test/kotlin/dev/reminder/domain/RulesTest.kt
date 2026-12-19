package dev.reminder.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    private val rules = Rules()
    private val friday = LocalDateTime.parse("2026-03-27T09:30")
    private val utc = ZoneOffset.UTC
    private fun time(value: LocalDateTime, zone: ZoneId = utc) = TimeSnapshot(value.atZone(zone).toInstant(), zone)
    private fun new(recurrence: Recurrence = Recurrence.ONCE, at: LocalDateTime = friday, zone: ZoneId = utc) =
        (rules.create(ReminderId("A"), ContentRef("v1"), Schedule(at, recurrence), time(at.minusDays(1), zone)) as Decision.Changed).current
    private val Reminder.button get() = checkNotNull(token.active)
    private fun Reminder.run(command: Command, at: LocalDateTime, zone: ZoneId = utc) =
        (rules.decide(this, command, time(at, zone)) as Decision.Changed).current
    private fun Reminder.due() = (state as State.Active).wakeAt()

    @Test fun retryDoesNotInvalidateButtonsButDeferralDoes() {
        val ringing = new(Recurrence.WEEKDAYS).run(Command.Advance, friday)
        assertEquals(friday.plusMinutes(5).toInstant(utc), ringing.due())
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(ringing, Command.Advance, time(friday)))
        val retry = ringing.run(Command.Advance, friday.plusMinutes(5))
        assertEquals(ringing.button, retry.button)
        val later = retry.run(Command.Defer(ringing.button), friday.plusMinutes(6))
        assertEquals(friday.plusMinutes(16).toInstant(utc), later.due())
        assertEquals(Decision.Rejected(Failure.STALE_OCCURRENCE),
            rules.decide(later, Command.Complete(retry.button), time(friday.plusMinutes(7))))
        val renamed = later.run(Command.Edit(later.token, ContentRef("v2"), null), friday.plusMinutes(8))
        assertEquals(later.due(), renamed.due())
        val monday = renamed.run(Command.Complete(renamed.button), friday.plusMinutes(17))
        assertEquals(friday.plusDays(3).toInstant(utc), monday.due())
        assertNotEquals(renamed.button.occurrence, monday.button.occurrence)
    }

    @Test fun snoozeBeforeDueAndAfterDue() {
        val item = new()
        assertEquals(friday.plusMinutes(10).toInstant(utc), item.run(Command.Defer(item.button), friday.minusHours(1)).due())
        assertEquals(friday.plusMinutes(13).toInstant(utc), item.run(Command.Defer(item.button), friday.plusMinutes(3)).due())
    }

    @Test fun weeklySkipsMissedWeeks() {
        val item = new(Recurrence.WEEKLY)
        assertEquals(friday.plusWeeks(5).toInstant(utc), item.run(Command.Complete(item.button), friday.plusDays(29)).due())
    }

    @Test fun daylightSavingPreservesNominalSlot() {
        val berlin = ZoneId.of("Europe/Berlin")
        val local = LocalDateTime.parse("2026-03-28T02:30")
        val sat = new(Recurrence.DAILY, local, berlin)
        val sun = sat.run(Command.Complete(sat.button), local, berlin)
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), sun.due())
        assertEquals(Instant.parse("2026-03-30T00:30:00Z"), sun.run(Command.Complete(sun.button), local.plusDays(1), berlin).due())
        val overlap = new(Recurrence.DAILY, LocalDateTime.parse("2026-10-25T02:30"), berlin)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), overlap.due())
    }

    @Test fun rebaseMovesOnlyCalendarSlots() {
        val item = new()
        val west = ZoneOffset.ofHours(-3)
        val changed = item.run(Command.Rebase, friday.minusHours(3), west)
        assertEquals(friday.toInstant(west), changed.due())
        val later = changed.run(Command.Defer(changed.button), friday, west)
        assertEquals(Decision.Unchanged.ALREADY_CURRENT, rules.decide(later, Command.Rebase, time(friday)))
    }

    @Test fun reviewAndGrace() {
        val once = new()
        assertTrue(once.run(Command.Advance, friday.plusHours(1)).nextWake is WakeRequirement.Retry)
        assertNull(once.run(Command.Advance, friday.plusHours(1).plusNanos(1_000_000)).due())
        val daily = new(Recurrence.DAILY)
        val stale = daily.run(Command.Advance, friday.plusDays(3).plusHours(2))
        assertEquals(friday.plusDays(4).toInstant(utc), stale.due())
        assertEquals(3L, daily.schedule.missed(friday, (stale.state as State.Active).coveredThrough))
        assertTrue(stale.run(Command.Advance, friday.plusDays(4)).nextWake is WakeRequirement.Retry)
    }

    @Test fun completeEarlyDeleteAndReplace() {
        val one = new()
        val done = one.run(Command.Complete(one.button), friday.minusMinutes(8))
        assertEquals(State.Finished, done.state)
        assertEquals(State.Deleted, done.run(Command.Delete(done.token), friday).state)
        val edited = one.run(Command.Edit(one.token, null, Schedule(friday.plusDays(1), Recurrence.WEEKDAYS)), friday)
        assertEquals(friday.plusDays(3).toInstant(utc), edited.due())
        assertNotEquals(one.button.occurrence, edited.button.occurrence)
    }
}
