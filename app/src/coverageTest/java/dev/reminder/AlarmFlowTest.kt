package dev.reminder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.api.*
import dev.reminder.platform.signal.AlarmNotifications
import dev.reminder.ports.*
import dev.reminder.ui.MainActivity
import dev.reminder.widget.WidgetAction
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterIsInstance
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
internal class AlarmFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = Emulator.app
    private val title = TitleText("Проверить сигнал")
    private fun command() = CommandId(UUID.randomUUID().toString())

    @Test fun alarmManagerToForegroundPlaybackScreenAndWidgetAnswer() = runBlocking {
        Emulator.allowNotifications()
        Emulator.configure("cmd appops set dev.reminder.coverage SCHEDULE_EXACT_ALARM allow")
        val alarms = checkNotNull(app.getSystemService(AlarmManager::class.java))
        assertTrue(alarms.canScheduleExactAlarms())
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Новое напоминание").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        val engine = checkNotNull(app.runtime())
        val user = checkNotNull(engine.unlocked())
        val db = checkNotNull(app.storage.activeSchedule())
        suspend fun agenda(ready: (Agenda) -> Boolean = { true }) = withTimeout(10_000) {
            user.agenda.observe().filterIsInstance<ReadResult.Available<Agenda>>().first { ready(it.value) }.value
        }
        val created = user.edit.create(Create(command(), title,
            ScheduleInput(LocalDateTime.now().plusHours(1), Frequency.ONCE))) as WriteResult.Committed
        val id = created.receipt.reminder
        val seriesKey = SeriesKey(id.value)
        val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
        try {
            // Shorten the wait without changing the emulator clock. Use the actual generation and receiver.
            val at = Instant.ofEpochMilli(System.currentTimeMillis() + 3500)
            val key = (db.write {
                val row = (series(seriesKey) as Lookup.Found).record
                val slot = (row.state as SeriesState.Active).slot
                val alarm = registrations().single { it.mode == Mode.EXACT }
                put(row.copy(state = SeriesState.Active(slot.copy(timing = StoredTiming.Scheduled(at, true)))))
                put(alarm.copy(at = at))
                Transaction.Commit(alarm.key)
            } as StoreResult.Success).value
            assertEquals(Applied.Accepted, app.alarms.register(key, at, Mode.EXACT))
            assertEquals(at.toEpochMilli(), alarms.nextAlarmClock.triggerTime)
            val snooze = "Отложить на 10 минут"
            ui.waitUntil(20_000) { ui.onAllNodesWithText(snooze).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
            ui.onNodeWithText(snooze).assertIsDisplayed()
            withTimeout(10_000) {
                while (!app.storage.recent().map { it.code }.containsAll(listOf(EventCode.RECEIVED,
                        EventCode.SERVICE_STARTED, EventCode.SCREEN_SHOWN, EventCode.PLAYBACK_STARTED))) delay(100)
            }
            val notice = manager.activeNotifications.single { it.tag?.startsWith("attempt/" + id.value) == true }.notification
            assertEquals(Notification.CATEGORY_ALARM, notice.category)
            assertEquals(AlarmNotifications.VISUAL, notice.channelId)
            assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
            assertTrue(notice.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertEquals(listOf("Готово", "+10 мин"), notice.actions.map { it.title.toString() })
            assertTrue(notice.actions.all { it.actionIntent.isImmutable })
            Emulator.instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            ui.onNodeWithText(snooze).assertIsDisplayed()
            val active = agenda().active.single { it.token.action.occurrence.reminder == id }
            assertTrue(active.timing is Timing.AwaitingAnswer)
            val before = Instant.now()
            ui.onNodeWithText(snooze).performClick()
            val deferred = agenda { state ->
                state.active.any { it.timing is Timing.Scheduled && it.token.action.occurrence.reminder == id }
            }.active.single { it.token.action.occurrence.reminder == id }
            val timing = deferred.timing as Timing.Scheduled
            assertTrue(timing.deferred)
            assertTrue(timing.due in before.plusSeconds(599)..Instant.now().plusSeconds(601))
            withTimeout(10_000) {
                while (manager.activeNotifications.any { it.id == 301 || it.tag?.startsWith("attempt/" + id.value) == true }) delay(100)
            }
            assertFalse(ui.runOnUiThread { app.audio.isActive() })
            app.intents.widget(WidgetAction.Complete(deferred.token.action)).send()
            val completed = agenda { state -> state.finished.any { it.token.reminder == id } }
            assertTrue(completed.active.none { it.token.action.occurrence.reminder == id })
        } finally {
            val current = agenda()
            val token = current.active.firstOrNull { it.token.action.occurrence.reminder == id }?.token
                ?: current.finished.firstOrNull { it.token.reminder == id }?.token
            if (token != null) user.edit.delete(Delete(command(), token))
        }
    }
}
