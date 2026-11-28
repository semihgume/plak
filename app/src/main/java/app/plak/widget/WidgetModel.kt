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
 * Which arrangement the widget uses at a size, and whether like and previous are shown (they
 * are left out when the width cannot hold all four buttons). Only the combinations in [ALL] exist.
 */
data class WidgetLayout(val shape: Shape, val allButtons: Boolean) {

    enum class Shape {
        /** A slim single row: small artwork, texts, buttons on the right. */
        ROW,

        /** One tall but narrow row (2x1): a small artwork and the texts, play and next below. */
        COMPACT,

        /** One tall row (most launchers' 4x1): the artwork fills the height, texts above the buttons beside it. */
        SIDE,

        /** Two wide rows: a big artwork with the texts beside it, the buttons in a row below. */
        TALL,

        /** Three rows or more, or two narrow ones: the artwork on top, the texts centred under it, the buttons at the bottom. */
        BIG,
    }

    /** The size a widget must have for this layout; the keys of the size-mapped RemoteViews. */
    val minSizeDp: SizeDp
        get() = when (shape) {
            Shape.ROW -> SizeDp(if (allButtons) ROW_ALL_BUTTONS_MIN_WIDTH_DP else MIN_WIDTH_DP, MIN_HEIGHT_DP)
            Shape.COMPACT -> SizeDp(MIN_WIDTH_DP, SIDE_MIN_HEIGHT_DP)
            Shape.SIDE -> SizeDp(if (allButtons) SIDE_ALL_BUTTONS_MIN_WIDTH_DP else SIDE_MIN_WIDTH_DP, SIDE_MIN_HEIGHT_DP)
            Shape.TALL -> SizeDp(WIDE_MIN_WIDTH_DP, TALL_MIN_HEIGHT_DP)
            Shape.BIG -> if (allButtons) SizeDp(WIDE_MIN_WIDTH_DP, BIG_MIN_HEIGHT_DP) else SizeDp(MIN_WIDTH_DP, TALL_MIN_HEIGHT_DP)
        }

    data class SizeDp(val width: Int, val height: Int)

    companion object {
        /** The smallest size the widget can be resized to (one cell high, two wide). */
        const val MIN_WIDTH_DP = 110
        const val MIN_HEIGHT_DP = 40

        /**
         * From this height the artwork fills the row and the buttons sit under the texts: two
         * text lines, a 40 dp button row and the padding need about 94 dp. Measured on a phone with
         * a 1080 px wide screen (2026-11-22): a 4x1 widget is about 102 dp high and 276 dp wide in
         * portrait, a 2x1 one about 130 dp wide.
         */
        const val SIDE_MIN_HEIGHT_DP = 90

        /** Beside an artwork of up to about 90 dp, play and next still need their own width. */
        const val SIDE_MIN_WIDTH_DP = 190

        /** Four buttons beside the artwork (they share what the artwork leaves). */
        const val SIDE_ALL_BUTTONS_MIN_WIDTH_DP = 250

        /** From this height the buttons get their own row at the bottom (a 4x2 widget is about 220 dp high in portrait). */
        const val TALL_MIN_HEIGHT_DP = 160

        /** From this height the artwork goes on top at any width (a 4x3 widget is about 340 dp high in portrait). */
        const val BIG_MIN_HEIGHT_DP = 280

        /**
         * In the slim row, four 40 dp buttons, a 48 dp artwork and padding leave a little over
         * 60 dp for the texts at this width.
         */
        const val ROW_ALL_BUTTONS_MIN_WIDTH_DP = 270

        /** From this width a row of buttons holds all four, and texts fit beside a big artwork. */
        const val WIDE_MIN_WIDTH_DP = 200

        /** Every layout, for the size-mapped RemoteViews of Android 12+. */
        val ALL: List<WidgetLayout> = listOf(
            WidgetLayout(Shape.ROW, allButtons = false),
            WidgetLayout(Shape.ROW, allButtons = true),
            WidgetLayout(Shape.COMPACT, allButtons = false),
            WidgetLayout(Shape.SIDE, allButtons = false),
            WidgetLayout(Shape.SIDE, allButtons = true),
            WidgetLayout(Shape.TALL, allButtons = true),
            WidgetLayout(Shape.BIG, allButtons = false),
            WidgetLayout(Shape.BIG, allButtons = true),
        )

        fun forSize(widthDp: Int, heightDp: Int): WidgetLayout {
            val wide = widthDp >= WIDE_MIN_WIDTH_DP
            return when {
                heightDp >= BIG_MIN_HEIGHT_DP -> WidgetLayout(Shape.BIG, wide)
                heightDp >= TALL_MIN_HEIGHT_DP -> if (wide) WidgetLayout(Shape.TALL, true) else WidgetLayout(Shape.BIG, false)
                heightDp >= SIDE_MIN_HEIGHT_DP ->
                    if (widthDp >= SIDE_MIN_WIDTH_DP) {
                        WidgetLayout(Shape.SIDE, widthDp >= SIDE_ALL_BUTTONS_MIN_WIDTH_DP)
                    } else {
                        WidgetLayout(Shape.COMPACT, false)
                    }
                else -> WidgetLayout(Shape.ROW, widthDp >= ROW_ALL_BUTTONS_MIN_WIDTH_DP)
            }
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
    /** The largest the artwork is drawn (see `widget_big.xml`). */
    const val MAX_DISPLAY_DP = 240

    /**
     * Bitmaps travel inside the widget update; this keeps one at most 560x560 (1.3 MB), far
     * below the limit, whatever the screen density.
     */
    const val MAX_PX = 560

    fun sizePx(density: Float): Int = (MAX_DISPLAY_DP * density).toInt().coerceIn(1, MAX_PX)
}
