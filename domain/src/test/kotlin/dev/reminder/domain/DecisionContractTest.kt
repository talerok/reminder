package dev.reminder.domain

import java.time.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class DecisionContractTest {
    private val id = ReminderId("walk")
    private val content = ContentRef("text-1")
    private val utc = ZoneOffset.UTC
    private val friday = LocalDateTime.parse("2026-03-27T09:00")
    private val at = friday.toInstant(utc)
    private val rules = Rules()

    private fun sample(now: Instant = at, zone: ZoneId = utc) = TimeSnapshot(now, zone)
    private fun new(rule: Recurrence = Recurrence.ONCE, first: LocalDateTime = friday) =
        (rules.create(id, content, Schedule(first, rule), sample(at.minusSeconds(86400))) as Decision.Changed).current
    private val Reminder.slot get() = state as State.Active
    private val Reminder.button get() = slot.action
    private fun Reminder.step(command: Command, now: Instant = at, zone: ZoneId = utc) =
        rules.decide(this, command, sample(now, zone)) as Decision.Changed

    @Test fun restorationDoesNotAcknowledgeADeadlineBeforeItsWake() {
        val original = new()
        val retry = original.step(Command.Advance).current
        val deferred = original.step(Command.Defer(original.button)).current
        for (item in listOf(original, retry, deferred)) {
            val due = checkNotNull(item.slot.wakeAt())
            for (seconds in listOf(0L, 1L, 3600L)) {
                val time = sample(due.plusSeconds(seconds))
                assertEquals(Decision.Unchanged.ALREADY_CURRENT,
                    rules.decide(item, Command.RestoreSchedule, time))
                val wake = rules.decide(item, Command.Advance, time) as Decision.Changed
                assertEquals(item.slot.lastAttempt + 1, wake.current.slot.lastAttempt)
                assertEquals(due, (wake.facts.single() as Fact.AttemptRequested).intended)
            }
            val expired = item.step(Command.RestoreSchedule, due.plusSeconds(3601))
            assertTrue(expired.current.slot.timing is Timing.Review)
            assertFalse(expired.facts.any { it is Fact.AttemptRequested })
        }
    }

    @Test fun restorationRecalculatesLocalTimeBeforeDecidingWhichAlarmsAreDue() {
        val original = new()
        val now = at.minusSeconds(1800)
        val earlier = original.step(Command.RestoreSchedule, now, ZoneOffset.ofHours(1))
        assertEquals(at.minusSeconds(3600), earlier.current.slot.wakeAt())
        assertTrue(earlier.facts.single() is Fact.Rebased)
        val later = original.step(Command.RestoreSchedule, now, ZoneOffset.ofHours(-1))
        assertEquals(at.plusSeconds(3600), later.current.slot.wakeAt())
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(later.current, Command.Advance, sample(now)))
    }

    @Test fun A01_A12_fullWeekdayTraceWithReplayAndRename() {
        val create = rules.create(id, content, Schedule(friday, Recurrence.WEEKDAYS), sample(at.minusSeconds(3600)))
            as Decision.Changed
        var item = create.current
        fun verify(ordinal: Long, version: Long, revision: Long, number: Long, next: Instant) {
            assertEquals(ordinal, item.button.occurrence.ordinal)
            assertEquals(version, item.token.version)
            assertEquals(revision, item.button.revision)
            assertEquals(number, item.slot.lastAttempt)
            assertEquals(next, item.slot.wakeAt())
            assertEquals(item, rules.restore(id, version, item.content, item.schedule, item.state))
        }
        assertEquals(listOf(Fact.DefinitionChanged(id, DefinitionChange.CREATED), Fact.Scheduled(item.button.occurrence, at)), create.facts)
        verify(1,1,1,0, at)
        val original = item.button
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(item, Command.Advance, sample(at.minusSeconds(1))))
        item = item.step(Command.Advance).current
        verify(1,1,2,1, at.plusSeconds(300))
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(item, Command.Advance, sample()))
        val answer = item.button
        item = item.step(Command.Advance, at.plusSeconds(300)).current
        verify(1,1,2,2, at.plusSeconds(600))
        item = item.step(Command.Defer(answer), at.plusSeconds(360)).current
        verify(1,1,3,2, at.plusSeconds(960))
        assertEquals(Decision.Rejected(Failure.STALE_OCCURRENCE), rules.decide(item, Command.Complete(answer), sample()))
        item = item.step(Command.Edit(item.token, ContentRef("renamed"), null), at.plusSeconds(480)).current
        verify(1,2,4,2, at.plusSeconds(960))
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(item, Command.Advance, sample(at.plusSeconds(600))))
        item = item.step(Command.Advance, at.plusSeconds(960)).current
        verify(1,2,5,3, at.plusSeconds(1260))
        item = item.step(Command.Complete(item.button), at.plusSeconds(1020)).current
        verify(2,2,1,0, at.plusSeconds(3 * 86400))
        assertEquals(Decision.Rejected(Failure.STALE_OCCURRENCE), rules.decide(item, Command.Defer(original), sample()))
    }

    @Test fun B01_titleBoundariesIncludeUtf16AndWhitespace() {
        assertEquals("a b c", rules.normalizeTitle(" a\nb\rc "))
        assertEquals(Failure.BLANK_TITLE, rules.validateTitle("\t \n\r"))
        assertNull(rules.validateTitle("🌿".repeat(60)))
        assertEquals(Failure.TITLE_TOO_LONG, rules.validateTitle("🌿".repeat(60) + "a"))
    }

    @Test fun B02_B03_firstSlotNormalization() {
        val once = Schedule(friday, Recurrence.ONCE)
        assertEquals(Decision.Rejected(Failure.NOT_FUTURE), rules.create(id, content, once, sample()))
        assertEquals(Decision.Rejected(Failure.NOT_FUTURE),
            rules.create(id, content, once.copy(first = friday.plusSeconds(59)), sample()))
        val future = rules.create(id, content, once.copy(first = friday.plusMinutes(1)), sample()) as Decision.Changed
        assertEquals(WakeRequirement.Due(at.plusSeconds(60)), future.current.nextWake)
        for (day in 1L..2L) {
            assertEquals(friday.plusDays(3), new(Recurrence.WEEKDAYS, friday.plusDays(day)).schedule.first)
        }
    }

    @Test fun B04_B05_deferUsesLaterOfCurrentDeadlineAndNow() {
        val before = new()
        val once = before.step(Command.Defer(before.button), at.minusSeconds(300)).current
        val twice = once.step(Command.Defer(once.button), at.plusSeconds(300)).current
        assertEquals(WakeRequirement.Due(at.plusSeconds(1200)), twice.nextWake)
        val late = before.step(Command.Defer(before.button), at.plusSeconds(180))
        assertEquals(listOf(Fact.Deferred(before.button, at.plusSeconds(780))), late.facts)
        assertEquals(0L, late.current.slot.lastAttempt)
    }

    @Test fun B06_B07_earlyCompletionNeverReusesCurrentDay() {
        for (rule in Recurrence.entries) {
            val item = new(rule)
            val change = item.step(Command.Complete(item.button), at.minusSeconds(1800))
            assertEquals(Fact.Closed(item.button.occurrence, EndReason.COMPLETED), change.facts.first())
            val due = when (rule) {
                Recurrence.ONCE -> WakeRequirement.None.FINISHED
                Recurrence.DAILY -> WakeRequirement.Due(at.plusSeconds(86400))
                Recurrence.WEEKDAYS -> WakeRequirement.Due(at.plusSeconds(3 * 86400))
                Recurrence.WEEKLY -> WakeRequirement.Due(at.plusSeconds(7 * 86400))
            }
            assertEquals(due, change.current.nextWake)
        }
    }

    @Test fun B08_B09_editOnlyIncrementsOnceAndReplacesOldOccurrence() {
        val old = new()
        val rule = Schedule(friday.plusDays(2), Recurrence.DAILY)
        val change = old.step(Command.Edit(old.token, ContentRef("new"), rule))
        assertEquals(2L, change.current.token.version)
        assertEquals(2L, change.current.button.occurrence.ordinal)
        assertEquals(1L, change.current.button.revision)
        assertEquals(0L, change.current.slot.lastAttempt)
        assertEquals(listOf(
            Fact.DefinitionChanged(id, DefinitionChange.CONTENT_CHANGED),
            Fact.Closed(old.button.occurrence, EndReason.REPLACED),
            Fact.DefinitionChanged(id, DefinitionChange.SCHEDULE_CHANGED),
            Fact.Scheduled(change.current.button.occurrence, at.plusSeconds(2 * 86400)),
        ), change.facts)
        assertEquals(Decision.Unchanged.NO_CHANGES, rules.decide(old, Command.Edit(old.token, null, null), sample()))
        assertEquals(Decision.Unchanged.NO_CHANGES, rules.decide(old, Command.Edit(old.token, old.content, old.schedule), sample()))
    }

    @Test fun B10_B11_invalidEditsAndStaleVersions() {
        val old = new()
        val renamed = old.step(Command.Edit(old.token, ContentRef("new"), null)).current
        assertEquals(Decision.Rejected(Failure.STALE_DEFINITION), rules.decide(renamed, Command.Delete(old.token), sample()))
        val deferred = old.step(Command.Defer(old.button)).current
        assertEquals(Decision.Rejected(Failure.STALE_OCCURRENCE),
            rules.decide(deferred, Command.Edit(old.token, content, null), sample()))
        val ringing = old.step(Command.Advance).current
        assertEquals(Decision.Rejected(Failure.INVALID_TRANSITION),
            rules.decide(ringing, Command.Edit(ringing.token, content, null), sample()))
        val other = old.token.copy(series = ReminderId("other"))
        assertEquals(Decision.Rejected(Failure.STALE_DEFINITION), rules.decide(old, Command.Delete(other), sample()))
    }

    @Test fun B12_B13_deletedSeriesCannotBeResurrected() {
        val item = new()
        val finished = item.step(Command.Complete(item.button)).current
        for (source in listOf(item, item.step(Command.Advance).current,
            item.step(Command.Advance, at.plusSeconds(3601)).current, finished)) {
            val removed = source.step(Command.Delete(source.token))
            assertEquals(WakeRequirement.None.DELETED, removed.current.nextWake)
            assertEquals(if (source == finished) 0 else 1, removed.facts.filterIsInstance<Fact.Closed>().size)
            assertEquals(Decision.Rejected(Failure.INVALID_TRANSITION),
                rules.decide(removed.current, Command.Advance, sample()))
        }
        assertEquals(Decision.Rejected(Failure.INVALID_TRANSITION), rules.decide(finished, Command.Rebase, sample()))
    }

    @Test fun B14_firstAnswerWinsInBothOrders() {
        val item = new(Recurrence.DAILY)
        val complete = Command.Complete(item.button)
        val defer = Command.Defer(item.button)
        for ((first, second) in listOf(complete to defer, defer to complete)) {
            val updated = item.step(first).current
            assertEquals(Decision.Rejected(Failure.STALE_OCCURRENCE), rules.decide(updated, second, sample()))
        }
    }

    @Test fun B15_B16_restoreRejectsCorruptSnapshots() {
        val item = new()
        val s = item.slot
        fun restore(slot: State, rule: Schedule = item.schedule) = rules.restore(id, 1, content, rule, slot)
        for (invalid in listOf(
            s.copy(action = item.button.copy(revision = 0)),
            s.copy(action = item.button.copy(occurrence = OccurrenceId(id, 0))),
            s.copy(action = item.button.copy(occurrence = OccurrenceId(ReminderId("other"), 1))),
            s.copy(anchor = friday.minusDays(1)),
            s.copy(coveredThrough = friday.minusDays(1)),
            s.copy(coveredThrough = friday.plusDays(1)),
            s.copy(coveredThrough = friday.plusHours(1)),
            s.copy(lastAttempt = -1),
            s.copy(timing = Timing.Retrying(at, null, at.plusSeconds(300))),
            s.copy(timing = Timing.Review(at, at.plusSeconds(300))),
        )) assertNull(restore(invalid))
        assertNull(restore(State.Finished, Schedule(friday, Recurrence.DAILY)))
        assertNull(restore(s.copy(timing = Timing.Review(at, null)), Schedule(friday, Recurrence.WEEKLY)))
        assertNull(restore(s.copy(coveredThrough = friday.plusDays(1)), Schedule(friday, Recurrence.WEEKDAYS)))
        assertNull(rules.restore(id, 0, content, item.schedule, s))
        assertNull(rules.restore(id, 1, ContentRef(""), item.schedule, s))
        assertNull(rules.restore(ReminderId(" "), 1, content, item.schedule, s))
        assertEquals(item, restore(s))
    }

    @Test fun B17_B18_invalidPolicyAndOverflowAreExplicitFailures() {
        val policy = ResponsePolicy(Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofHours(1))
        for (bad in listOf(policy.copy(retry = Duration.ZERO), policy.copy(defer = Duration.ofSeconds(-1)),
            policy.copy(grace = Duration.ofSeconds(-1)))) {
            assertEquals(Decision.Rejected(Failure.INVALID_POLICY), Rules(bad).create(id, content,
                Schedule(friday.plusDays(2), Recurrence.DAILY), sample()))
        }
        val original = new()
        val item = checkNotNull(rules.restore(id, Long.MAX_VALUE, content, original.schedule, original.state))
        assertEquals(Decision.Rejected(Failure.OUT_OF_RANGE), rules.decide(item, Command.Delete(item.token), sample()))
        assertEquals(Decision.Rejected(Failure.OUT_OF_RANGE), rules.create(id, content,
            Schedule(LocalDateTime.MAX, Recurrence.ONCE), sample()))
        assertEquals(Decision.Rejected(Failure.INVALID_SNAPSHOT), rules.create(ReminderId(""), content,
            Schedule(friday.plusDays(1), Recurrence.ONCE), sample()))
    }

    @Test fun automaticRetryDoesNotConsumeAnActionRevision() {
        val original = new().step(Command.Advance).current
        val slot = original.slot.copy(action = original.button.copy(revision = Long.MAX_VALUE))
        val restored = checkNotNull(rules.restore(id, 1, content, original.schedule, slot))
        val retry = restored.step(Command.Advance, at.plusSeconds(300)).current
        assertEquals(2L, retry.slot.lastAttempt)
        assertEquals(restored.button, retry.button)
        assertEquals(Decision.Rejected(Failure.OUT_OF_RANGE),
            rules.decide(restored, Command.Defer(restored.button), sample()))
    }

    @Test fun invalidDurationAndCalendarOverflowAlsoFailOnUpdate() {
        val item = new()
        val invalid = Rules(ResponsePolicy(Duration.ZERO, Duration.ZERO, Duration.ZERO))
        assertEquals(Decision.Rejected(Failure.INVALID_POLICY), invalid.decide(item, Command.Advance, sample()))
        val lastWeek = LocalDateTime.MAX.minusWeeks(1)
        val extreme = checkNotNull(rules.restore(id, 1, content, Schedule(lastWeek, Recurrence.WEEKLY),
            item.slot.copy(anchor = lastWeek, coveredThrough = lastWeek)))
        assertEquals(Decision.Rejected(Failure.OUT_OF_RANGE),
            rules.decide(extreme, Command.Complete(extreme.button), sample()))
        assertEquals(Decision.Rejected(Failure.OUT_OF_RANGE),
            rules.decide(new(Recurrence.DAILY), Command.Advance, sample(Instant.MAX)))
    }

    @Test fun C01_C04_graceEdgeAndReviewDeferral() {
        val item = new()
        for (delay in listOf(0L, 17 * 60L, 3600L)) {
            val start = at.plusSeconds(delay)
            val result = item.step(Command.Advance, start)
            assertEquals(Fact.AttemptRequested(AttemptId(item.button.occurrence, 1), at, start), result.facts.single())
            assertEquals(WakeRequirement.Retry(start.plusSeconds(300)), result.current.nextWake)
        }
        val late = item.step(Command.Advance, at.plusMillis(3_600_001)).current
        assertEquals(WakeRequirement.None.AWAITING_REVIEW, late.nextWake)
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(late, Command.Advance, sample(at.plusSeconds(4000))))
        val missedRetry = item.step(Command.Advance).current.step(Command.Advance, at.plusSeconds(7200)).current
        assertEquals(1L, missedRetry.slot.lastAttempt)
        assertEquals(WakeRequirement.Due(at.plusSeconds(7980)), missedRetry.step(Command.Defer(missedRetry.button), at.plusSeconds(7380)).current.nextWake)
    }

    @Test fun C05_C08_multipleMissedDaysProduceOneAttempt() {
        val item = new(Recurrence.DAILY)
        val monday = at.plusSeconds(3 * 86400)
        val fresh = item.step(Command.Advance, monday.plusSeconds(900))
        assertEquals(monday, (fresh.facts.single() as Fact.AttemptRequested).intended)
        assertEquals(3L, item.schedule.missed(friday, fresh.current.slot.coveredThrough))
        val review = item.step(Command.Advance, monday.plusSeconds(10800)).current
        assertEquals(WakeRequirement.ResumeSeries(monday.plusSeconds(86400)), review.nextWake)
        val later = review.step(Command.Advance, monday.plusSeconds(2 * 86400 + 10800)).current
        assertEquals(WakeRequirement.ResumeSeries(monday.plusSeconds(3 * 86400)), later.nextWake)
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(later, Command.Advance, sample(monday.plusSeconds(2 * 86400 + 10800))))
        assertEquals(1L, review.step(Command.Advance, monday.plusSeconds(86400)).current.slot.lastAttempt)
    }

    @Test fun C09_C11_midnightAndEarlyWake() {
        val original = new(Recurrence.DAILY, friday.withHour(23).withMinute(55))
        val due = at.plusSeconds(14 * 3600 + 55 * 60)
        val moved = original.step(Command.Defer(original.button), due.plusSeconds(120)).current
        assertEquals(WakeRequirement.Due(due.plusSeconds(720)), moved.nextWake)
        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(moved, Command.Advance, sample(due.plusSeconds(180))))
        assertEquals(WakeRequirement.Due(due.plusSeconds(86400)), moved.step(Command.Complete(moved.button), due.plusSeconds(780)).current.nextWake)
        for (rule in listOf(Recurrence.DAILY, Recurrence.ONCE)) {
            val review = new(rule).step(Command.Advance, at.plusSeconds(7200)).current
            val completed = review.step(Command.Complete(review.button), at.plusSeconds(7300)).current
            assertEquals(if (rule == Recurrence.DAILY) WakeRequirement.Due(at.plusSeconds(86400)) else WakeRequirement.None.FINISHED, completed.nextWake)
        }
    }

    @Test fun D01_D03_springGapAndAutumnOverlap() {
        val berlin = ZoneId.of("Europe/Berlin")
        val missing = Schedule(LocalDateTime.parse("2026-03-29T02:30"), Recurrence.ONCE)
        assertEquals(Decision.Rejected(Failure.NONEXISTENT_LOCAL_TIME), rules.create(id, content, missing, sample(at, berlin)))
        val overlap = Schedule(LocalDateTime.parse("2026-10-25T02:30"), Recurrence.DAILY)
        val item = (rules.create(id, content, overlap, sample(at, berlin)) as Decision.Changed).current
        assertEquals(WakeRequirement.Due(Instant.parse("2026-10-25T00:30:00Z")), item.nextWake)
        val next = item.step(Command.Complete(item.button), Instant.parse("2026-10-25T00:40:00Z"), berlin)
        assertEquals(WakeRequirement.Due(Instant.parse("2026-10-26T01:30:00Z")), next.current.nextWake)
    }

    @Test fun D04_D08_clockAndTimezoneCorrection() {
        val item = new()
        val earlier = at.minusSeconds(3600)
        val moved = item.step(Command.Rebase, earlier, ZoneOffset.ofHours(2))
        assertEquals(2L, moved.current.button.revision)
        assertEquals(2, moved.facts.size)
        val retry = moved.current
        val back = retry.step(Command.Rebase, earlier.minusSeconds(7200))
        assertEquals(retry.button, back.current.button)
        assertEquals(retry.slot.lastAttempt, back.current.slot.lastAttempt)
        assertEquals(WakeRequirement.Retry(earlier.minusSeconds(6900)), back.current.nextWake)
        val series = new(Recurrence.WEEKDAYS)
        val monday = series.step(Command.Complete(series.button)).current
        assertEquals(Decision.Unchanged.ALREADY_CURRENT, rules.decide(monday, Command.Rebase, sample(at.minusSeconds(86400))))
        val review = series.step(Command.Advance, at.plusSeconds(7200)).current
        assertEquals(WakeRequirement.ResumeSeries(at.plusSeconds(3 * 86400 + 10800)),
            review.step(Command.Rebase, at.plusSeconds(7200), ZoneOffset.ofHours(-3)).current.nextWake)
    }

    @Test fun missedSlotsMatchDailyEnumerationForEveryWeekStart() {
        for (frequency in Recurrence.entries) {
            for (shift in 0L..6L) {
                val start = friday.plusDays(shift)
                if (frequency == Recurrence.WEEKDAYS && start.dayOfWeek.value > 5) continue
                val schedule = Schedule(start, frequency)
                var expected = 0L
                for (offset in 0L..400L) {
                    val day = start.plusDays(offset)
                    if (offset > 0 && when (frequency) {
                        Recurrence.ONCE -> false
                        Recurrence.WEEKLY -> offset % 7L == 0L
                        Recurrence.WEEKDAYS -> day.dayOfWeek.value < 6
                        Recurrence.DAILY -> true
                    }) expected++
                    assertEquals("$frequency $day", expected, schedule.missed(start, day))
                }
            }
        }
    }

    @Test fun reproducibleRandomSequencesPreserveScheduleAndRestoreEquivalence() {
        val rng = Random(1977)
        for (frequency in Recurrence.entries.filterNot { it == Recurrence.ONCE }) {
            var current = new(frequency)
            var now = at
            repeat(1500) {
                now = now.plusSeconds(rng.nextLong(1, 200_000))
                val before = current
                val command = when (rng.nextInt(5)) {
                    0 -> Command.Defer(current.button)
                    1 -> Command.Complete(current.button)
                    2 -> Command.Rebase
                    else -> Command.Advance
                }
                val time = sample(now)
                val restored = checkNotNull(rules.restore(id, before.token.version, before.content, before.schedule, before.state))
                val decision = rules.decide(before, command, time)
                assertEquals(decision, rules.decide(restored, command, time))
                assertFalse(decision is Decision.Rejected)
                if (decision is Decision.Changed) {
                    current = decision.current
                    assertEquals(before.schedule, current.schedule)
                    assertTrue(decision.facts.filterIsInstance<Fact.AttemptRequested>().size <= 1)
                    assertTrue(checkNotNull(current.slot.wakeAt()) > now)
                    if (command == Command.Advance) {
                        assertEquals(Decision.Unchanged.NOT_DUE, rules.decide(current, command, time))
                    }
                }
            }
        }
    }
}
