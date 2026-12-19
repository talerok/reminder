package dev.reminder.application

import dev.reminder.api.*
import dev.reminder.domain.Command
import dev.reminder.domain.ContentRef
import dev.reminder.domain.Decision
import dev.reminder.domain.Rules
import dev.reminder.domain.ReminderId as DomainId
import dev.reminder.domain.State
import dev.reminder.domain.wakeAt
import dev.reminder.ports.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

internal class Commands(
    private val store: ScheduleStore,
    private val content: UnlockedContent,
    private val rules: Rules,
    private val time: TimeSource,
    private val capabilities: CapabilityReader,
    private val outbox: Outbox,
    private val contentLock: Mutex,
    private val scope: CoroutineScope,
    private val diagnostics: DiagnosticSink,
) : EditReminders, RespondToReminder {

    override fun preview(schedule: ScheduleInput): Preview = when (val decision = rules.create(
        DomainId("preview"), ContentRef("preview"), schedule.pattern().rule(), time.sample().snapshot(),
    )) {
        is Decision.Changed -> Preview.Valid(decision.current.schedule.first,
            checkNotNull((decision.current.state as State.Active).wakeAt()))
        is Decision.Rejected -> Preview.Invalid((decision.failure.error() as? Rejection.InvalidInput)?.reason ?: InputError.OUT_OF_RANGE)
        else -> Preview.Invalid(InputError.OUT_OF_RANGE)
    }

    override suspend fun create(command: Create): WriteResult {
        val series = UUID.nameUUIDFromBytes("create/${command.id.value}".toByteArray()).toString()
        return execute(RequestIdentity(RequestKey(command.id.value), Operation.CREATE, SeriesKey(series),
            null, null, null, command.schedule.pattern()), command.title)
    }

    override suspend fun edit(command: Edit): WriteResult {
        val button = command.target.action.key()
        return execute(RequestIdentity(RequestKey(command.id.value), Operation.EDIT, button.slot.series,
            command.target.definitionVersion, button, null, (command.schedule as? Change.Replace)?.value?.pattern()),
            (command.title as? Change.Replace)?.value)
    }

    override suspend fun delete(command: Delete): WriteResult {
        val target = command.target
        val button = (target as? EditToken.Active)?.action?.key()
        val key = button?.slot?.series ?: SeriesKey((target as EditToken.Finished).reminder.value)
        val version = when (target) {
            is EditToken.Active -> target.definitionVersion
            is EditToken.Finished -> target.definitionVersion
        }
        return execute(RequestIdentity(RequestKey(command.id.value), Operation.DELETE, key, version, button, null, null))
    }

    override suspend fun respond(command: Respond): WriteResult {
        val button = command.target.key()
        return execute(RequestIdentity(RequestKey(command.id.value), Operation.valueOf(command.answer.name),
            button.slot.series, null, button, null, null))
    }

    // Closing an activity cancels the caller's wait, not an accepted command or the stop effect.
    private suspend fun execute(initial: RequestIdentity, title: TitleText? = null): WriteResult =
        scope.async { process(initial, title) }.await()

    private suspend fun process(initial: RequestIdentity, title: TitleText?): WriteResult {
        val result = if (title == null) commit(initial) else contentLock.withLock {
            val ce = content.current() ?: return@withLock WriteResult.Rejected(Rejection.Unavailable.LOCKED)
            rules.validateTitle(title.value)?.let { return@withLock WriteResult.Rejected(it.error()) }
            val text = PrivateTitle(rules.normalizeTitle(title.value))
            val old = store.read { receipt(initial.key) }
            if (old !is StoreResult.Success) return@withLock WriteResult.Rejected(Rejection.Unavailable.STORAGE)
            val receipt = old.value
            if (receipt != null) {
                val key = receipt.request.replacementText
                if (key == null || initial.copy(replacementText = key) != receipt.request)
                    return@withLock WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED)
                return@withLock when (ce.matches(key, text).value()) {
                    true -> WriteResult.Committed(receipt.toReceipt(), true)
                    false -> WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED)
                    null -> WriteResult.Rejected(Rejection.Unavailable.STORAGE)
                }
            }
            when (val prep = ce.prepare(initial.series, initial.key, text)) {
                Preparation.RequestMismatch -> WriteResult.Rejected(Rejection.Conflict.COMMAND_ID_REUSED)
                Preparation.Unavailable -> WriteResult.Rejected(Rejection.Unavailable.STORAGE)
                is Preparation.Prepared -> {
                    val result = commit(initial.copy(replacementText = prep.ref))
                    if (result is WriteResult.Rejected && store.read { references(prep.ref) }.value() == false) {
                        ce.discardVersion(prep.ref)
                    }
                    result
                }
            }
        }
        if (result is WriteResult.Committed || result is WriteResult.OutcomeUnknown) outbox.flush()
        if (result is WriteResult.Committed && !result.replayed &&
            (initial.operation == Operation.COMPLETE || initial.operation == Operation.DEFER)) {
            safely(Unit) { diagnostics.append(ObservationRecord(time.sample().now, EventCode.ANSWERED, null, null)) }
        }
        return result
    }

    private suspend fun commit(request: RequestIdentity): WriteResult {
        val exact = capabilities.inspect()[AccessKind.EXACT] == AccessLevel.ALLOWED
        val now = time.sample().snapshot()
        val result = store.write<WriteResult> {
            fun refuse(reason: Rejection) = Transaction.Rollback(WriteResult.Rejected(reason))
            receipt(request.key)?.let {
                return@write if (it.request == request) Transaction.Rollback(WriteResult.Committed(it.toReceipt(), true))
                else refuse(Rejection.Conflict.COMMAND_ID_REUSED)
            }
            val previous = when (val found = series(request.series)) {
                is Lookup.Found -> found.record
                Lookup.Missing -> null
                Lookup.Corrupt -> return@write refuse(Rejection.Unavailable.CORRUPT_RECORD)
            }
            val decision = if (request.operation == Operation.CREATE) {
                if (previous != null) return@write refuse(Rejection.Conflict.COMMAND_ID_REUSED)
                rules.create(DomainId(request.series.value), ContentRef(checkNotNull(request.replacementText).value),
                    checkNotNull(request.replacementSchedule).rule(), now)
            } else {
                if (previous == null || previous.state == SeriesState.Deleted)
                    return@write refuse(Rejection.Conflict.NOT_FOUND)
                val model = previous.domain(rules) ?: return@write refuse(Rejection.Unavailable.CORRUPT_RECORD)
                val command = when (request.operation) {
                    Operation.EDIT -> Command.Edit(request.token(), request.replacementText?.let { ContentRef(it.value) },
                        request.replacementSchedule?.rule())
                    Operation.DELETE -> Command.Delete(request.token())
                    Operation.DEFER -> Command.Defer(checkNotNull(request.expectedButton).action())
                    Operation.COMPLETE -> Command.Complete(checkNotNull(request.expectedButton).action())
                    Operation.CREATE -> error("Create handled separately")
                }
                rules.decide(model, command, now)
            }
            val current = when (decision) {
                is Decision.Rejected -> return@write refuse(decision.failure.error())
                is Decision.Unchanged -> checkNotNull(previous)
                is Decision.Changed -> {
                    persist(previous, decision, now)
                    signals(now.now)
                    plan(now.now, exact)
                    queue(Effect.RefreshWidget, now.now)
                    decision.current.record()
                }
            }
            val outcome = if (decision is Decision.Unchanged) SavedOutcome.UNCHANGED else when (request.operation) {
                Operation.CREATE, Operation.EDIT -> SavedOutcome.SAVED
                Operation.DEFER -> SavedOutcome.RESCHEDULED
                Operation.COMPLETE -> SavedOutcome.COMPLETED
                Operation.DELETE -> SavedOutcome.DELETED
            }
            val receipt = StoredReceipt(request, outcome, current.definitionVersion, current.slot?.key)
            record(receipt)
            Transaction.Commit(WriteResult.Committed(receipt.toReceipt(), false))
        }
        return when (result) {
            is StoreResult.Success -> result.value
            StoreResult.Unavailable -> WriteResult.Rejected(Rejection.Unavailable.STORAGE)
            StoreResult.CommitUnknown -> WriteResult.OutcomeUnknown(CommandId(request.key.value))
        }
    }
}
