package dev.reminder.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import dev.reminder.alarm.dispatch
import dev.reminder.app

class ReminderWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        dispatch(context) { context.app.widget.updateAll(it.boot.widget.read()) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle,
    ) = onUpdate(context, manager, intArrayOf(appWidgetId))
}
