package dev.reminder.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.reminder.api.AlarmItem
import java.time.ZoneId

@Composable
fun AlarmScreen(item: AlarmItem, onDone: () -> Unit, onSnooze: () -> Unit) {
    Page() {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val showScene = maxHeight >= 350.dp
            val sceneSize = minOf(maxHeight * .4f, maxWidth * .85f, 222.dp)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (showScene) {
                    Box(
                        Modifier.size(sceneSize, sceneSize * 1.11f).clip(CircleShape).background(Mist),
                    ) {
                        Sunrise(Modifier.align(Alignment.BottomCenter).requiredWidth(sceneSize * 1.3f))
                    }
                    Spacer(Modifier.height(44.dp))
                }
                Text("НАПОМИНАНИЕ", fontSize = 13.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.SemiBold, color = Sage)
                Text(
                    ClockFormat.format(item.intended.atZone(ZoneId.systemDefault())),
                    color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 80.sp,
                    lineHeight = 92.sp, letterSpacing = (-2).sp,
                )
                Text(
                    item.caption.display, Modifier.padding(top = 12.dp), color = Ink, fontWeight = FontWeight.SemiBold,
                    fontSize = 33.sp, lineHeight = 36.sp, letterSpacing = (-.5).sp, textAlign = TextAlign.Center,
                )
            }
        }
        Action("Готово", onDone, icon = Mark.CHECK)
        Action(
            "Отложить на 10 минут", onSnooze,
            Modifier.fillMaxWidth().padding(vertical = 12.dp), background = Mist, foreground = Ink, icon = Mark.CLOCK,
        )
    }
}
