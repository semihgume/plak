package app.plak.widget

import app.plak.widget.WidgetLayout.Shape
import app.plak.innertube.Song
import app.plak.widget.WidgetCommands.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetModelTest {
    private val song = Song("abcdefghijk", "Title", "Artist", null, "3:20", "https://img/1")

    // --- content ---

    @Test
    fun `no song is the empty state, whatever the source`() {
        assertEquals(WidgetContent.Empty, WidgetContent.of(PlaybackSnapshot.Live(null, showPause = true), setOf("x")))
        assertEquals(WidgetContent.Empty, WidgetContent.of(PlaybackSnapshot.Saved(null), null))
    }

    @Test
    fun `live player shows its icon and allows skipping`() {
        val playing = WidgetContent.of(PlaybackSnapshot.Live(song, showPause = true), emptySet()) as WidgetContent.NowPlaying
        assertEquals(song, playing.song)
        assertTrue(playing.showPause)
        assertTrue(playing.canSkip)
        val paused = WidgetContent.of(PlaybackSnapshot.Live(song, showPause = false), emptySet()) as WidgetContent.NowPlaying
        assertFalse(paused.showPause)
    }

    @Test
    fun `saved queue shows play and dims skipping`() {
        val c = WidgetContent.of(PlaybackSnapshot.Saved(song), emptySet()) as WidgetContent.NowPlaying
        assertFalse(c.showPause)
        assertFalse(c.canSkip)
    }

    @Test
    fun `liked follows the library and unknown likes show as not liked`() {
        fun liked(ids: Set<String>?) = (WidgetContent.of(PlaybackSnapshot.Saved(song), ids) as WidgetContent.NowPlaying).liked
        assertTrue(liked(setOf(song.videoId)))
        assertFalse(liked(setOf("other")))
        assertFalse(liked(null))
    }

    // --- commands ---

    @Test
    fun `with the service every playback button goes to the session`() {
        for (action in listOf(WidgetAction.PLAY_PAUSE, WidgetAction.NEXT, WidgetAction.PREVIOUS)) {
            assertEquals(Route.SESSION, WidgetCommands.route(action, serviceRunning = true, shownPause = false))
            assertEquals(Route.SESSION, WidgetCommands.route(action, serviceRunning = true, shownPause = true))
        }
    }

    @Test
    fun `without the service only play starts playback, through the media button receiver`() {
        assertEquals(Route.START_WITH_PLAY_KEY, WidgetCommands.route(WidgetAction.PLAY_PAUSE, serviceRunning = false, shownPause = false))
        assertEquals(Route.IGNORE, WidgetCommands.route(WidgetAction.NEXT, serviceRunning = false, shownPause = false))
        assertEquals(Route.IGNORE, WidgetCommands.route(WidgetAction.PREVIOUS, serviceRunning = false, shownPause = false))
    }

    @Test
    fun `a stale pause icon without the service only redraws`() {
        assertEquals(Route.REFRESH, WidgetCommands.route(WidgetAction.PLAY_PAUSE, serviceRunning = false, shownPause = true))
    }

    @Test
    fun `like always goes to the library`() {
        for (running in listOf(true, false)) {
            assertEquals(Route.LIBRARY, WidgetCommands.route(WidgetAction.LIKE, serviceRunning = running, shownPause = false))
        }
    }

    // --- layout ---

    @Test
    fun `typical phone sizes`() {
        // 4x1 in portrait: the artwork fills the row, all four buttons under the texts.
        assertEquals(WidgetLayout(Shape.SIDE, allButtons = true), WidgetLayout.forSize(276, 102))
        // 3x1: the same with play and next only.
        assertEquals(WidgetLayout(Shape.SIDE, allButtons = false), WidgetLayout.forSize(203, 102))
        // 2x1: too narrow for the big artwork; small artwork and texts above play and next.
        assertEquals(WidgetLayout(Shape.COMPACT, allButtons = false), WidgetLayout.forSize(130, 102))
        // 4x2 in portrait: buttons below; in landscape it is one tall row.
        assertEquals(WidgetLayout(Shape.TALL, allButtons = true), WidgetLayout.forSize(276, 220))
        assertEquals(WidgetLayout(Shape.SIDE, allButtons = true), WidgetLayout.forSize(554, 116))
        // 4x3 in portrait: the artwork on top.
        assertEquals(WidgetLayout(Shape.BIG, allButtons = true), WidgetLayout.forSize(276, 340))
        // 2x2: the artwork on top, play and next only.
        assertEquals(WidgetLayout(Shape.BIG, allButtons = false), WidgetLayout.forSize(130, 220))
        // Every layout forSize can return is one of the variants.
        for (w in 110..600 step 7) for (h in 40..400 step 7) assertTrue(WidgetLayout.forSize(w, h) in WidgetLayout.ALL)
        // 4x1 in landscape: one slim wide row.
        assertEquals(WidgetLayout(Shape.ROW, allButtons = true), WidgetLayout.forSize(554, 51))
    }

    @Test
    fun `each layout applies from its own minimum size`() {
        for (layout in WidgetLayout.ALL) {
            val min = layout.minSizeDp
            assertEquals(layout, WidgetLayout.forSize(min.width, min.height))
        }
    }

    @Test
    fun `the size-mapped variants pick the same layout as forSize`() {
        // Android 12+ chooses, among the variants whose size fits, the largest by area; it must
        // agree with forSize for every size the widget can take.
        for (w in WidgetLayout.MIN_WIDTH_DP..600 step 3) {
            for (h in WidgetLayout.MIN_HEIGHT_DP..400 step 3) {
                val fitting = WidgetLayout.ALL.filter { it.minSizeDp.width <= w && it.minSizeDp.height <= h }
                val chosen = fitting.maxBy { it.minSizeDp.width * it.minSizeDp.height }
                assertEquals("at ${w}x$h", WidgetLayout.forSize(w, h), chosen)
            }
        }
    }

    @Test
    fun `legacy size uses portrait min width and max height, landscape the reverse`() {
        assertEquals(WidgetLayout.SizeDp(276, 102), WidgetLayout.legacySize(true, 276, 554, 51, 102))
        assertEquals(WidgetLayout.SizeDp(554, 51), WidgetLayout.legacySize(false, 276, 554, 51, 102))
    }

    @Test
    fun `legacy size without options is the default one-row widget`() {
        val size = WidgetLayout.legacySize(true, 0, 0, 0, 0)
        assertEquals(WidgetLayout(Shape.ROW, allButtons = true), WidgetLayout.forSize(size.width, size.height))
    }

    // --- artwork ---

    @Test
    fun `artwork size follows density and is capped`() {
        assertEquals(240, WidgetArtwork.sizePx(1f))
        assertEquals(480, WidgetArtwork.sizePx(2f))
        assertEquals(WidgetArtwork.MAX_PX, WidgetArtwork.sizePx(3.5f))
    }
}
