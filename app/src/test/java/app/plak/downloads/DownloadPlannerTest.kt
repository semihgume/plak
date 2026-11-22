package app.plak.downloads

import app.plak.downloads.DownloadPlanner.Entry
import app.plak.library.DownloadSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPlannerTest {
    private val sources = DownloadSources(
        pinnedSongIds = setOf("pinned", "both"),
        pinnedPlaylistSongIds = setOf("listed", "both"),
        likedSongIds = setOf("liked", "listed"),
    )

    @Test
    fun wantedIsPinsAndPinnedPlaylistsPlusLikesWhenOn() {
        assertEquals(setOf("pinned", "both", "listed"), DownloadPlanner.wanted(sources, downloadLiked = false))
        assertEquals(setOf("pinned", "both", "listed", "liked"), DownloadPlanner.wanted(sources, downloadLiked = true))
        assertEquals(emptySet<String>(), DownloadPlanner.wanted(DownloadSources(emptySet(), emptySet(), setOf("x")), false))
    }

    @Test
    fun songsOfPinnedAlbumsAreWantedWhateverElseKeepsThem() {
        val withAlbums = sources.copy(pinnedAlbumSongIds = setOf("album", "both", "liked"))
        assertEquals(setOf("pinned", "both", "listed", "album", "liked"), DownloadPlanner.wanted(withAlbums, downloadLiked = false))
        assertEquals(setOf("pinned", "both", "listed", "liked", "album"), DownloadPlanner.wanted(withAlbums, downloadLiked = true))
        assertEquals(
            setOf("only"),
            DownloadPlanner.wanted(DownloadSources(emptySet(), emptySet(), emptySet(), setOf("only")), downloadLiked = false),
        )
    }

    @Test
    fun unpinningAnAlbumDeletesOnlyWhatNothingElseWants() {
        val withAlbum = sources.copy(pinnedAlbumSongIds = setOf("album", "both"))
        val kept = DownloadPlanner.wanted(withAlbum, downloadLiked = false).associateWith { Entry.COMPLETED }
        // The album's pin is gone (unpinned, or the album removed from the library).
        val after = plan(DownloadPlanner.wanted(sources, downloadLiked = false), kept, cached = kept.keys)
        assertEquals(listOf("album"), after.remove)
        assertEquals(emptyList<String>(), after.add)
        assertEquals(emptyList<String>(), after.deleteOrphans)
    }

    private fun plan(
        wanted: Set<String>,
        entries: Map<String, Entry>,
        missing: Set<String> = emptySet(),
        cached: Set<String> = emptySet(),
        readable: Boolean = true,
    ) = DownloadPlanner.plan(wanted, entries, missing, cached, readable)

    @Test
    fun missingSongsAreAddedAndUnwantedOnesRemoved() {
        val p = plan(
            wanted = setOf("new", "kept", "failed"),
            entries = mapOf("kept" to Entry.COMPLETED, "failed" to Entry.FAILED, "old" to Entry.COMPLETED, "running" to Entry.ACTIVE),
        )
        assertEquals(listOf("new"), p.add)
        assertEquals(listOf("old", "running"), p.remove)
        assertEquals(emptyList<String>(), p.redownload)
        assertEquals(emptyList<String>(), p.deleteOrphans)
    }

    @Test
    fun aFailedWantedDownloadIsLeftForItsRetryNotAddedAgain() {
        assertTrue(plan(setOf("f"), mapOf("f" to Entry.FAILED)).isEmpty)
    }

    @Test
    fun songsBeingRemovedAreNotRemovedTwiceButComeBackWhenWantedAgain() {
        assertTrue(plan(emptySet(), mapOf("r" to Entry.REMOVING)).isEmpty)
        assertEquals(listOf("r"), plan(setOf("r"), mapOf("r" to Entry.REMOVING)).add)
    }

    @Test
    fun finishedDownloadsWhoseBytesAreGoneAreDownloadedAgain() {
        val p = plan(setOf("a", "b"), mapOf("a" to Entry.COMPLETED, "b" to Entry.COMPLETED), missing = setOf("b"))
        assertEquals(listOf("b"), p.redownload)
        // Missing bytes of a song nobody wants: it is removed, not downloaded again.
        assertEquals(listOf("c"), plan(emptySet(), mapOf("c" to Entry.COMPLETED), missing = setOf("c")).remove)
        assertEquals(emptyList<String>(), plan(emptySet(), mapOf("c" to Entry.COMPLETED), missing = setOf("c")).redownload)
    }

    @Test
    fun bytesNoDownloadOwnsAreDeletedUnlessWanted() {
        val p = plan(setOf("wanted"), mapOf("owned" to Entry.ACTIVE), cached = setOf("orphan", "owned", "wanted"))
        assertEquals(listOf("orphan"), p.deleteOrphans)
        // The wanted one is added and its partial bytes are reused by the download.
        assertEquals(listOf("wanted"), p.add)
    }

    @Test
    fun anUnreadableCacheProvesNothing() {
        val p = plan(setOf("a"), mapOf("a" to Entry.COMPLETED), missing = setOf("a"), cached = setOf("x"), readable = false)
        assertTrue(p.isEmpty)
    }

    @Test
    fun planningIsIdempotent() {
        val wanted = setOf("a", "b", "c")
        val entries = mutableMapOf("b" to Entry.COMPLETED, "c" to Entry.COMPLETED, "d" to Entry.ACTIVE, "e" to Entry.FAILED)
        val missing = mutableSetOf("c")
        val cached = mutableSetOf("b", "c", "d", "z")
        val first = plan(wanted, entries, missing, cached)
        assertEquals(listOf("a"), first.add)
        assertEquals(listOf("d", "e"), first.remove)
        assertEquals(listOf("c"), first.redownload)
        assertEquals(listOf("z"), first.deleteOrphans)
        // Carry it out the way the engine does.
        first.add.forEach { entries[it] = Entry.ACTIVE }
        first.remove.forEach { entries[it] = Entry.REMOVING }
        first.redownload.forEach { entries[it] = Entry.ACTIVE; missing -= it }
        cached -= first.deleteOrphans.toSet()
        assertTrue(plan(wanted, entries, missing, cached).isEmpty)
        // After the removals finish.
        entries.keys.removeAll(first.remove.toSet())
        cached -= first.remove.toSet()
        assertTrue(plan(wanted, entries, missing, cached).isEmpty)
    }

    @Test
    fun removingEverythingEmptiesThePhone() {
        val p = plan(emptySet(), mapOf("a" to Entry.COMPLETED, "b" to Entry.ACTIVE, "c" to Entry.FAILED), cached = setOf("a", "b", "q"))
        assertEquals(listOf("a", "b", "c"), p.remove)
        assertEquals(listOf("q"), p.deleteOrphans)
        assertEquals(emptyList<String>(), p.add)
    }
}
