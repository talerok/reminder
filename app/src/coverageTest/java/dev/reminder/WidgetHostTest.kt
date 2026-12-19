package dev.reminder

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.widget.ReminderWidget
import dev.reminder.widget.R as WidgetR
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetHostTest {
    @Test fun widgetShowsCorrectStateAndResizesWithoutLeakingTitle() = runBlocking {
        Emulator.configure("appwidget grantbind --package dev.reminder.coverage --user 0")
        val app = Emulator.app
        val manager = AppWidgetManager.getInstance(app)
        val provider = ComponentName(app, ReminderWidget::class.java)
        val host = withContext(Dispatchers.Main) { AppWidgetHost(app, 7788) }
        val id = host.allocateAppWidgetId()
        try {
            assertTrue(manager.bindAppWidgetIdIfAllowed(id, provider))
            val view = withContext(Dispatchers.Main) {
                host.startListening()
                host.createView(app, id, manager.getAppWidgetInfo(id))
            }
            suspend fun resize(width: Int, height: Int) = withContext(Dispatchers.Main) {
                val density = app.resources.displayMetrics.density
                fun size(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).toInt(), View.MeasureSpec.EXACTLY)
                view.measure(size(width), size(height))
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            }
            fun text(id: Int) = view.findViewById<TextView>(id)?.text?.toString()
            fun actions() = view.findViewById<View>(WidgetR.id.actions)?.visibility
            suspend fun awaitView(test: () -> Boolean) {
                val ok = withTimeoutOrNull(5_000) {
                    while (!withContext(Dispatchers.Main) { test() }) delay(50)
                    true
                }
                if (ok != true) withContext(Dispatchers.Main) {
                    fail("Widget ${view.width}×${view.height}: ${text(WidgetR.id.heading)}, " +
                        "${text(WidgetR.id.time)}, ${text(WidgetR.id.title)}, actions=${actions()}")
                }
            }
            resize(330, 220)
            // Wait for the provider's initial asynchronous update before publishing test states.
            awaitView { text(WidgetR.id.time) == "Пока нет напоминаний" && actions() == View.GONE }
            val due = Instant.parse("2026-03-27T09:00:00Z")
            val token = ActionToken(OccurrenceId(ReminderId("widget"), 1), 2)
            val item = WidgetItem(token, Caption.Visible(TitleText("Забрать заказ")), Timing.Scheduled(due, false))
            assertTrue(app.widget.updateAll(ReadResult.Available(item)))
            val expected = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(due)
            awaitView { text(WidgetR.id.title) == "Забрать заказ" && text(WidgetR.id.time) == expected &&
                actions() == View.VISIBLE && view.findViewById<TextView>(WidgetR.id.title).maxLines == 2 }
            resize(270, 160)
            val alert = item.copy(caption = Caption.Hidden, timing = Timing.AwaitingAnswer(due, due.plusSeconds(300)))
            assertTrue(app.widget.updateAll(ReadResult.Available(alert)))
            awaitView { text(WidgetR.id.heading) == "Сейчас" && text(WidgetR.id.title) == "Напоминание" &&
                actions() == View.VISIBLE && view.findViewById<TextView>(WidgetR.id.title).maxLines == 1 }
            resize(215, 120)
            val review = item.copy(caption = Caption.Missing, timing = Timing.Review(due, null))
            assertTrue(app.widget.updateAll(ReadResult.Available(review)))
            awaitView { text(WidgetR.id.heading) == "Пропущено" && actions() == View.GONE }
            assertFalse(app.widget.updateAll(ReadResult.Unavailable(Rejection.Unavailable.STORAGE)))
            awaitView { text(WidgetR.id.time) == "Не удалось обновить" && actions() == View.GONE }
        } finally {
            host.stopListening()
            host.deleteAppWidgetId(id)
            Emulator.configure("appwidget revokebind --package dev.reminder.coverage --user 0")
        }
    }
}
