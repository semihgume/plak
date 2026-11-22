package app.plak.downloads

import app.plak.library.DownloadSources

/**
 * The rules that keep the phone equal to what is wanted, as pure functions so they can be tested
 * on the JVM. [DownloadEngine] gathers the facts and carries the plan out.
 */
object DownloadPlanner {

    /** Where the bookkeeping (Media3's download index) says a song is. */
    enum class Entry {
        /** Queued, downloading, or waiting to be retried. */
        ACTIVE,

        /** Finished; whether its bytes are still there is checked separately. */
        COMPLETED,

        /** Gave up; stays until retried or no longer wanted. */
        FAILED,

        /** Being deleted. */
        REMOVING,
    }

    /**
     * Songs wanted on the phone: pinned on their own, in a pinned playlist, in a pinned saved
     * album, or liked while [downloadLiked] is on.
     */
    fun wanted(sources: DownloadSources, downloadLiked: Boolean): Set<String> {
        val wanted = LinkedHashSet<String>(
            sources.pinnedSongIds.size + sources.pinnedPlaylistSongIds.size + sources.pinnedAlbumSongIds.size,
        )
        wanted += sources.pinnedSongIds
        wanted += sources.pinnedPlaylistSongIds
        wanted += sources.pinnedAlbumSongIds
        if (downloadLiked) wanted += sources.likedSongIds
        return wanted
    }

    data class Plan(
        /** Not in the bookkeeping (or being deleted) but wanted: start downloading. */
        val add: List<String>,
        /** In the bookkeeping and no longer wanted: delete the download and its bytes. */
        val remove: List<String>,
        /** Finished according to the bookkeeping, but its bytes are not all on disk: download again. */
        val redownload: List<String>,
        /** Bytes in the download cache that no download owns and nothing wants: delete them. */
        val deleteOrphans: List<String>,
    ) {
        val isEmpty: Boolean get() = add.isEmpty() && remove.isEmpty() && redownload.isEmpty() && deleteOrphans.isEmpty()
    }

    /**
     * What to do so that the phone keeps exactly [wanted]. Idempotent: carrying the plan out and
     * planning again with the resulting facts gives an empty plan.
     *
     * @param entries the bookkeeping, by video id.
     * @param missingOnDisk songs checked on disk and found not complete there. Only acted on for
     *   completed entries, and only if [diskReadable] (a cache that cannot be read proves nothing).
     * @param cachedOnDisk songs with any bytes in the download cache.
     */
    fun plan(
        wanted: Set<String>,
        entries: Map<String, Entry>,
        missingOnDisk: Set<String>,
        cachedOnDisk: Set<String>,
        diskReadable: Boolean,
    ): Plan {
        val add = wanted.filter { id -> entries[id].let { it == null || it == Entry.REMOVING } }
        val remove = entries.filter { (id, entry) -> entry != Entry.REMOVING && id !in wanted }.keys.sorted()
        val redownload = if (!diskReadable) emptyList() else wanted.filter { id ->
            entries[id] == Entry.COMPLETED && id in missingOnDisk
        }
        val orphans = if (!diskReadable) emptyList() else cachedOnDisk.filter { it !in entries && it !in wanted }.sorted()
        return Plan(add, remove, redownload, orphans)
    }
}
