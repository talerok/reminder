package dev.reminder.storage

import dev.reminder.ports.*
import java.time.Instant
import java.time.LocalDateTime

internal fun SeriesRecord.row(): SeriesRow {
    val slot = (state as? SeriesState.Active)?.slot
    val t = slot?.timing
    val status = when (t) {
        is StoredTiming.Retrying -> "RETRYING"
        is StoredTiming.Review -> "REVIEW"
        is StoredTiming.Scheduled -> if (t.deferred) "DEFERRED" else "CALENDAR"
        null -> if (state == SeriesState.Finished) "FINISHED" else "DELETED"
    }
    val next = when (t) {
        is StoredTiming.Retrying -> t.retry
        is StoredTiming.Scheduled -> t.due
        is StoredTiming.Review -> t.resume
        null -> null
    }
    return SeriesRow(key.value, definitionVersion, content.value, pattern.first.toString(), pattern.rule.name, status,
        slot?.key?.slot?.ordinal, slot?.key?.revision, slot?.anchor?.toString(), slot?.coveredThrough?.toString(),
        slot?.lastAttempt, next?.toEpochMilli(), (t as? StoredTiming.Retrying)?.intended?.toEpochMilli(),
        (t as? StoredTiming.Retrying)?.decided?.toEpochMilli(), (t as? StoredTiming.Review)?.missed?.toEpochMilli())
}

internal fun SeriesRow.record(): SeriesRecord {
    val key = SeriesKey(id)
    val status = when (state) {
        "FINISHED" -> SeriesState.Finished
        "DELETED" -> SeriesState.Deleted
        else -> {
            val timing = when (state) {
                "CALENDAR", "DEFERRED" -> StoredTiming.Scheduled(Instant.ofEpochMilli(checkNotNull(nextMs)), state == "DEFERRED")
                "RETRYING" -> StoredTiming.Retrying(Instant.ofEpochMilli(checkNotNull(intendedMs)),
                    decidedMs?.let(Instant::ofEpochMilli), Instant.ofEpochMilli(checkNotNull(nextMs)))
                "REVIEW" -> StoredTiming.Review(Instant.ofEpochMilli(checkNotNull(missedMs)), nextMs?.let(Instant::ofEpochMilli))
                else -> error("Unknown timing")
            }
            SeriesState.Active(OpenSlot(ButtonKey(SlotKey(key, checkNotNull(ordinal)), checkNotNull(revision)),
                LocalDateTime.parse(checkNotNull(anchor)), LocalDateTime.parse(checkNotNull(covered)), checkNotNull(attempts), timing))
        }
    }
    return SeriesRecord(key, version, ContentKey(content), Pattern(LocalDateTime.parse(first), Rule.valueOf(recurrence)), status)
}

internal fun StoredReceipt.row(): ReceiptRow = with(request) {
    ReceiptRow(key.value, series.value, operation.name, expectedVersion, expectedButton?.slot?.ordinal,
        expectedButton?.revision, replacementText?.value, replacementSchedule?.first?.toString(),
        replacementSchedule?.rule?.name, outcome.name, versionAtCommit, buttonAtCommit?.slot?.ordinal,
        buttonAtCommit?.revision)
}

internal fun ReceiptRow.record(): StoredReceipt {
    val key = SeriesKey(series)
    return StoredReceipt(RequestIdentity(RequestKey(id), Operation.valueOf(operation), key, expectedVersion,
        expectedOrdinal?.let { ButtonKey(SlotKey(key, it), checkNotNull(expectedRevision)) },
        replacement?.let(::ContentKey), first?.let { Pattern(LocalDateTime.parse(it), Rule.valueOf(checkNotNull(recurrence))) }),
        SavedOutcome.valueOf(outcome), version, ordinal?.let { ButtonKey(SlotKey(key, it), checkNotNull(revision)) })
}

internal fun ClosedSlot.row(): ClosedRow = ClosedRow(key.series.value, key.ordinal, content.value,
    anchor.toString(), coveredThrough.toString(), endedAt.toEpochMilli(), reason.name)

internal fun ClosedRow.record(): ClosedSlot = ClosedSlot(SlotKey(SeriesKey(series), ordinal), ContentKey(content),
    LocalDateTime.parse(anchor), LocalDateTime.parse(covered), Instant.ofEpochMilli(endedMs), Closure.valueOf(reason))

internal fun ObservationRecord.row(test: Boolean = false): ObservationRow = ObservationRow(
    atMs = at.toEpochMilli(), code = code.name, session = session?.id, generation = session?.generation,
    series = attempt?.slot?.series?.value, ordinal = attempt?.slot?.ordinal, number = attempt?.number,
    wake = wake?.id, wakeGeneration = wake?.generation, test = test,
)

internal fun ObservationRow.record(): ObservationRecord = ObservationRecord(
    Instant.ofEpochMilli(atMs), EventCode.valueOf(code),
    session?.let { SessionKey(it, checkNotNull(generation)) },
    series?.let { AttemptKey(SlotKey(SeriesKey(it), checkNotNull(ordinal)), checkNotNull(number)) },
    wake?.let { RegistrationKey(it, checkNotNull(wakeGeneration)) },
)
