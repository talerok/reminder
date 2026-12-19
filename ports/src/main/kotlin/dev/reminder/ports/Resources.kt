package dev.reminder.ports

public fun Effect.resource(): Resource = when (this) {
    is Effect.Register -> Resource.Alarm(record.key)
    is Effect.Cancel -> Resource.Alarm(registration)
    is Effect.Signal -> Resource.Speaker
    is Effect.Notify -> Resource.Notification(when (val p = plan) {
        is NoticePlan.Show -> p.target.attempt
        is NoticePlan.Hide -> p.attempt
    })
    Effect.RefreshWidget -> Resource.Widget
    is Effect.EraseSeries -> Resource.Erasure(series)
    is Effect.ExportHistory -> Resource.History(slot)
}
