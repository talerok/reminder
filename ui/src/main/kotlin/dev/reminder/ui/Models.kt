package dev.reminder.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.reminder.api.*
import dev.reminder.ui.design.message
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

private fun newId() = CommandId(UUID.randomUUID().toString())

private fun <T> Flow<ReadResult<T>>.load(): Flow<Load<T>> = map {
    when (it) {
        is ReadResult.Available -> Load.Ready(it.value)
        is ReadResult.Unavailable -> Load.Error(it.reason)
    }
}

class AgendaModel(
    agenda: ObserveAgenda,
    private val edit: EditReminders,
    private val respond: RespondToReminder,
) : ViewModel() {
    val items = agenda.observe().load().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Load.Loading)
    private val feedback = Channel<String>(Channel.BUFFERED)
    val messages = feedback.receiveAsFlow()
    private val busy = mutableSetOf<ReminderId>()

    fun answer(token: ActionToken, answer: Answer) = submit(token.occurrence.reminder) {
        respond.respond(Respond(newId(), token, answer))
    }

    fun delete(token: EditToken) {
        val id = when (token) {
            is EditToken.Active -> token.action.occurrence.reminder
            is EditToken.Finished -> token.reminder
        }
        submit(id) { edit.delete(Delete(newId(), token)) }
    }

    private fun submit(id: ReminderId, operation: suspend () -> WriteResult) {
        if (!busy.add(id)) return
        viewModelScope.launch {
            try {
                when (val result = operation()) {
                    is WriteResult.Rejected -> feedback.send(result.reason.message)
                    is WriteResult.OutcomeUnknown -> feedback.send("Проверяем результат действия")
                    is WriteResult.Committed -> Unit
                }
            } finally {
                busy.remove(id)
            }
        }
    }
}

class EditorModel(
    private val saved: SavedStateHandle,
    private val edit: EditReminders,
    private val drafts: ReadDraft,
    private val receipts: FindReceipt,
) : ViewModel() {
    private val state = MutableStateFlow<EditorState?>(null)
    val current = state.asStateFlow()
    private val feedback = Channel<String>(Channel.BUFFERED)
    val messages = feedback.receiveAsFlow()
    private var sequence = 0

    init {
        saved.get<String>("pending")?.let { resolve(CommandId(it)) }
    }

    fun open(id: ReminderId? = null) {
        if (saved.contains("pending")) return
        val ticket = ++sequence
        viewModelScope.launch {
            val draft = if (id == null) null else (drafts.read(id) as? ReadResult.Available)?.value
            if (ticket != sequence) return@launch
            if (id != null && draft == null) {
                feedback.send("Напоминание уже изменилось или недоступно")
                return@launch
            }
            val local = draft?.effectiveDue?.atZone(ZoneId.systemDefault())?.toLocalDateTime()
                ?: LocalDateTime.now().plusMinutes(10).withSecond(0).withNano(0)
            val input = ScheduleInput(local, draft?.originalSchedule?.frequency ?: Frequency.ONCE)
            state.value = EditorState(draft, draft?.title ?: TitleText(""), input, false,
                edit.preview(input), Submission.Idle)
        }
    }

    fun close() {
        sequence++
        state.value = null
    }

    fun accept(event: EditorEvent) {
        val old = state.value ?: return
        if (old.submission is Submission.Saving || old.submission is Submission.Resolving) return
        when (event) {
            is EditorEvent.Rename -> state.value = old.copy(title = event.title, submission = Submission.Idle)
            is EditorEvent.SetSchedule -> state.value = old.copy(schedule = event.schedule, scheduleEdited = true,
                preview = edit.preview(event.schedule), submission = Submission.Idle)
            EditorEvent.Reload -> open(old.source?.token?.action?.occurrence?.reminder)
            EditorEvent.Save -> save(old)
        }
    }

    private fun save(draft: EditorState) {
        val id = newId()
        saved["pending"] = id.value
        state.value = draft.copy(submission = Submission.Saving(id))
        viewModelScope.launch {
            val result = try {
                val source = draft.source
                if (source == null) edit.create(Create(id, draft.title, draft.schedule))
                else edit.edit(Edit(id, source.token,
                    if (draft.title == source.title) Change.Keep else Change.Replace(draft.title),
                    if (draft.scheduleEdited) Change.Replace(draft.schedule) else Change.Keep))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                WriteResult.OutcomeUnknown(id)
            }
            when (result) {
                is WriteResult.Committed -> { saved.remove<String>("pending"); close() }
                is WriteResult.Rejected -> {
                    saved.remove<String>("pending")
                    state.value = state.value?.copy(submission = Submission.Refused(result.reason))
                    if (state.value == null) feedback.send(result.reason.message)
                }
                is WriteResult.OutcomeUnknown -> resolve(id)
            }
        }
    }

    private fun resolve(id: CommandId) {
        state.value = state.value?.copy(submission = Submission.Resolving(id))
        viewModelScope.launch {
            when (val read = receipts.find(id)) {
                is ReadResult.Available -> {
                    saved.remove<String>("pending")
                    if (read.value != null) close()
                    else {
                        state.value = state.value?.copy(submission = Submission.Idle)
                        feedback.send("Запись не найдена. Повторите сохранение.")
                    }
                }
                is ReadResult.Unavailable -> feedback.send("Не удалось проверить сохранение. Вернитесь в приложение для повтора.")
            }
        }
    }

    fun resume() {
        if (state.value?.submission !is Submission.Saving) saved.get<String>("pending")?.let { resolve(CommandId(it)) }
    }
}

class SignalModel(
    alarm: ObserveAlarm,
    private val respond: RespondToReminder,
    private val report: ReportSignal,
) : ViewModel() {
    val items = alarm.observe().load().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Load.Loading)
    private val feedback = Channel<String>(Channel.BUFFERED)
    val messages = feedback.receiveAsFlow()
    private var shown: AttemptRef? = null
    private var pending = false

    fun displayed(item: AlarmItem) {
        if (shown == item.attempt) return
        shown = item.attempt
        viewModelScope.launch {
            report.report(SignalObservation(item.session, java.time.Instant.now(), Observation.SCREEN_SHOWN, item.attempt))
        }
    }

    fun answer(item: AlarmItem, answer: Answer) {
        if (pending) return
        pending = true
        viewModelScope.launch {
            try {
                val result = respond.respond(Respond(newId(), item.token, answer))
                if (result is WriteResult.Rejected) feedback.send(result.reason.message)
                if (result is WriteResult.OutcomeUnknown) feedback.send("Проверьте результат действия")
            } finally {
                pending = false
            }
        }
    }
}
