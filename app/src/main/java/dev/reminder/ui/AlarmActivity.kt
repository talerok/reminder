package dev.reminder.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.reminder.app
import dev.reminder.api.AlarmItem
import dev.reminder.api.Answer
import dev.reminder.application.BootUseCases
import dev.reminder.ui.design.*
import kotlinx.coroutines.launch

internal class AlarmActivity : ComponentActivity() {
    private var boot by mutableStateOf<BootUseCases?>(null)
    private var preferred by mutableStateOf<String?>(null)
    private val model by viewModels<SignalModel> {
        val api = checkNotNull(boot)
        viewModelFactory { initializer { SignalModel(api.alarm, api.respond, api.report) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.light(0, 0), SystemBarStyle.light(0, 0))
        preferred = intent.data?.lastPathSegment
        lifecycleScope.launch {
            boot = runCatching { app.runtime()?.boot }.getOrNull()
            if (boot == null) finishAndRemoveTask()
        }
        setContent {
            ReminderTheme {
                if (boot == null) return@ReminderTheme
                LaunchedEffect(model) {
                    model.messages.collect { Toast.makeText(this@AlarmActivity, it, Toast.LENGTH_LONG).show() }
                }
                val data by model.items.collectAsStateWithLifecycle()
                if (data is Load.Loading) return@ReminderTheme
                val alerts = (data as? Load.Ready<List<AlarmItem>>)?.value.orEmpty()
                val item = alerts.firstOrNull { it.token.occurrence.reminder.value == preferred } ?: alerts.firstOrNull()
                if (item == null) {
                    LaunchedEffect(Unit) { finishAndRemoveTask() }
                } else {
                    BackHandler { /* Back does not acknowledge the reminder. */ }
                    LaunchedEffect(item.attempt) {
                        withFrameNanos { }
                        model.displayed(item)
                    }
                    AlarmScreen(item, onDone = { model.answer(item, Answer.COMPLETE) },
                        onSnooze = { model.answer(item, Answer.DEFER) })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        preferred = intent.data?.lastPathSegment
    }

    companion object {
        fun intent(context: Context, id: String) = Intent(context, AlarmActivity::class.java)
            .setData(Uri.Builder().scheme("reminder").authority("alarm").appendPath(id).build())
    }
}
