package app.plak.artwork

import app.plak.auto.ArtworkCache
import app.plak.auto.ArtworkUris
import app.plak.innertube.thumbnailUrl
import app.plak.ui.ArtworkSizes

/**
 * The rules for keeping the artwork of downloaded songs on the phone, as pure functions so they
 * can be tested on the JVM. [OfflineArtwork] gathers the facts and carries the plan out.
 *
 * One file per distinct image: every size of the same service image (`=w120-h120`, `=w544-h544`,
 * ...) maps to one source URL at [STORED_PX] and so to one file name, so the songs of an album
 * share one file and any place that asks for any size of it finds that file.
 */
object ArtworkPlanner {
    /**
     * Side of the kept image: the full player's size, so the largest place that shows artwork is
     * as sharp offline as online; every smaller place scales it down.
     */
    const val STORED_PX = ArtworkSizes.LARGE_PX

    /**
     * The URL to download and keep for a thumbnail URL in any size, or null if there is none or it
     * is not on the service's image hosts ([ArtworkUris.isAllowed], the same check the car's
     * artwork provider makes). URLs without a size option (video thumbnails) stay as they are.
     */
    fun sourceUrl(thumbnailUrl: String?): String? =
        thumbnailUrl(thumbnailUrl, STORED_PX)?.takeIf { ArtworkUris.isAllowed(it) }

    /** The file name the image behind [thumbnailUrl] (any size of it) is kept under, or null. */
    fun fileName(thumbnailUrl: String?): String? = sourceUrl(thumbnailUrl)?.let(ArtworkCache::key)

    /** Whether [name] can be one of ours (and not, say, a temporary file). */
    fun isFileName(name: String): Boolean = name.length == 64 && name.all { it in '0'..'9' || it in 'a'..'f' }

    /** The files that should exist for the kept songs' [thumbnailUrls]: file name to source URL. */
    fun wanted(thumbnailUrls: Iterable<String?>): Map<String, String> {
        val wanted = LinkedHashMap<String, String>()
        for (url in thumbnailUrls) {
            val source = sourceUrl(url) ?: continue
            wanted.getOrPut(ArtworkCache.key(source)) { source }
        }
        return wanted
    }

    data class Plan(
        /** Wanted, not on disk and not waiting for a retry: download now (name to URL). */
        val fetch: List<Pair<String, String>>,
        /** On disk and no kept song uses them any more. */
        val delete: List<String>,
        /** When the earliest image waiting for a retry may be tried, or null if none waits. */
        val nextRetryAt: Long?,
    )

    /**
     * What to do so that the phone holds exactly [wanted]'s images. Deleting needs no network;
     * nothing is downloaded unless [mayFetch] (the downloads' network requirement is met).
     *
     * @param retryNotBefore images that failed, with the time before which they are not tried again.
     */
    fun plan(
        wanted: Map<String, String>,
        present: Set<String>,
        retryNotBefore: Map<String, Long>,
        now: Long,
        mayFetch: Boolean,
    ): Plan {
        val delete = present.filter { it !in wanted }.sorted()
        val missing = wanted.filter { it.key !in present }
        val waiting = missing.keys.mapNotNull { name -> retryNotBefore[name]?.takeIf { it > now } }
        val fetch = if (!mayFetch) emptyList() else missing.filter { (name, _) -> (retryNotBefore[name] ?: 0L) <= now }.toList()
        return Plan(fetch, delete, waiting.minOrNull())
    }

    /** Delays before trying a failed image again, by the number of failures so far (1-based). */
    val RETRY_DELAYS_MS = listOf(60_000L, 5 * 60_000L, 30 * 60_000L, 2 * 3_600_000L, 6 * 3_600_000L)

    fun retryDelayMs(failures: Int, delays: List<Long> = RETRY_DELAYS_MS): Long =
        delays[(failures - 1).coerceIn(0, delays.lastIndex)]
}
