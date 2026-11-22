package app.plak.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import app.plak.PlakApp

/**
 * The home-screen widget (`res/xml/widget_info.xml`). The system calls it when a widget is
 * placed or resized, after the phone starts and after an app update; each time it redraws
 * through [WidgetUpdater], keeping the process alive until the widget is drawn. Updates are
 * otherwise event-driven (`updatePeriodMillis` is 0).
 */
class PlakWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        refresh(context)

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) =
        refresh(context)

    override fun onDisabled(context: Context) {
        widget(context).stop()
    }

    private fun refresh(context: Context) {
        val job = widget(context).refresh()
        if (!job.isCompleted) {
            val pending = goAsync()
            job.invokeOnCompletion { pending.finish() }
        }
    }

    private fun widget(context: Context) = (context.applicationContext as PlakApp).container.widget
}
