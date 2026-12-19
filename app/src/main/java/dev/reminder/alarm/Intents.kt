package dev.reminder.alarm

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import dev.reminder.api.*
import dev.reminder.ports.AlertTarget
import dev.reminder.ports.ButtonKey
import dev.reminder.platform.signal.NotificationActions
import dev.reminder.ui.AlarmActivity
import dev.reminder.ui.MainActivity
import dev.reminder.widget.WidgetAction

internal class Intents(private val context: Context) : NotificationActions {
    private val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    override fun home(): PendingIntent = open(false)
    private fun open(add: Boolean): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(if (add) ADD else Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, flags)
    }

    override fun show(target: AlertTarget): PendingIntent {
        val intent = AlarmActivity.intent(context, target.button.slot.series.value)
        return PendingIntent.getActivity(context, 0, intent, flags)
    }

    fun wake(route: String): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(WAKE).setData(route.toUri())
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }

    fun legacyWake(): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, AlarmReceiver::class.java).setAction(WAKE), flags)

    override fun answer(target: ButtonKey, defer: Boolean): PendingIntent = action(
        ActionToken(OccurrenceId(ReminderId(target.slot.series.value), target.slot.ordinal), target.revision),
        if (defer) Answer.DEFER else Answer.COMPLETE,
    )

    private fun action(token: ActionToken, answer: Answer): PendingIntent {
        val route = Uri.Builder().scheme("reminder").authority("answer").appendPath("v2")
            .appendPath(token.occurrence.reminder.value).appendPath(token.occurrence.ordinal.toString())
            .appendPath(token.revision.toString()).appendPath(answer.name).build()
        return PendingIntent.getBroadcast(context, 0,
            Intent(context, ActionReceiver::class.java).setAction(RESPOND).setData(route), flags)
    }

    fun widget(action: WidgetAction): PendingIntent = when (action) {
        WidgetAction.Open -> home()
        WidgetAction.Create -> open(true)
        is WidgetAction.Complete -> action(action.token, Answer.COMPLETE)
        is WidgetAction.Defer -> action(action.token, Answer.DEFER)
    }

    companion object {
        const val ADD = "dev.reminder.ADD"
        const val WAKE = "dev.reminder.WAKE"
        const val RESPOND = "dev.reminder.RESPOND"

        fun parse(intent: Intent): Respond? {
            val route = intent.data ?: return null
            if (intent.action != RESPOND || route.scheme != "reminder" || route.host != "answer") return null
            val parts = route.pathSegments
            if (parts.size != 5 || parts.first() != "v2" || parts[1].isBlank()) return null
            val slot = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val revision = parts[3].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val answer = Answer.entries.find { it.name == parts[4] } ?: return null
            return Respond(CommandId(route.toString()),
                ActionToken(OccurrenceId(ReminderId(parts[1]), slot), revision), answer)
        }
    }
}
