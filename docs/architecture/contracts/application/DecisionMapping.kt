package dev.reminder.application

import dev.reminder.api.Rejection
import dev.reminder.domain.Failure
import dev.reminder.domain.Reminder
import dev.reminder.ports.SeriesRecord

/** The mapping belongs to the application, not to the storage adapter. */
internal interface DecisionMapping {
    fun encode(current: Reminder): SeriesRecord
    fun reject(failure: Failure): Rejection
}
