package dev.reminder.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.reminder.api.*
import dev.reminder.api.Frequency as Repeat
import dev.reminder.api.Capability as Access
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    items: List<Reminder>,
    missing: Set<Access>,
    onAccess: (Access) -> Unit,
    onSettings: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Reminder) -> Unit,
    onDone: (Reminder) -> Unit,
    onDelete: (Reminder) -> Unit,
) {
    var archive by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Reminder?>(null) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            today = LocalDate.now()
        }
    }
    val (done, active) = remember(items) { items.sortedWith(compareBy<Reminder>({ it.status.ordinal }, { it.at })).partition { it.status == Status.DONE } }
    val first = active.firstOrNull()
    val later = active.drop(1)
    val showDone = archive && done.isNotEmpty()
    val needsAccess = listOf(Access.NOTIFICATIONS, Access.CHANNEL, Access.EXACT, Access.FULL_SCREEN, Access.ALARM_VOLUME).firstOrNull { it in missing }

    Page {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { Brand() }
                    IconButton(onClick = onSettings, modifier = Modifier.background(Color.White, CircleShape)) {
                        Symbol(Mark.BELL, "Настройки сигналов", Sage)
                    }
                }
            }
            item {
                Hero(first, today, { if (first == null) onAdd() else onEdit(first) },
                    { if (first != null) onDone(first) }, { deleting = first })
            }
            first?.registration?.hint?.let { status ->
                item { Text(status, Modifier.padding(horizontal = 10.dp), color = Muted) }
            }
            if (needsAccess != null) item {
                Row(
                    Modifier.fillMaxWidth().clip(CardShape).background(Color(0xFFFFF2CD))
                        .clickable { onAccess(needsAccess) }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(needsAccess.label, color = Ink, fontWeight = FontWeight.SemiBold)
                        Text(needsAccess.hint, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Настроить", Modifier.padding(start = 8.dp), color = Ink, fontWeight = FontWeight.Bold)
                }
            }
            if (later.isEmpty() && done.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp)) {
                    Text("Если пропустить сигнал", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Напоминание повторится через 5 минут. Выберите «Готово» или отложите его ещё на 10 минут.",
                        Modifier.padding(top = 6.dp), color = Muted, lineHeight = 22.sp,
                    )
                }
            }
            if (later.isNotEmpty() || done.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    val planned = "Дальше · ${later.size}"
                    val completed = "Готово · ${done.size}"
                    Text(if (showDone) completed else planned, Modifier.weight(1f), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (done.isNotEmpty()) TextButton(onClick = { archive = !archive }) {
                        Text(if (showDone) "К планам" else completed, color = Muted)
                    }
                }
            }
            items(if (showDone) done.asReversed() else later, key = { it.id }) { reminder ->
                ReminderRow(reminder, today, { onEdit(reminder) }, { onDone(reminder) }, { deleting = reminder })
            }
        }
        Action("Новое напоминание", onAdd, Modifier.fillMaxWidth().padding(vertical = 12.dp), icon = Mark.PLUS)
    }
    deleting?.let { reminder ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить напоминание?") },
            text = { Text(if (reminder.repeat == Repeat.ONCE) reminder.title else reminder.title + "\nБудущие повторы тоже будут удалены.") },
            confirmButton = {
                TextButton(onClick = { deleting = null; onDelete(reminder) }) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun Hero(item: Reminder?, today: LocalDate, open: () -> Unit, done: () -> Unit, delete: () -> Unit) {
    val time = item?.at?.atZone(ZoneId.systemDefault())
    val ringing = item?.status == Status.RINGING
    val date = time?.toLocalDate()?.relative(today)
    val large = LocalDensity.current.fontScale > 1.25f
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(Mist).clickable(onClick = open)) {
        val sceneWidth = minOf(236.dp, maxWidth * if (large) .4f else .68f)
        Sunrise(Modifier.align(Alignment.BottomEnd).width(sceneWidth))
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 20.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                val caption = when {
                    ringing -> "Сейчас"
                    item?.status == Status.REVIEW -> "Пропущено · $date"
                    item == null -> today.format(DateFormat)
                    item.snoozed -> "Отложено · $date"
                    item.repeat != Repeat.ONCE -> "$date · ${item.repeat.label}"
                    else -> date.orEmpty()
                }
                Symbol(Mark.CLOCK, color = Sage)
                Spacer(Modifier.width(6.dp))
                Text(caption.uppercase(), Modifier.weight(1f), fontSize = 12.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold, color = Sage)
                if (item != null) Options(item, open, delete)
            }
            if (time == null) {
                Text("Планов\nпока нет", fontSize = 34.sp, lineHeight = 37.sp, letterSpacing = (-1).sp, fontWeight = FontWeight.Bold, color = Ink)
                Spacer(Modifier.height(20.dp))
                Text("Добавьте\nнапоминание", color = Ink, modifier = Modifier.fillMaxWidth(.54f))
                Spacer(Modifier.height(18.dp))
            } else {
                Text(time.format(ClockFormat), color = Ink, fontWeight = FontWeight.SemiBold, letterSpacing = (-2).sp,
                    fontSize = if (large) 42.sp else 66.sp, lineHeight = if (large) 48.sp else 72.sp)
                Text(item.title, Modifier.fillMaxWidth(if (large) .69f else .54f), color = Ink,
                    fontSize = 20.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(20.dp))
                Button(onClick = done, modifier = Modifier.heightIn(min = 48.dp)) {
                    Symbol(Mark.CHECK, color = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text("Готово", fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(item: Reminder, today: LocalDate, open: () -> Unit, done: () -> Unit, delete: () -> Unit) {
    val completed = item.status == Status.DONE
    val time = item.at.atZone(ZoneId.systemDefault())
    val caption = buildString {
        append(time.toLocalDate().relative(today))
        append(", ")
        append(time.format(ClockFormat))
        if (item.status == Status.REVIEW) append(" · Пропущено")
        if (item.missed > 0) append(" · Ещё ${item.missed} пропущено")
        if (item.snoozed) append(" · Отложено")
        if (item.repeat != Repeat.ONCE) append(" · ${item.repeat.label}")
    }
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(Color.White)
            .clickable(enabled = !completed, onClick = open).padding(horizontal = 4.dp, vertical = 10.dp)
            .heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (completed) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Symbol(Mark.DONE, "Выполнено")
        } else IconButton(onClick = done) {
            Symbol(Mark.EMPTY, "Выполнить «${item.title}»", color = Muted)
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(item.title, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            if (!completed) Text(caption, color = Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Options(item, open, delete)
    }
}

@Composable
private fun Options(item: Reminder, open: () -> Unit, delete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Symbol(Mark.MORE, "Действия с «${item.title}»") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (item.status != Status.DONE) DropdownMenuItem(
                text = { Text(when (item.status) { Status.RINGING -> "Открыть сигнал"; Status.REVIEW -> "Действия"; else -> "Изменить" }) },
                onClick = { expanded = false; open() },
            )
            DropdownMenuItem(
                text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                onClick = { expanded = false; delete() },
            )
        }
    }
}
