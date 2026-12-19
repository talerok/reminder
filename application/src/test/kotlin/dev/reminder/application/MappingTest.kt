package dev.reminder.application

import dev.reminder.api.*
import dev.reminder.domain.Failure
import dev.reminder.domain.Rules
import dev.reminder.ports.*
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MappingTest {
    private val due = Instant.parse("2026-03-27T09:00:00Z")
    private val first = due.atOffset(ZoneOffset.UTC).toLocalDateTime()
    private val id = SeriesKey("series")
    private val button = ButtonKey(SlotKey(id, 22), 6)
    private val attempt = AttemptKey(button.slot, 4)
    private val pattern = Pattern(first, Rule.ONCE)
    private val slot = OpenSlot(button, first, first, 4, StoredTiming.Scheduled(due, false))
    private val row = SeriesRecord(id, 7, ContentKey("ref"), pattern, SeriesState.Active(slot))

    @Test fun activeStatesRoundTripWithoutLosingAnchorAttemptOrRevision() {
        for (frequency in Frequency.entries) {
            val input = ScheduleInput(first, frequency)
            val repeat = frequency != Frequency.ONCE
            val resume = if (repeat) due.plusSeconds(86400) else null
            val variants = listOf(
                StoredTiming.Scheduled(due, false) to Timing.Scheduled(due, false),
                StoredTiming.Scheduled(due.plusSeconds(600), true) to Timing.Scheduled(due.plusSeconds(600), true),
                StoredTiming.Retrying(due, null, due.plusSeconds(300)) to Timing.AwaitingAnswer(due, due.plusSeconds(300)),
                StoredTiming.Retrying(due, due.plusSeconds(1), due.plusSeconds(301)) to Timing.AwaitingAnswer(due, due.plusSeconds(301)),
                StoredTiming.Review(due, resume) to Timing.Review(due, resume),
            )
            for ((stored, expected) in variants) {
                val record = row.copy(pattern = input.pattern(), state = SeriesState.Active(slot.copy(timing = stored)))
                assertEquals(frequency.name, record.pattern.rule.name)
                assertEquals(record, checkNotNull(record.domain(Rules())).record())
                assertEquals(button, record.editToken().action.key())
                assertEquals(expected, stored.api())
                assertEquals(when (expected) {
                    is Timing.Scheduled -> expected.due
                    is Timing.AwaitingAnswer -> expected.retry
                    is Timing.Review -> expected.resume
                }, stored.next())
            }
        }
    }

    @Test fun closedStatesAndCorruptRecordsAreDistinct() {
        for (state in listOf(SeriesState.Deleted, SeriesState.Finished)) {
            val closed = row.copy(state = state)
            assertNull(closed.slot)
            assertEquals(closed, checkNotNull(closed.domain(Rules())).record())
        }
        assertNull(row.copy(definitionVersion = 0).domain(Rules()))
        assertNull(row.copy(key = SeriesKey("other")).domain(Rules()))
    }

    @Test fun receiptsDescribeTheOriginalCommit() {
        val request = RequestIdentity(RequestKey("cmd"), Operation.EDIT, id, 7, button, row.content, pattern)
        assertEquals(button, request.token().active!!.key())
        for (outcome in SavedOutcome.entries) {
            val active = outcome != SavedOutcome.COMPLETED && outcome != SavedOutcome.DELETED
            val receipt = StoredReceipt(request, outcome, 8, button.takeIf { active }).toReceipt()
            assertEquals(CommandId("cmd"), receipt.command)
            assertEquals(ReminderId("series"), receipt.reminder)
            assertEquals(outcome.name, receipt.disposition.name)
            assertEquals(when (outcome) {
                SavedOutcome.COMPLETED -> EditToken.Finished(ReminderId("series"), 8)
                SavedOutcome.DELETED -> null
                else -> EditToken.Active(button.api(), 8)
            }, receipt.currentAtCommit)
        }
    }

    @Test fun failuresKeepTheirRecoveryCategory() {
        for (error in InputError.entries) {
            assertEquals(Rejection.InvalidInput(error), Failure.valueOf(error.name).error())
        }
        assertEquals(Rejection.Unavailable.CORRUPT_RECORD, Failure.INVALID_SNAPSHOT.error())
        assertEquals(Rejection.Unavailable.INVALID_POLICY, Failure.INVALID_POLICY.error())
        assertEquals(Rejection.Conflict.STALE_OCCURRENCE, Failure.STALE_OCCURRENCE.error())
        assertEquals(Rejection.Conflict.STALE_DEFINITION, Failure.STALE_DEFINITION.error())
        assertEquals(Rejection.Conflict.INVALID_TRANSITION, Failure.INVALID_TRANSITION.error())
    }

    @Test fun supersedingEffectsShareExactlyOneResource() {
        val key = RegistrationKey("exact", 77)
        val session = SessionKey("sound", 9)
        val target = AlertTarget(attempt, button, due)
        val resources = listOf(
            Effect.Register(RegistrationRecord(key, due, Mode.EXACT, Phase.REQUESTED)) to Effect.Cancel(key),
            Effect.Notify(NoticePlan.Show(target, NoticeMode.SERVICE, true)) to Effect.Notify(NoticePlan.Hide(attempt)),
            Effect.Signal(SignalPlan.Play(session, mapOf(attempt to due))) to Effect.Signal(SignalPlan.Stop(session)),
        )
        resources.forEach { (first, last) -> assertEquals(first.resource(), last.resource()) }
        val others = listOf(Effect.RefreshWidget, Effect.ExportHistory(button.slot), Effect.EraseSeries(id))
        assertEquals(6, (resources.map { it.first } + others).map { it.resource() }.distinct().size)
        assertNotEquals(Effect.Notify(NoticePlan.Hide(attempt)).resource(),
            Effect.Notify(NoticePlan.Hide(attempt.copy(number = 5))).resource())
    }

    @Test fun userContentNeverAppearsInDefaultLogs() {
        val secret = "PRIVATE REMINDER 987"
        val command = Create(CommandId("1"), TitleText(secret), ScheduleInput(first, Frequency.ONCE))
        for (value in listOf(command, command.title, Caption.Visible(command.title), PrivateTitle(secret))) {
            assertFalse(value.toString().contains(secret))
        }
    }

    @Test fun adapterErrorsUseFallbackButCancellationEscapes() = runTest {
        assertEquals(false, safely(false) { error("adapter failed") })
        val cancellation = CancellationException("stop")
        try {
            safely(false) { throw cancellation }
            fail("Cancellation swallowed")
        } catch (caught: CancellationException) {
            assertSame(cancellation, caught)
        }
    }
}
