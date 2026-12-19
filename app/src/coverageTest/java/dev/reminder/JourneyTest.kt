package dev.reminder

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.reminder.ui.MainActivity
import dev.reminder.alarm.Intents
import dev.reminder.ports.*
import dev.reminder.platform.signal.AlarmAudio
import java.time.Instant
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
internal class JourneyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun text(label: String): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        return ui.onNodeWithText(label)
    }

    @Before fun home() {
        Emulator.checkTarget()
        text("Новое напоминание").assertIsDisplayed()
    }

    @Test fun settingsRoutesAreCorrectWithoutOpeningExternalScreens() {
        Emulator.allowNotifications()
        ui.onNodeWithContentDescription("Настройки сигналов").performClick()
        text("Проверка напоминаний").assertExists()
        val actual = mutableListOf<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                actual.add(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        val routes = mapOf(
            "Уведомления" to Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            "Каналы сигналов" to Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS,
            "Точные сигналы" to Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            "Полный экран" to Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
            "Громкость будильника" to Settings.ACTION_SOUND_SETTINGS,
            "Режим «Не беспокоить»" to Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS,
            "Работа в фоне" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        )
        Emulator.instrumentation.addMonitor(monitor)
        try {
            for ((label, action) in routes) {
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
                text(label).performClick()
                ui.waitForIdle()
                val intent = actual.single()
                Assert.assertEquals(label, action, intent.action)
                if (intent.data != null) Assert.assertEquals("package:" + Emulator.PACKAGE, intent.dataString)
                if (intent.hasExtra(Settings.EXTRA_APP_PACKAGE)) {
                    Assert.assertEquals(Emulator.PACKAGE, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
                }
                actual.clear()
            }
        } finally {
            Emulator.instrumentation.removeMonitor(monitor)
        }
        Emulator.instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        text("Новое напоминание").assertIsDisplayed()
    }

    @Test fun createShortcutOpensEditorOnTopOfDiagnosticsAndBackDiscardsIt() {
        ui.onNodeWithContentDescription("Настройки сигналов").performClick()
        text("Проверка напоминаний").assertExists()
        ui.activityRule.scenario.onActivity { activity ->
            // ActivityScenario matches teardown events using the original launcher intent.
            val original = activity.intent
            try {
                Emulator.instrumentation.callActivityOnNewIntent(activity,
                    Intent(activity, MainActivity::class.java).setAction(Intents.ADD))
            } finally {
                activity.intent = original
            }
        }
        text("Сохранить").assertIsDisplayed()
        Emulator.instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        text("Планов\nпока нет").assertIsDisplayed()
    }

    @Test fun unavailableSystemToneFallsBackAndOldStopCannotStopNewPlayback() = runBlocking {
        Emulator.allowNotifications()
        val context = object : android.content.ContextWrapper(Emulator.app) {
            override fun getContentResolver(): android.content.ContentResolver = error("system tone unavailable")
        }
        val ended = CompletableDeferred<Unit>()
        val playing = CompletableDeferred<Unit>()
        val adapter = AlarmAudio(context, Emulator.app.notifications) { ended.complete(Unit) }
        val member = AttemptKey(SlotKey(SeriesKey("tone"), 1), 1)
        val session = SessionKey("audio", 2)
        val play = SignalPlan.Play(session, mapOf(member to Instant.now().plusSeconds(10)))
        withContext(Dispatchers.Main) {
            adapter.attach { if (it.code == EventCode.PLAYBACK_STARTED) playing.complete(Unit) }
            adapter.onServiceStarted()
            try {
                Assert.assertEquals(Applied.Accepted, adapter.playback.apply(play))
                withTimeout(5_000) { playing.await() }
                adapter.playback.apply(SignalPlan.Stop(session.copy(generation = 1)))
                Assert.assertTrue(adapter.isActive())
                Assert.assertFalse(ended.isCompleted)
                adapter.playback.apply(SignalPlan.Stop(session))
                Assert.assertTrue(ended.isCompleted)
                Assert.assertFalse(adapter.isActive())
            } finally {
                adapter.onServiceDestroyed()
            }
        }
    }

    @Test fun invalidTitleAndDiscard() {
        text("Новое напоминание").performClick()
        text("Сохранить").performClick()
        text("Напишите, о чём напомнить.").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextReplacement("я".repeat(121))
        text("121 / 120").assertExists()
        text("Сохранить").performClick()
        text("Сократите текст до 120 символов.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Назад").performScrollTo().performClick()
        text("Планов\nпока нет").assertIsDisplayed()
    }

    @Test fun createRepeatRecreateEditCancelAndDelete() {
        val name = "Купить билеты"
        val updated = "Купить два билета"
        text("Новое напоминание").performClick()
        text("+30 мин").performScrollTo().performClick()
        text("Один раз").performScrollTo().performClick()
        text("Каждый день").performClick()
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(name)
        ui.activityRule.scenario.recreate()
        text("Каждый день").assertExists()
        ui.onNode(hasSetTextAction()).assertTextContains(name)
        text("Сохранить").performClick()
        text(name).performClick()
        text("Изменить напоминание").assertExists()
        ui.onNode(hasSetTextAction()).performTextReplacement(updated)
        text("Сохранить").performClick()
        text(updated).assertIsDisplayed()
        fun ask() {
            ui.onNodeWithContentDescription("Действия с «$updated»").performClick()
            text("Удалить").performClick()
            text("Удалить напоминание?").assertIsDisplayed()
        }
        ask()
        text("Отмена").performClick()
        text(updated).assertIsDisplayed()
        ask()
        text("Удалить").performClick()
        text("Планов\nпока нет").assertIsDisplayed()
    }

    @Test fun diagnosticsTestReminderCanBeCompletedAndRemovedFromArchive() {
        ui.onNodeWithContentDescription("Настройки сигналов").performClick()
        text("Проверка напоминаний").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Журнал на устройстве"))
        text("Журнал на устройстве").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        text("Создать тест через 1–2 мин").performClick()
        val name = "Проверка сигнала"
        text(name).assertIsDisplayed()
        text("Готово").performClick()
        text("Планов\nпока нет").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Готово · 1"))
        text("Готово · 1").performClick()
        val options = hasContentDescription("Действия с «$name»")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(options)
        ui.onNode(options).performClick()
        text("Удалить").performClick()
        text("Удалить напоминание?").assertIsDisplayed()
        text("Удалить").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("К планам").fetchSemanticsNodes().isEmpty() }
    }
}
