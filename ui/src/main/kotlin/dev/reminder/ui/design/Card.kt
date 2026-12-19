package dev.reminder.ui.design

import dev.reminder.api.*
import java.time.Instant

enum class Status { RINGING, SCHEDULED, REVIEW, DONE }

data class Reminder(
    val id: String,
    val edit: EditToken,
    val title: String,
    val at: Instant,
    val repeat: Frequency,
    val status: Status,
    val snoozed: Boolean = false,
    val missed: Long = 0,
    val registration: Registration = Registration.NOT_REQUIRED,
) {
    val action: ActionToken? get() = (edit as? EditToken.Active)?.action
}

internal val Caption.display get() = when (this) {
    is Caption.Visible -> title.value
    Caption.Hidden -> "Напоминание"
    Caption.Missing -> "Название недоступно"
}

fun Agenda.cards(): List<Reminder> = active.map { row ->
    val timing = row.timing
    val (at, status) = when (timing) {
        is Timing.Scheduled -> timing.due to Status.SCHEDULED
        is Timing.AwaitingAnswer -> timing.intended to Status.RINGING
        is Timing.Review -> timing.missed to Status.REVIEW
    }
    Reminder(row.token.action.occurrence.reminder.value, row.token, row.caption.display, at,
        row.frequency, status, (timing as? Timing.Scheduled)?.deferred == true, row.missedSlots, row.registration)
} + finished.map { Reminder(it.token.reminder.value, it.token, it.caption.display, Instant.EPOCH, Frequency.ONCE, Status.DONE) }

internal val Registration.hint get() = when (this) {
    Registration.EXACT, Registration.NOT_REQUIRED -> null
    Registration.APPROXIMATE -> "Сигнал может прийти с задержкой"
    Registration.QUEUED -> "В очереди на постановку"
    Registration.PENDING -> "Проверяем постановку сигнала…"
    Registration.FAILED -> "Не удалось поставить сигнал. Проверьте настройки."
}

val Rejection.message: String get() = when (this) {
    is Rejection.Conflict -> "Напоминание изменилось. Обновите данные."
    is Rejection.InvalidInput -> when (reason) {
        InputError.BLANK_TITLE -> "Напишите, о чём напомнить."
        InputError.TITLE_TOO_LONG -> "Сократите текст до 120 символов."
        InputError.NONEXISTENT_LOCAL_TIME -> "При переводе часов это время пропускается."
        else -> "Выберите время в будущем."
    }
    is Rejection.Unavailable -> "Не удалось сохранить. Проверьте доступность хранилища."
}
