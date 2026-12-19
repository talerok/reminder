package dev.reminder.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import dev.reminder.api.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

public class DesktopWidget(
    private val context: Context,
    private val provider: ComponentName,
    private val art: Int,
    private val action: (WidgetAction) -> PendingIntent,
) : WidgetRenderer {
    private val date = DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("ru"))
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    override suspend fun updateAll(item: ReadResult<WidgetItem?>): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        if (manager.getAppWidgetIds(provider).isEmpty()) return true
        val sizes = mapOf(
            SizeF(190f, 90f) to WidgetSize.COMPACT,
            SizeF(240f, 135f) to WidgetSize.STANDARD,
            SizeF(300f, 185f) to WidgetSize.EXPANDED,
        )
        manager.updateAppWidget(provider, RemoteViews(sizes.mapValues { render(item, it.value) }))
        return item is ReadResult.Available
    }

    private fun render(result: ReadResult<WidgetItem?>, size: WidgetSize): RemoteViews {
        val next = (result as? ReadResult.Available)?.value
        val compact = size == WidgetSize.COMPACT
        val local = when (val t = next?.timing) {
            is Timing.AwaitingAnswer -> t.intended
            is Timing.Review -> t.missed
            is Timing.Scheduled -> t.due
            null -> null
        }?.atZone(ZoneId.systemDefault())
        val header = when (next?.timing) {
            is Timing.AwaitingAnswer -> context.getString(R.string.now)
            is Timing.Review -> context.getString(R.string.missed)
            is Timing.Scheduled -> context.getString(R.string.widget_date, local?.format(date))
            null -> context.getString(R.string.next)
        }
        val name = when (val caption = next?.caption) {
            is Caption.Visible -> caption.title.value
            null -> context.getString(R.string.empty_prompt)
            else -> context.getString(R.string.private_title)
        }
        return RemoteViews(context.packageName, R.layout.widget).apply {
            setOnClickPendingIntent(android.R.id.background, action(WidgetAction.Open))
            setOnClickPendingIntent(R.id.add, action(WidgetAction.Create))
            setImageViewResource(R.id.hills, art)
            setViewVisibility(R.id.hills, if (compact) View.INVISIBLE else View.VISIBLE)
            setTextViewText(R.id.heading, header)
            setTextViewText(R.id.time, local?.format(clock) ?: context.getString(
                if (result is ReadResult.Unavailable) R.string.unavailable else R.string.empty))
            setTextViewText(R.id.title, name)
            setInt(R.id.title, "setMaxLines", if (size == WidgetSize.EXPANDED) 2 else 1)
            setTextViewTextSize(R.id.title, TypedValue.COMPLEX_UNIT_SP, if (compact) 14f else 16f)
            setViewVisibility(R.id.actions, if (compact || next == null) View.GONE else View.VISIBLE)
            setOnClickPendingIntent(R.id.done, next?.let { action(WidgetAction.Complete(it.token)) })
            setOnClickPendingIntent(R.id.snooze, next?.let { action(WidgetAction.Defer(it.token)) })
        }
    }
}
