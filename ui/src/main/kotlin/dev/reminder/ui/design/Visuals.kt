package dev.reminder.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.reminder.api.Frequency as Repeat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import dev.reminder.ui.R

internal val Paper = Color(0xFFF6F8F3)
internal val Ink = Color(0xFF1B372E)
internal val Muted = Color(0xFF556F65)
internal val Mist = Color(0xFFD2E5D9)
internal val Sage = Color(0xFF396A59)
internal val CardShape = RoundedCornerShape(22.dp)
internal val ClockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal val DateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))

internal fun LocalDate.relative(today: LocalDate): String = when (this) {
    today -> "Сегодня"
    today.plusDays(1) -> "Завтра"
    today.minusDays(1) -> "Вчера"
    else -> format(DateFormat) + if (today.year != year) " $year" else ""
}

internal val Repeat.label get() = when (this) {
    Repeat.ONCE -> "Один раз"
    Repeat.DAILY -> "Каждый день"
    Repeat.WEEKDAYS -> "По будням"
    Repeat.WEEKLY -> "Каждую неделю"
}

private val palette = lightColorScheme(
    primary = Sage, onPrimary = Color.White, secondary = Muted, primaryContainer = Mist,
    onPrimaryContainer = Ink, background = Paper, onBackground = Ink, surface = Paper,
    onSurface = Ink, onSurfaceVariant = Muted, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
)

@Composable
fun ReminderTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = palette, content = content)
}

@Composable
internal fun Page(color: Color = Paper, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(color).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 20.dp),
            content = content,
        )
    }
}

@Composable
internal fun Action(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = Sage,
    foreground: Color = Color.White,
    icon: Mark? = null,
    shape: RoundedCornerShape = CircleShape,
) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 60.dp),
        shape = shape,
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = foreground),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    ) {
        if (icon != null) {
            Symbol(icon, color = foreground)
            Spacer(Modifier.width(10.dp))
        }
        Text(label, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    }
}

internal enum class Mark { BELL, CHECK, MORE, PLUS, BACK, CLOCK, CALENDAR, REPEAT, NEXT, DOWN, EMPTY, DONE }

@Composable
internal fun Symbol(mark: Mark, description: String? = null, color: Color = Ink) {
    Canvas(Modifier.size(24.dp).semantics { if (description != null) contentDescription = description }) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            fun line(x: Float, y: Float, endX: Float, endY: Float) =
                drawLine(color, Offset(x, y), Offset(endX, endY), 2f, StrokeCap.Round)
            fun tick() {
                line(6f, 12f, 10f, 16f)
                line(10f, 16f, 18f, 8f)
            }
            when (mark) {
                Mark.EMPTY -> drawCircle(color, 10.5f, Offset(12f, 12f), style = Stroke(1.7f))
                Mark.DONE -> {
                    drawCircle(Mist, 12f, Offset(12f, 12f))
                    tick()
                }
                Mark.CHECK -> tick()
                Mark.MORE -> listOf(5f, 12f, 19f).forEach { drawCircle(color, 2f, Offset(it, 12f)) }
                Mark.DOWN -> {
                    line(6f, 9f, 12f, 15f)
                    line(12f, 15f, 18f, 9f)
                }
                Mark.PLUS -> {
                    line(3f, 12f, 21f, 12f)
                    line(12f, 3f, 12f, 21f)
                }
                Mark.BACK -> {
                    line(3f, 12f, 21f, 12f)
                    line(3f, 12f, 10f, 5f)
                    line(3f, 12f, 10f, 19f)
                }
                Mark.CLOCK -> {
                    drawCircle(color, 9f, Offset(12f, 12f), style = Stroke(1.8f))
                    line(12f, 7f, 12f, 12f)
                    line(12f, 12f, 16f, 14f)
                }
                Mark.CALENDAR -> {
                    drawRoundRect(color, Offset(3f, 5f), Size(18f, 16f),
                        CornerRadius(3f), style = Stroke(1.8f))
                    line(8f, 3f, 8f, 7f)
                    line(16f, 3f, 16f, 7f)
                    line(3f, 10f, 21f, 10f)
                    line(8f, 15f, 10f, 15f)
                }
                Mark.REPEAT -> {
                    drawPath(Path().apply {
                        moveTo(4f, 11f)
                        cubicTo(4f, 6f, 6f, 6f, 9f, 6f)
                        lineTo(19f, 6f)
                        moveTo(20f, 13f)
                        cubicTo(20f, 18f, 18f, 18f, 15f, 18f)
                        lineTo(5f, 18f)
                    }, color, style = Stroke(1.8f))
                    line(16f, 3f, 19f, 6f)
                    line(16f, 9f, 19f, 6f)
                    line(8f, 15f, 5f, 18f)
                    line(8f, 21f, 5f, 18f)
                }
                Mark.NEXT -> {
                    line(10f, 7f, 15f, 12f)
                    line(10f, 17f, 15f, 12f)
                }
                Mark.BELL -> {
                    drawPath(Path().apply {
                        moveTo(4f, 17f)
                        lineTo(6f, 12f)
                        lineTo(6f, 9f)
                        cubicTo(6f, 1f, 18f, 1f, 18f, 9f)
                        lineTo(18f, 12f)
                        lineTo(20f, 17f)
                        close()
                    }, color, style = Stroke(1.9f))
                    line(10.5f, 20.5f, 13.5f, 20.5f)
                }
            }
        }
    }
}

@Composable
internal fun Brand() {
    Image(painterResource(R.drawable.brand), null, Modifier.size(32.dp))
    Spacer(Modifier.width(9.dp))
    Text("reminder", color = Ink, fontSize = 29.sp, lineHeight = 34.sp,
        letterSpacing = (-1).sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun Sunrise(modifier: Modifier) {
    Image(painterResource(R.drawable.sunrise), null, modifier.aspectRatio(236f / 185f))
}
