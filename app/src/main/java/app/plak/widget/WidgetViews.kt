package app.plak.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import app.plak.R
import app.plak.ui.MainActivity

/**
 * Builds the widget's [RemoteViews] for a [WidgetContent]: `widget_row.xml`, `widget_compact.xml`, `widget_side.xml`,
 * `widget_tall.xml` or `widget_big.xml`
 * per [WidgetLayout], the texts, icons and button actions. Every button sends a broadcast to
 * [WidgetActionReceiver] (not exported), each with its own request code so the four do not
 * collapse into one pending intent; a tap anywhere else opens the app.
 */
internal class WidgetViews(private val context: Context) {

    /** Android 12+: one variant per layout; the launcher picks the one that fits the widget's size. */
    @RequiresApi(Build.VERSION_CODES.S)
    fun sized(content: WidgetContent, artwork: Bitmap?): RemoteViews = RemoteViews(
        WidgetLayout.ALL.associate { layout ->
            SizeF(layout.minSizeDp.width.toFloat(), layout.minSizeDp.height.toFloat()) to single(content, artwork, layout)
        },
    )

    fun single(content: WidgetContent, artwork: Bitmap?, layout: WidgetLayout): RemoteViews {
        val views = RemoteViews(
            context.packageName,
            when (layout.shape) {
                WidgetLayout.Shape.ROW -> R.layout.widget_row
                WidgetLayout.Shape.COMPACT -> R.layout.widget_compact
                WidgetLayout.Shape.SIDE -> R.layout.widget_side
                WidgetLayout.Shape.TALL -> R.layout.widget_tall
                WidgetLayout.Shape.BIG -> R.layout.widget_big
            },
        )
        views.setOnClickPendingIntent(android.R.id.background, openApp())
        if (artwork != null) {
            views.setImageViewBitmap(R.id.widget_art, artwork)
        } else {
            views.setImageViewResource(R.id.widget_art, R.drawable.widget_art_placeholder)
        }
        when (content) {
            WidgetContent.Empty -> {
                views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_nothing_playing))
                views.setTextViewText(R.id.widget_artist, context.getString(R.string.app_name))
                for (id in BUTTONS) views.setViewVisibility(id, View.GONE)
                if (layout.shape != WidgetLayout.Shape.ROW) views.setViewVisibility(R.id.widget_buttons, View.GONE)
            }
            is WidgetContent.NowPlaying -> fill(views, content, layout)
        }
        return views
    }

    private fun fill(views: RemoteViews, content: WidgetContent.NowPlaying, layout: WidgetLayout) {
        val song = content.song
        views.setTextViewText(R.id.widget_title, song.title)
        views.setTextViewText(R.id.widget_artist, song.artists)

        val extraVisibility = if (layout.allButtons) View.VISIBLE else View.GONE
        views.setViewVisibility(R.id.widget_like, extraVisibility)
        views.setViewVisibility(R.id.widget_previous, extraVisibility)
        views.setViewVisibility(R.id.widget_play, View.VISIBLE)
        views.setViewVisibility(R.id.widget_next, View.VISIBLE)

        views.setImageViewResource(R.id.widget_like, if (content.liked) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        views.setContentDescription(R.id.widget_like, context.getString(if (content.liked) R.string.unlike else R.string.like))
        views.setImageViewResource(R.id.widget_play, if (content.showPause) R.drawable.ic_pause else R.drawable.ic_play)
        views.setContentDescription(R.id.widget_play, context.getString(if (content.showPause) R.string.pause else R.string.play))

        // Without the service next and previous cannot act (see WidgetCommands): dimmed.
        val skipAlpha = if (content.canSkip) 255 else DIMMED_ALPHA
        views.setInt(R.id.widget_previous, "setImageAlpha", skipAlpha)
        views.setInt(R.id.widget_next, "setImageAlpha", skipAlpha)

        views.setOnClickPendingIntent(R.id.widget_like, button(WidgetAction.LIKE, content))
        views.setOnClickPendingIntent(R.id.widget_previous, button(WidgetAction.PREVIOUS, content))
        views.setOnClickPendingIntent(R.id.widget_play, button(WidgetAction.PLAY_PAUSE, content))
        views.setOnClickPendingIntent(R.id.widget_next, button(WidgetAction.NEXT, content))
    }

    /** Brings Plak to the front as its launcher icon does. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_APP,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun button(action: WidgetAction, content: WidgetContent.NowPlaying): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_BUTTON_BASE + action.ordinal,
            WidgetActionReceiver.intent(context, action, content.song.videoId, content.showPause),
            // UPDATE_CURRENT: the extras (shown song, shown icon) change with every update.
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private companion object {
        val BUTTONS = intArrayOf(R.id.widget_like, R.id.widget_previous, R.id.widget_play, R.id.widget_next)
        const val DIMMED_ALPHA = 97
        const val REQUEST_OPEN_APP = 0x504C_0000
        const val REQUEST_BUTTON_BASE = REQUEST_OPEN_APP + 1
    }
}
