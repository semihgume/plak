package app.plak.downloads

/**
 * Whether downloads may write to the phone now, so a full phone holds the downloads back instead
 * of failing them one by one. Pure; tested on the JVM.
 *
 * Downloads stop while less than [FLOOR_BYTES] would be left after writing what is about to be
 * written ([neededBytes]), so the phone stays usable (apps, photos, updates). Once held, they
 * start again only when [RESUME_MARGIN_BYTES] more than that is free, so a download that frees or
 * fills a few megabytes does not flip the state back and forth.
 */
object FreeSpacePolicy {
    /** Space left for everything else on the phone. */
    const val FLOOR_BYTES = 300L * 1024 * 1024

    /** Extra free space needed to start again after a hold. */
    const val RESUME_MARGIN_BYTES = 50L * 1024 * 1024

    /**
     * @param freeBytes free space on the volume holding the download cache.
     * @param neededBytes what the running and next downloads still write, as far as known.
     * @param holding downloads are held for space now.
     */
    fun mayDownload(freeBytes: Long, neededBytes: Long, holding: Boolean): Boolean {
        val left = freeBytes - neededBytes.coerceAtLeast(0L)
        return left >= if (holding) FLOOR_BYTES + RESUME_MARGIN_BYTES else FLOOR_BYTES
    }

    /** A download's size as far as it is known: [length] is negative when unknown. */
    data class Transfer(val length: Long, val downloaded: Long)

    /**
     * Bytes the next [parallel] transfers still have to write; the running ones come first in
     * [transfers]. A transfer of unknown length counts as nothing (the floor covers a song).
     */
    fun neededBytes(transfers: List<Transfer>, parallel: Int): Long =
        transfers.take(parallel.coerceAtLeast(0)).sumOf { t ->
            if (t.length > 0) (t.length - t.downloaded.coerceAtLeast(0L)).coerceAtLeast(0L) else 0L
        }
}
