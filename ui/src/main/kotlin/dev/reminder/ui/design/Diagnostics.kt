package dev.reminder.ui.design

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.reminder.api.*
import dev.reminder.ui.AgendaModel

internal val Capability.label get() = when (this) {
    Capability.NOTIFICATIONS -> "Уведомления"
    Capability.CHANNEL -> "Каналы сигналов"
    Capability.EXACT -> "Точные сигналы"
    Capability.FULL_SCREEN -> "Полный экран"
    Capability.ALARM_VOLUME -> "Громкость будильника"
    Capability.INTERRUPTION_FILTER -> "Режим «Не беспокоить»"
    Capability.BACKGROUND -> "Работа в фоне"
}

internal val Capability.hint get() = when (this) {
    Capability.NOTIFICATIONS -> "Без уведомлений можно пропустить сигнал."
    Capability.CHANNEL -> "Разрешите всплывающие уведомления."
    Capability.EXACT -> "Сигнал может прийти с задержкой."
    Capability.FULL_SCREEN -> "Для показа на заблокированном экране."
    Capability.ALARM_VOLUME -> "Увеличьте громкость будильника."
    Capability.INTERRUPTION_FILTER -> "Проверьте исключения для будильников."
    Capability.BACKGROUND -> "Снимите ограничения фоновой работы."
}

@Composable
fun DiagnosticScreen(
    status: Map<Capability, Availability>,
    batteryExempt: Boolean,
    log: List<String>,
    onAccess: (Capability) -> Unit,
    onPinWidget: (() -> Unit)?,
    onTest: () -> Unit,
    onClose: () -> Unit,
) {
    Page {
        LazyColumn(contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, modifier = Modifier.background(Color.White, CircleShape)) {
                        Symbol(Mark.BACK, "Назад", Sage)
                    }
                    Text("Настройки сигналов", Modifier.padding(start = 12.dp), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().background(Mist, CardShape).padding(18.dp)) {
                    Text("Проверка напоминаний", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("На открытом экране Android может показать баннер. Для проверки полного экрана заблокируйте телефон после запуска теста.",
                        Modifier.padding(vertical = 10.dp), color = Ink)
                    Action("Создать тест через 1–2 мин", onTest)
                }
            }
            if (onPinWidget != null) item {
                OutlinedButton(onClick = onPinWidget, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                    Text("Добавить виджет")
                }
            }
            items(Capability.entries, key = { it.name }) { item ->
                Row(Modifier.fillMaxWidth().clip(CardShape).background(Color.White)
                    .clickable { onAccess(item) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.label, color = Ink, fontWeight = FontWeight.SemiBold)
                        if (status[item] != Availability.AVAILABLE) Text(item.hint, color = Muted, fontSize = 14.sp)
                    }
                    if (status[item] == Availability.AVAILABLE) Symbol(Mark.DONE, "Доступно", Sage)
                    else Text(if (status[item] == Availability.UNKNOWN) "Проверить" else "Настроить",
                        Modifier.padding(start = 8.dp), color = Sage, fontWeight = FontWeight.Bold)
                }
            }
            item {
                val extra = when (Build.MANUFACTURER.lowercase()) {
                    "samsung" -> "Проверьте, что Reminder не находится в списке приложений в глубоком сне."
                    "xiaomi", "poco", "redmi" -> "В настройках приложения разрешите фоновый автозапуск."
                    else -> "Если пропускаете сигналы, проверьте ограничения расхода батареи для Reminder."
                }
                Text(if (batteryExempt) "Исключение из оптимизации батареи включено." else extra,
                    Modifier.padding(8.dp), color = Muted, fontSize = 14.sp)
                Text("Журнал на устройстве", Modifier.padding(vertical = 12.dp), fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
            if (log.isEmpty()) item { Text("Пока нет событий", color = Muted) }
            items(log) { Text(it, color = Muted, fontSize = 14.sp) }
        }
    }
}

@Composable
fun AgendaContent(
    agenda: Agenda,
    model: AgendaModel,
    missing: Set<Capability>,
    onAccess: (Capability) -> Unit,
    onSettings: () -> Unit,
    onEditor: (ReminderId?) -> Unit,
    onAlarm: (String) -> Unit,
) {
    var review by remember { mutableStateOf<Reminder?>(null) }
    HomeScreen(
        items = remember(agenda) { agenda.cards() }, missing = missing, onAccess = onAccess,
        onSettings = onSettings, onAdd = { onEditor(null) },
        onEdit = { item -> when (item.status) {
            Status.RINGING -> onAlarm(item.id)
            Status.REVIEW -> review = item
            Status.SCHEDULED -> onEditor(ReminderId(item.id))
            Status.DONE -> Unit
        } },
        onDone = { it.action?.let { token -> model.answer(token, Answer.COMPLETE) } },
        onDelete = { model.delete(it.edit) },
    )
    review?.let { row ->
        AlertDialog(
            onDismissRequest = { review = null },
            title = { Text("Пропущено") }, text = { Text(row.title) },
            confirmButton = { TextButton(onClick = {
                review = null
                row.action?.let { model.answer(it, Answer.COMPLETE) }
            }) { Text("Готово") } },
            dismissButton = { TextButton(onClick = {
                review = null
                row.action?.let { model.answer(it, Answer.DEFER) }
            }) { Text("Через 10 минут") } },
        )
    }
}

@Composable
fun LoadingScreen(error: Boolean, retry: () -> Unit) {
    Page {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (error) {
                Text("Не удалось открыть напоминания. Проверьте, что устройство разблокировано и есть свободное место.",
                    Modifier.padding(bottom = 16.dp))
                Action("Повторить", retry)
            } else CircularProgressIndicator()
        }
    }
}
