package dev.reminder.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.reminder.alarm.Intents
import dev.reminder.api.*
import dev.reminder.app
import dev.reminder.application.ReminderRuntime
import dev.reminder.platform.access.Destination
import dev.reminder.ports.AccessKind
import dev.reminder.ports.EventCode
import dev.reminder.ui.design.*
import dev.reminder.widget.ReminderWidget
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.*

internal class MainActivity : ComponentActivity() {
    private var runtime by mutableStateOf<ReminderRuntime?>(null)
    private var error by mutableStateOf(false)
    private var settings by mutableStateOf(false)
    private var status by mutableStateOf(emptyMap<Capability, Availability>())
    private var journal by mutableStateOf(emptyList<String>())
    private var add = false
    private var refreshing = false
    private val widgets by lazy { AppWidgetManager.getInstance(this) }
    private val agenda by viewModels<AgendaModel> {
        val engine = checkNotNull(runtime)
        val user = checkNotNull(engine.unlocked())
        viewModelFactory { initializer { AgendaModel(user.agenda, user.edit, engine.boot.respond) } }
    }
    private val editor by viewModels<EditorModel> {
        val user = checkNotNull(runtime?.unlocked())
        viewModelFactory { initializer { EditorModel(createSavedStateHandle(), user.edit, user.draft, user.receipts) } }
    }
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.light(0, 0), SystemBarStyle.light(0, 0))
        add = savedInstanceState == null && intent.action == Intents.ADD
        settings = savedInstanceState?.getBoolean("settings") == true
        setContent {
            ReminderTheme {
                if (runtime == null) {
                    LoadingScreen(error, ::refresh)
                    return@ReminderTheme
                }
                LaunchedEffect(agenda) { agenda.messages.collect { show(it) } }
                LaunchedEffect(editor) { editor.messages.collect { show(it) } }
                val data by agenda.items.collectAsStateWithLifecycle()
                val draft by editor.current.collectAsStateWithLifecycle()
                val ringing = (data as? Load.Ready<Agenda>)?.value?.active
                    ?.firstOrNull { it.timing is Timing.AwaitingAnswer }
                LaunchedEffect(ringing?.token, ringing?.timing) {
                    if (ringing != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        startActivity(AlarmActivity.intent(this@MainActivity, ringing.token.action.occurrence.reminder.value))
                    }
                }
                BackHandler(enabled = draft != null || settings) {
                    if (draft != null) editor.close() else settings = false
                }
                val current = draft
                when {
                    current != null -> EditorScreen(current, editor::accept, editor::close)
                    settings -> DiagnosticScreen(status, app.access.batteryExempt(), journal, ::requestAccess,
                        if (widgets.isRequestPinAppWidgetSupported) ::pinWidget else null, ::testAlarm) { settings = false }
                    data is Load.Ready -> AgendaContent(
                        (data as Load.Ready<Agenda>).value, agenda,
                        status.filterValues { it == Availability.LIMITED }.keys, ::requestAccess,
                        onSettings = { settings = true; loadDiagnostics() },
                        onEditor = editor::open,
                        onAlarm = { startActivity(AlarmActivity.intent(this, it)) },
                    )
                    else -> LoadingScreen(data is Load.Error, ::refresh)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("settings", settings)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intents.ADD) {
            settings = false
            if (runtime == null) add = true else editor.open()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (refreshing) return
        refreshing = true
        error = false
        lifecycleScope.launch {
            try {
                val engine = checkNotNull(app.runtime())
                checkNotNull(engine.unlocked())
                val first = runtime == null
                runtime = engine
                editor.resume()
                if (add) {
                    add = false
                    editor.open()
                }
                loadDiagnostics()
                withContext(Dispatchers.IO) {
                    app.restore(if (first) ReconcileReason.PROCESS_START else ReconcileReason.ACCESS_CHANGED)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = true
                show("Не удалось обновить напоминания")
            } finally {
                refreshing = false
            }
        }
    }

    private fun loadDiagnostics() {
        lifecycleScope.launch {
            val check = withContext(Dispatchers.IO) { runtime?.unlocked()?.readiness?.inspect() }
            status = (check as? ReadResult.Available)?.value?.capabilities.orEmpty()
            if (!settings) return@launch
            val clock = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss").withZone(ZoneId.systemDefault())
            journal = withContext(Dispatchers.IO) {
                runCatching { app.storage.recent() }.getOrDefault(emptyList()).map {
                    val label = when (it.code) {
                        EventCode.REQUESTED -> "Запрошен сигнал"
                        EventCode.REGISTERED -> "Сигнал назначен"
                        EventCode.RECEIVED -> "Получен сигнал"
                        EventCode.SERVICE_STARTED -> "Служба запущена"
                        EventCode.SERVICE_REFUSED -> "Запуск службы отклонён"
                        EventCode.FOCUS_DENIED -> "Звук недоступен"
                        EventCode.PLAYBACK_STARTED -> "Плеер запущен"
                        EventCode.PLAYBACK_FAILED -> "Ошибка звука"
                        EventCode.SCREEN_SHOWN -> "Окно показано"
                        EventCode.SESSION_ENDED -> "Звонок завершён"
                        EventCode.ANSWERED -> "Ответ принят"
                    }
                    "${clock.format(it.at)}   $label"
                }
            }
        }
    }

    private var testing = false
    private fun testAlarm() {
        if (testing) return
        val edit = runtime?.unlocked()?.edit ?: return
        testing = true
        val deadline = LocalDateTime.now().plusMinutes(2).withSecond(0).withNano(0)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    edit.create(Create(CommandId(UUID.randomUUID().toString()), TitleText("Проверка сигнала"),
                        ScheduleInput(deadline, Frequency.ONCE)))
                }
                if (result is WriteResult.Committed) {
                    settings = false
                    show("Проверка в " + deadline.format(DateTimeFormatter.ofPattern("HH:mm")))
                } else show("Не удалось поставить тестовый сигнал")
            } finally {
                testing = false
            }
        }
    }

    private fun show(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun pinWidget() {
        widgets.requestPinAppWidget(ComponentName(this, ReminderWidget::class.java), null, null)
    }

    private fun requestAccess(access: Capability) {
        val uri = Uri.fromParts("package", packageName, null)
        for (destination in app.access.destinations(AccessKind.valueOf(access.name)) + Destination.APPLICATION_DETAILS) {
            val intent = when (destination) {
                Destination.NOTIFICATION_PERMISSION -> {
                    if (Build.VERSION.SDK_INT >= 33 && status[access] != Availability.AVAILABLE &&
                        !getPreferences(MODE_PRIVATE).getBoolean("notificationsAsked", false)) {
                        getPreferences(MODE_PRIVATE).edit { putBoolean("notificationsAsked", true) }
                        requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        return
                    }
                    continue
                }
                Destination.APPLICATION_NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                Destination.CHANNEL -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, app.access.blockedChannel())
                Destination.EXACT_ALARMS -> Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri)
                Destination.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= 34)
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, uri) else continue
                Destination.SOUND -> Intent(Settings.ACTION_SOUND_SETTINGS)
                Destination.INTERRUPTION_FILTER -> Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
                Destination.APPLICATION_DETAILS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
                Destination.OEM_HELP -> continue
            }
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        show("Откройте настройки Reminder вручную")
    }
}
