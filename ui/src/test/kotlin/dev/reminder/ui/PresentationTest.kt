package dev.reminder.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.reminder.api.*
import dev.reminder.ui.design.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PresentationTest {
    private val dispatcher = StandardTestDispatcher()
    private val token = ActionToken(OccurrenceId(ReminderId("item"), 1), 2)
    private val editToken = EditToken.Active(token, 4)
    private val due = Instant.parse("2030-01-10T09:00:00Z")
    private val input = ScheduleInput(LocalDateTime.ofInstant(due, ZoneOffset.UTC), Frequency.DAILY)
    private val draft = Draft(editToken, TitleText("Private"), input, input.first, due.plusSeconds(600), true)
    private val saved = SavedStateHandle()
    private val requests = mutableListOf<Any>()
    private val lookups = mutableListOf<CommandId>()
    private val seen = mutableListOf<SignalObservation>()
    private val models = mutableListOf<androidx.lifecycle.ViewModel>()
    private var response: suspend (CommandId) -> WriteResult = { accepted(it) }
    private var receipt: suspend (CommandId) -> ReadResult<Receipt?> = { ReadResult.Available(null) }
    private var load: suspend (ReminderId) -> ReadResult<Draft?> = { ReadResult.Available(draft) }

    private fun accepted(id: CommandId) = WriteResult.Committed(
        Receipt(id, token.occurrence.reminder, Disposition.SAVED, editToken), false)
    private val edit = object : EditReminders {
        override fun preview(schedule: ScheduleInput) = Preview.Valid(schedule.first, schedule.first.toInstant(ZoneOffset.UTC))
        override suspend fun create(command: Create): WriteResult { requests.add(command); return response(command.id) }
        override suspend fun edit(command: Edit): WriteResult { requests.add(command); return response(command.id) }
        override suspend fun delete(command: Delete): WriteResult { requests.add(command); return response(command.id) }
    }
    private val respond = RespondToReminder { requests.add(it); response(it.id) }
    private fun editor() = EditorModel(saved, edit, ReadDraft { load(it) }, FindReceipt {
        lookups.add(it)
        receipt(it)
    }).also { models.add(it) }
    private val item = AlarmItem(token, AttemptRef(token.occurrence, 1), null, Caption.Hidden, due, due.plusSeconds(300))
    private fun signal() = SignalModel(ObserveAlarm { flowOf(ReadResult.Available(listOf(item))) },
        respond, ReportSignal { seen += it }).also { models.add(it) }

    @Before fun main() { Dispatchers.setMain(dispatcher) }

    @After fun reset() {
        models.forEach { it.viewModelScope.cancel() }
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    @Test fun renameOnlyDoesNotReplaceSnoozedTime() = runTest(dispatcher) {
        val model = editor()
        model.open(token.occurrence.reminder)
        runCurrent()
        model.accept(EditorEvent.Rename(TitleText("New")))
        model.accept(EditorEvent.Save)
        model.accept(EditorEvent.Save)
        model.accept(EditorEvent.SetSchedule(input))
        assertTrue(model.current.value?.submission is Submission.Saving)
        advanceUntilIdle()
        val actual = requests.single() as Edit
        assertEquals(Change.Keep, actual.schedule)
        assertEquals(Change.Replace(TitleText("New")), actual.title)
        assertEquals(editToken, actual.target)
        assertNull(model.current.value)
        assertFalse(saved.contains("pending"))
    }

    @Test fun changedTimeKeepsTitleAndUpdatesPreview() = runTest(dispatcher) {
        val model = editor()
        model.open(token.occurrence.reminder)
        runCurrent()
        val changed = input.copy(first = input.first.plusDays(2))
        model.accept(EditorEvent.SetSchedule(changed))
        assertEquals(changed.first, (model.current.value!!.preview as Preview.Valid).local)
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        val actual = requests.single() as Edit
        assertEquals(Change.Keep, actual.title)
        assertEquals(Change.Replace(changed), actual.schedule)
    }

    @Test fun invalidInputPreservesDraftAndResubmissionGetsNewId() = runTest(dispatcher) {
        val model = editor()
        model.open()
        runCurrent()
        response = { WriteResult.Rejected(Rejection.InvalidInput(InputError.BLANK_TITLE)) }
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        assertTrue(model.current.value!!.submission is Submission.Refused)
        model.accept(EditorEvent.Rename(TitleText("Text")))
        assertEquals(Submission.Idle, model.current.value!!.submission)
        response = { accepted(it) }
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        assertEquals(2, requests.size)
        assertNotEquals((requests.first() as Create).id, (requests.last() as Create).id)
    }

    @Test fun unknownCommitIsResolvedByReceiptWithoutResubmission() = runTest(dispatcher) {
        val model = editor()
        model.open()
        runCurrent()
        response = { WriteResult.OutcomeUnknown(it) }
        receipt = { ReadResult.Available(accepted(it).receipt) }
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        assertEquals((requests.single() as Create).id, lookups.single())
        assertNull(model.current.value)
        assertTrue(saved.keys().isEmpty())
    }

    @Test fun lostResponseAndUnavailableReceiptSurviveRecreationWithoutPrivateText() = runTest(dispatcher) {
        val model = editor()
        model.open()
        runCurrent()
        model.accept(EditorEvent.Rename(TitleText("unsaved secret")))
        response = { error("Commit acknowledgement lost") }
        receipt = { ReadResult.Unavailable(Rejection.Unavailable.STORAGE) }
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        assertEquals(setOf("pending"), saved.keys())
        val pending = CommandId(checkNotNull(saved.get<String>("pending")))
        model.accept(EditorEvent.Save)
        assertTrue(model.current.value!!.submission is Submission.Resolving)
        receipt = { ReadResult.Available(accepted(it).receipt) }
        editor()
        advanceUntilIdle()
        assertEquals(listOf(pending, pending), lookups)
        assertEquals(1, requests.size)
        assertFalse(saved.contains("pending"))
    }

    @Test fun missingReceiptPermitsExplicitRetryOnly() = runTest(dispatcher) {
        val model = editor()
        model.open()
        runCurrent()
        response = { WriteResult.OutcomeUnknown(it) }
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        assertEquals(Submission.Idle, model.current.value!!.submission)
        assertEquals(1, requests.size)
        assertTrue(model.messages.first().contains("не найдена"))
    }

    @Test fun lateReadCannotReopenClosedOrReplaceNewerEditor() = runTest(dispatcher) {
        val gate = CompletableDeferred<ReadResult<Draft?>>()
        load = { gate.await() }
        val model = editor()
        model.open(token.occurrence.reminder)
        runCurrent()
        model.close()
        model.open()
        runCurrent()
        gate.complete(ReadResult.Available(draft))
        advanceUntilIdle()
        assertNull(model.current.value!!.source)
        assertEquals("", model.current.value!!.title.value)
    }

    @Test fun unavailableDraftIsNotTreatedAsNewReminder() = runTest(dispatcher) {
        load = { ReadResult.Unavailable(Rejection.Unavailable.LOCKED) }
        val model = editor()
        model.open(ReminderId("locked"))
        advanceUntilIdle()
        model.accept(EditorEvent.Save)
        assertNull(model.current.value)
        assertTrue(requests.isEmpty())
        assertTrue(model.messages.first().isNotBlank())
    }

    @Test fun conflictReloadFetchesFreshToken() = runTest(dispatcher) {
        val model = editor()
        model.open(token.occurrence.reminder)
        runCurrent()
        response = { WriteResult.Rejected(Rejection.Conflict.STALE_OCCURRENCE) }
        model.accept(EditorEvent.Save)
        advanceUntilIdle()
        load = { ReadResult.Available(draft.copy(token = editToken.copy(definitionVersion = 8))) }
        model.accept(EditorEvent.Reload)
        advanceUntilIdle()
        assertEquals(8L, model.current.value!!.source!!.token.definitionVersion)
    }

    @Test fun agendaAllowsOtherSeriesWhileFirstResponseIsPending() = runTest(dispatcher) {
        val feed = MutableStateFlow<ReadResult<Agenda>>(ReadResult.Available(Agenda(emptyList(), emptyList())))
        val model = AgendaModel(ObserveAgenda { feed }, edit, respond).also { models.add(it) }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.items.collect() }
        runCurrent()
        assertTrue(model.items.value is Load.Ready)
        val gate = CompletableDeferred<Unit>()
        response = { gate.await(); WriteResult.Rejected(Rejection.Conflict.STALE_OCCURRENCE) }
        model.answer(token, Answer.DEFER)
        model.delete(editToken)
        model.delete(EditToken.Finished(ReminderId("other"), 1))
        runCurrent()
        assertEquals(2, requests.size)
        assertTrue(requests[0] is Respond && requests[1] is Delete)
        gate.complete(Unit)
        feed.value = ReadResult.Unavailable(Rejection.Unavailable.STORAGE)
        runCurrent()
        assertTrue(model.items.value is Load.Error)
        assertTrue(model.messages.first().isNotBlank())
        response = { WriteResult.OutcomeUnknown(it) }
        model.delete(editToken)
        runCurrent()
        assertEquals(3, requests.size)
    }

    @Test fun alarmReportsOnlyOneDisplayPerAttemptAndSerializesAnswers() = runTest(dispatcher) {
        val model = signal()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.items.collect() }
        model.displayed(item)
        model.displayed(item.copy(caption = Caption.Visible(TitleText("Name"))))
        model.displayed(item.copy(attempt = AttemptRef(token.occurrence, 2)))
        response = { WriteResult.Rejected(Rejection.Conflict.STALE_OCCURRENCE) }
        model.answer(item, Answer.DEFER)
        model.answer(item, Answer.COMPLETE)
        runCurrent()
        assertEquals(listOf(1L, 2L), seen.map { it.attempt!!.number })
        assertTrue(seen.all { it.event == Observation.SCREEN_SHOWN })
        assertEquals(Answer.DEFER, (requests.single() as Respond).answer)
        assertTrue(model.messages.first().isNotEmpty())
        response = { WriteResult.OutcomeUnknown(it) }
        model.answer(item, Answer.COMPLETE)
        runCurrent()
        assertEquals(2, requests.size)
        assertTrue(model.messages.first().contains("результат"))
    }

    @Test fun cardsDistinguishHiddenMissingAndCompleted() {
        val agenda = Agenda(listOf(
            AgendaItem(editToken, Caption.Visible(draft.title), Frequency.DAILY, Timing.Scheduled(due, true), Registration.EXACT, 2),
            AgendaItem(editToken, Caption.Hidden, Frequency.ONCE, Timing.AwaitingAnswer(due, due.plusSeconds(300)), Registration.PENDING, 0),
            AgendaItem(editToken, Caption.Missing, Frequency.WEEKLY, Timing.Review(due, null), Registration.NOT_REQUIRED, 1)),
            listOf(FinishedItem(EditToken.Finished(ReminderId("done"), 1), Caption.Visible(TitleText("Archived")))))
        val cards = agenda.cards()
        assertEquals(listOf(Status.SCHEDULED, Status.RINGING, Status.REVIEW, Status.DONE), cards.map { it.status })
        assertTrue(cards.first().snoozed)
        assertEquals("Напоминание", cards[1].title)
        assertEquals("Название недоступно", cards[2].title)
        assertNull(cards.last().action)
        assertFalse(draft.toString().contains("Private"))
    }

    @Test fun allStatusMessagesAndCalendarLabelsAreDefined() {
        assertNull(Registration.EXACT.hint)
        assertNull(Registration.NOT_REQUIRED.hint)
        listOf(Registration.PENDING, Registration.APPROXIMATE, Registration.QUEUED, Registration.FAILED)
            .forEach { assertFalse(it.hint.isNullOrBlank()) }
        InputError.entries.forEach { assertTrue(Rejection.InvalidInput(it).message.isNotBlank()) }
        assertTrue(Rejection.Unavailable.LOCKED.message.isNotBlank())
        Capability.entries.forEach { assertTrue(it.label.isNotBlank() && it.hint.isNotBlank()) }
        assertEquals(4, Frequency.entries.map { it.label }.distinct().size)
        val day = LocalDate.of(2026, 12, 31)
        assertEquals("Сегодня", day.relative(day))
        assertEquals("Вчера", day.minusDays(1).relative(day))
        assertEquals("Завтра", day.plusDays(1).relative(day))
        assertTrue(day.plusDays(2).relative(day).endsWith("2027"))
    }
}
