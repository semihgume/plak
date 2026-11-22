package app.plak.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.plak.PlakApp

/**
 * Receives the widget's button presses (not exported: only the widget's own pending intents
 * reach it) and hands them to [WidgetUpdater.onButton], keeping the process alive until the
 * press has been handled.
 */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.removePrefix(ACTION_PREFIX)
            ?.let { name -> WidgetAction.entries.firstOrNull { it.name == name } }
            ?: return
        val widget = (context.applicationContext as PlakApp).container.widget
        val job = widget.onButton(
            action,
            shownVideoId = intent.getStringExtra(EXTRA_VIDEO_ID),
            shownPause = intent.getBooleanExtra(EXTRA_SHOWN_PAUSE, false),
        )
        if (!job.isCompleted) {
            val pending = goAsync()
            job.invokeOnCompletion { pending.finish() }
        }
    }

    companion object {
        private const val ACTION_PREFIX = "app.plak.widget."
        private const val EXTRA_VIDEO_ID = "app.plak.widget.videoId"
        private const val EXTRA_SHOWN_PAUSE = "app.plak.widget.shownPause"

        fun intent(context: Context, action: WidgetAction, videoId: String, shownPause: Boolean): Intent =
            Intent(context, WidgetActionReceiver::class.java)
                .setAction(ACTION_PREFIX + action.name)
                .putExtra(EXTRA_VIDEO_ID, videoId)
                .putExtra(EXTRA_SHOWN_PAUSE, shownPause)
    }
}
