package dev.reminder.ui.design

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.reminder.api.Frequency as Repeat
import dev.reminder.api.*
import dev.reminder.ui.EditorEvent
import dev.reminder.ui.EditorState
import dev.reminder.ui.Submission
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId


@Composable
fun EditorScreen(
    state: EditorState,
    onEvent: (EditorEvent) -> Unit,
    onClose: () -> Unit,
) {
    val title = state.title.value
    val time = state.schedule.first
    val repeat = state.schedule.frequency
    val focus = LocalFocusManager.current
    val busy = state.submission is Submission.Saving || state.submission is Submission.Resolving
    val changeTime: (LocalDateTime) -> Unit = {
        focus.clearFocus()
        onEvent(EditorEvent.SetSchedule(state.schedule.copy(first = it)))
    }
    Page {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose, modifier = Modifier.background(Color.White, RoundedCornerShape(16.dp))) {
                    Symbol(Mark.BACK, "Назад", Sage)
                }
                Text(
                    if (state.source == null) "Новое напоминание" else "Изменить напоминание",
                    Modifier.padding(start = 14.dp), color = Ink, fontSize = 21.sp,
                    lineHeight = 26.sp, fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(36.dp))
            TextField(
                value = title,
                onValueChange = {
                    onEvent(EditorEvent.Rename(TitleText(it.replace('\n', ' ').replace('\r', ' '))))
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp),
                label = { Text("О чём напомнить?", color = Muted, fontSize = 14.sp) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                textStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Ink),
                placeholder = { Text("Например, забрать заказ") },
                shape = CardShape,
                maxLines = 4,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color.White,
                ),
            )
            if (title.length >= 100) {
                Text("${title.length} / 120", Modifier.align(Alignment.End),
                    color = if (title.length > 120) MaterialTheme.colorScheme.error else Muted)
            }
            Spacer(Modifier.height(18.dp))
            TimePanel(time, changeTime)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10L, 30L, 60L).forEach { minutes ->
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Color.White)
                            .clickable(onClickLabel = "Установить через $minutes минут") { changeTime(afterMinutes(minutes)) }
                            .heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (minutes == 60L) "+1 час" else "+$minutes мин", color = Sage, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Column(Modifier.padding(top = 22.dp).clip(CardShape).background(Color.White)) {
                DateRow(time, changeTime)
                HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Mist)
                RepeatPicker(repeat) {
                    focus.clearFocus()
                    onEvent(EditorEvent.SetSchedule(state.schedule.copy(frequency = it)))
                }
            }
            if (state.source?.deferred == true && !state.scheduleEdited) {
                Text("Отложено. Время серии сохранится при смене названия.", Modifier.padding(top = 8.dp), color = Muted)
            } else if (repeat == Repeat.WEEKDAYS && time.dayOfWeek.value >= 6) {
                Text("Первый сигнал прозвучит в понедельник.", Modifier.padding(top = 8.dp), color = Muted)
            }
        }
        (state.submission as? Submission.Refused)?.let { refusal ->
            Text(refusal.reason.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            if (refusal.reason is Rejection.Conflict) TextButton(onClick = { onEvent(EditorEvent.Reload) }) {
                Text("Загрузить актуальную версию")
            }
        }
        Action(
            if (busy) "Сохранение…" else "Сохранить",
            onClick = {
                focus.clearFocus()
                if (!busy) onEvent(EditorEvent.Save)
            },
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            icon = Mark.CHECK, shape = RoundedCornerShape(19.dp),
        )
    }
}

private fun afterMinutes(minutes: Long) = LocalDateTime.now().plusMinutes(minutes).withSecond(0).withNano(0)

@Composable
private fun TimePanel(value: LocalDateTime, onChange: (LocalDateTime) -> Unit) {
    val context = LocalContext.current
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Mist)
            .clickable(onClickLabel = "Выбрать время") {
                TimePickerDialog(context, { _, h, m ->
                    onChange(value.toLocalDate().atTime(h, m))
                }, value.hour, value.minute, true).show()
            }.padding(horizontal = 20.dp, vertical = 17.dp),
    ) {
        val scale = LocalDensity.current.fontScale
        val dial = minOf(122.dp, maxWidth * .4f)
        val timeSize = ((maxWidth - dial - 8.dp).value / (2.78f * scale)).coerceAtMost(68f)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ВРЕМЯ", color = Sage, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.5.sp)
                Spacer(Modifier.height(8.dp))
                Text(value.format(ClockFormat), color = Ink, fontSize = timeSize.sp,
                    fontWeight = FontWeight.Bold, lineHeight = (timeSize * 1.08f).sp,
                    letterSpacing = (-.045).em, maxLines = 1)
            }
            ClockFace(value.toLocalTime(), Modifier.size(dial))
        }
    }
}

@Composable
private fun ClockFace(time: LocalTime, modifier: Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension / 2
        drawCircle(Color(0xFF265145))
        drawCircle(Sage, radius * .76f)
        drawArc(Color(0xFF86AA95), -90f, time.minute * 6f, false, style = Stroke(radius * .025f))
        fun hand(degrees: Float, color: Color, length: Float, width: Float, from: Float = 0f) {
            rotate(degrees) {
                drawLine(color, center - Offset(0f, radius * from), center - Offset(0f, radius * length),
                    radius * width, StrokeCap.Round)
            }
        }
        repeat(60) { index ->
            if (index % 5 == 0) hand(index * 6f, Paper, .88f, .035f, .76f)
            else hand(index * 6f, Color(0xFF9CC4AD), .88f, .016f, .84f)
        }
        hand(time.hour % 12 * 30f + time.minute * .5f, Color.White, .49f, .07f)
        hand(time.minute * 6f, Mist, .68f, .045f)
        drawCircle(Color.White, radius * .08f)
        drawCircle(Sage, radius * .038f)
    }
}

@Composable
private fun DateRow(value: LocalDateTime, onChange: (LocalDateTime) -> Unit) {
    val context = LocalContext.current
    val date = value.toLocalDate()
    val today = LocalDate.now()
    val label = when (date) {
        today, today.plusDays(1) -> "${date.relative(today)}, ${date.format(DateFormat)}"
        else -> date.relative(today)
    }
    OptionRow(Mark.CALENDAR, "Дата", label, Mark.NEXT) {
        DatePickerDialog(context, { _, year, month, day ->
            onChange(LocalDate.of(year, month + 1, day).atTime(value.toLocalTime()))
        }, value.year, value.monthValue - 1, value.dayOfMonth).apply {
            datePicker.minDate = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            show()
        }
    }
}

@Composable
private fun OptionRow(icon: Mark, label: String, value: String, arrow: Mark, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 76.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(icon, color = Sage)
        Text(label, Modifier.padding(horizontal = 10.dp), color = Muted)
        Text(value, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        Spacer(Modifier.width(6.dp))
        Symbol(arrow, color = Muted)
    }
}

@Composable
private fun RepeatPicker(selected: Repeat, onChange: (Repeat) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OptionRow(Mark.REPEAT, "Повтор", selected.label, Mark.DOWN) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Repeat.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    trailingIcon = { if (selected == option) Symbol(Mark.CHECK) },
                    onClick = { open = false; onChange(option) },
                )
            }
        }
    }
}
