package app.plak.widget

import app.plak.innertube.Song

/**
 * What the home-screen widget knows about playback at one moment, from one of two sources.
 * Pure data; [WidgetUpdater] fills it in.
 */
sealed interface PlaybackSnapshot {
    /**
     * The playback service is running: [current] is its player's current song (null with an
     * empty queue) and [showPause] whether the player would pause on a play/pause press (the
     * same test Media3's notification uses for its play/pause button).
     */
    data class Live(val current: Song?, val showPause: Boolean) : PlaybackSnapshot

    /**
     * No playback service: [current] is the current song of the saved queue, or null when there
     * is none (or it has not been read yet).
     */
    data class Saved(val current: Song?) : PlaybackSnapshot
}

/** What the widget shows. */
sealed interface WidgetContent {
    /** No queue at all: "Nothing playing", the app name and only the open-app action. */
    data object Empty : WidgetContent

    data class NowPlaying(
        val song: Song,
        /** Pause icon (true) or play icon (false). */
        val showPause: Boolean,
        /** Filled heart. Unknown likes (not loaded yet) show as not liked. */
        val liked: Boolean,
        /**
         * Whether next and previous can act: only while the playback service runs (see
         * [WidgetCommands]). They stay visible but are dimmed otherwise.
         */
        val canSkip: Boolean,
    ) : WidgetContent

    companion object {
        fun of(snapshot: PlaybackSnapshot, likedIds: Set<String>?): WidgetContent {
            val (song, live, showPause) = when (snapshot) {
                is PlaybackSnapshot.Live -> Triple(snapshot.current, true, snapshot.showPause)
                is PlaybackSnapshot.Saved -> Triple(snapshot.current, false, false)
            }
            if (song == null) return Empty
            return NowPlaying(
                song = song,
                showPause = showPause,
                liked = likedIds?.contains(song.videoId) == true,
                canSkip = live,
            )
        }
    }
}

/** A widget button. */
enum class WidgetAction { PLAY_PAUSE, NEXT, PREVIOUS, LIKE }

/**
 * How a widget button press travels. The widget never starts the playback service in a way of
 * its own: with the service running it acts through the media session, like the system's media
 * controls; without it only "play" goes on, through Media3's media button receiver, exactly like
 * a headset play key after the process died. Media3's receiver drops every other key on
 * Android 8+ (it may only start the service for playback), so next and previous do nothing
 * without a running service, as they do for a headset.
 */
object WidgetCommands {
    enum class Route {
        /** Send to the running media session (platform transport controls). */
        SESSION,

        /** Hand a "play" media key to Media3's `MediaButtonReceiver`, which starts the service. */
        START_WITH_PLAY_KEY,

        /** Toggle the like in the library; works with or without the service. */
        LIBRARY,

        /** The widget was out of date; only redraw it. */
        REFRESH,

        /** Nothing to do. */
        IGNORE,
    }

    /**
     * [shownPause] is what the pressed widget showed. A pause icon with no service running means
     * the process was killed without the widget hearing of it: the press is taken as "stop", so
     * the widget is redrawn with a play icon instead of starting playback the user wanted to end.
     */
    fun route(action: WidgetAction, serviceRunning: Boolean, shownPause: Boolean): Route = when (action) {
        WidgetAction.LIKE -> Route.LIBRARY
        WidgetAction.PLAY_PAUSE -> when {
            serviceRunning -> Route.SESSION
            shownPause -> Route.REFRESH
            else -> Route.START_WITH_PLAY_KEY
        }
        WidgetAction.NEXT, WidgetAction.PREVIOUS -> if (serviceRunning) Route.SESSION else Route.IGNORE
    }
}

/**
 * Which arrangement the widget uses at a size: a single row (artwork, texts, buttons on the
 * right) or, from [TALL_MIN_HEIGHT_DP] up, the artwork and texts above a row of buttons. Like
 * and previous are left out when the width cannot hold all four buttons beside the texts.
 */
data class WidgetLayout(val tall: Boolean, val allButtons: Boolean) {
    /** The size a widget must have for this layout; the keys of the size-mapped RemoteViews. */
    val minSizeDp: SizeDp
        get() = SizeDp(
            width = when {
                !allButtons -> MIN_WIDTH_DP
                tall -> TALL_ALL_BUTTONS_MIN_WIDTH_DP
                else -> ROW_ALL_BUTTONS_MIN_WIDTH_DP
            },
            height = if (tall) TALL_MIN_HEIGHT_DP else MIN_HEIGHT_DP,
        )

    data class SizeDp(val width: Int, val height: Int)

    companion object {
        /** The smallest size the widget can be resized to (one cell high, two wide). */
        const val MIN_WIDTH_DP = 110
        const val MIN_HEIGHT_DP = 40

        /**
         * From this height the buttons move below the artwork. A 4x1 widget is about 102 dp
         * high on a phone in portrait, a 4x2 one about 116 dp in landscape and 220 dp in portrait.
         */
        const val TALL_MIN_HEIGHT_DP = 110

        /**
         * In the single row, four 40 dp buttons, a 48 dp artwork and padding leave a little over
         * 60 dp for the texts at this width (a 4x1 widget is about 276 dp wide in portrait).
         */
        const val ROW_ALL_BUTTONS_MIN_WIDTH_DP = 270

        /** Below the artwork the buttons only need their own width. */
        const val TALL_ALL_BUTTONS_MIN_WIDTH_DP = 200

        /** Every layout, for the size-mapped RemoteViews of Android 12+. */
        val ALL: List<WidgetLayout> = listOf(
            WidgetLayout(tall = false, allButtons = false),
            WidgetLayout(tall = false, allButtons = true),
            WidgetLayout(tall = true, allButtons = false),
            WidgetLayout(tall = true, allButtons = true),
        )

        fun forSize(widthDp: Int, heightDp: Int): WidgetLayout {
            val tall = heightDp >= TALL_MIN_HEIGHT_DP
            val allButtons = widthDp >= if (tall) TALL_ALL_BUTTONS_MIN_WIDTH_DP else ROW_ALL_BUTTONS_MIN_WIDTH_DP
            return WidgetLayout(tall, allButtons)
        }

        /**
         * The size to use below Android 12, from the widget options: in portrait the launcher's
         * minimum width and maximum height, in landscape the reverse. Zero (a launcher that
         * reports nothing) means the default 4x1 size.
         */
        fun legacySize(portrait: Boolean, minWidth: Int, maxWidth: Int, minHeight: Int, maxHeight: Int): SizeDp {
            val width = if (portrait) minWidth else maxWidth
            val height = if (portrait) maxHeight else minHeight
            return SizeDp(
                width = width.takeIf { it > 0 } ?: ROW_ALL_BUTTONS_MIN_WIDTH_DP,
                height = height.takeIf { it > 0 } ?: MIN_HEIGHT_DP,
            )
        }
    }
}

/** The artwork bitmap handed to the widget. */
object WidgetArtwork {
    /** The largest the artwork is drawn, in the tall layout (see `widget_tall.xml`). */
    const val MAX_DISPLAY_DP = 120

    /**
     * Bitmaps travel inside the widget update; this keeps one at most 320x320 (400 KB), far
     * below the limit, whatever the screen density.
     */
    const val MAX_PX = 320

    fun sizePx(density: Float): Int = (MAX_DISPLAY_DP * density).toInt().coerceIn(1, MAX_PX)
}
