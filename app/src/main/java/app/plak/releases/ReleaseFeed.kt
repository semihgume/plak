package app.plak.releases

import app.plak.innertube.AlbumItem
import app.plak.library.FollowedArtist

/*
 * What the "new from your artists" page shows, worked out from the releases of each followed
 * artist. Pure: no requests, no clock; the caller passes the current year.
 *
 * The service gives a release's year but no date (measured 2026-11-22), so "new" means released
 * this year or last year, and "newest first" can only order by year. Within a year an artist's
 * releases keep the order of the artist page (albums before singles, newest first within each);
 * the artists are interleaved, each one's first release of the year before anyone's second, so
 * one prolific artist does not push the others down.
 */

/** A recent release of one or more followed artists. */
data class FollowedRelease(
    /** `MPREb_…`; opens the album page. */
    val browseId: String,
    val title: String,
    /** "Single" or "EP" as the service words it; null for an album (the albums shelf leaves it out). */
    val type: String?,
    val year: Int,
    val thumbnailUrl: String?,
    /** The followed artists that list it, in the order of the followed list; never empty. */
    val artists: List<String>,
)

/** How loading one followed artist's releases ended. */
sealed interface ArtistResult {
    data class Loaded(val releases: List<AlbumItem>) : ArtistResult

    /**
     * [isNetwork]: the service could not be reached; [detail] is the technical reason.
     * [earlier] is what an earlier load gave, kept on screen when a refresh fails.
     */
    data class Failed(val isNetwork: Boolean, val detail: String, val earlier: List<AlbumItem>? = null) : ArtistResult
}

/** The page's state for the followed artists as they are now. */
data class ReleaseFeed(
    /** Newest year first; see the file comment for the order within a year. */
    val releases: List<FollowedRelease>,
    val artistCount: Int,
    /** Artists whose releases are being loaded (again). */
    val loadingCount: Int,
    /** Artists whose last load failed; their releases are missing from [releases] unless an earlier load gave them. */
    val failures: List<ArtistResult.Failed>,
    /** The oldest year that counts as new; the newest is the year after it. */
    val fromYear: Int,
) {
    /** Artists that have an answer, loaded or failed, and are not being loaded again. */
    val doneCount: Int get() = artistCount - loadingCount

    companion object {
        /**
         * The feed for [artists] (in the followed list's order) from the [results] so far;
         * [loading] holds the ids being loaded. Results of artists no longer followed are ignored.
         */
        fun of(
            artists: List<FollowedArtist>,
            results: Map<String, ArtistResult>,
            loading: Set<String>,
            currentYear: Int,
        ): ReleaseFeed {
            val loaded = artists.mapNotNull { artist ->
                when (val result = results[artist.browseId]) {
                    is ArtistResult.Loaded -> artist.name to result.releases
                    is ArtistResult.Failed -> result.earlier?.let { artist.name to it }
                    null -> null
                }
            }
            return ReleaseFeed(
                releases = select(loaded, currentYear),
                artistCount = artists.size,
                loadingCount = artists.count { it.browseId in loading },
                failures = artists.filter { it.browseId !in loading }
                    .mapNotNull { results[it.browseId] as? ArtistResult.Failed },
                fromYear = fromYear(currentYear),
            )
        }

        /** Releases this year or last year count as new. */
        fun fromYear(currentYear: Int): Int = currentYear - 1

        /**
         * The recent releases of [artists] (name and that artist's releases in page order), merged
         * into one list: a release listed by two followed artists appears once, naming both.
         * Releases without a year, or older than [fromYear], are left out.
         */
        fun select(artists: List<Pair<String, List<AlbumItem>>>, currentYear: Int): List<FollowedRelease> {
            val from = fromYear(currentYear)
            val candidates = artists.flatMapIndexed { artistIndex, (_, releases) ->
                val perYear = HashMap<Int, Int>()
                releases.mapNotNull { album ->
                    val year = album.year?.trim()?.toIntOrNull()?.takeIf { it >= from } ?: return@mapNotNull null
                    val rank = perYear.merge(year, 1, Int::plus)!! - 1
                    Candidate(album, year, rank, artistIndex)
                }
            }
            return candidates
                .groupBy { it.album.browseId }
                .values
                .map { group ->
                    val best = group.minWith(ORDER)
                    val names = group.map { it.artistIndex }.distinct().sorted().map { artists[it].first }
                    best to FollowedRelease(
                        browseId = best.album.browseId,
                        title = best.album.title,
                        type = best.album.type,
                        year = best.year,
                        thumbnailUrl = best.album.thumbnailUrl,
                        artists = names,
                    )
                }
                .sortedWith(compareBy(ORDER) { it.first })
                .map { it.second }
        }

        private class Candidate(val album: AlbumItem, val year: Int, val rank: Int, val artistIndex: Int)

        private val ORDER: Comparator<Candidate> =
            compareByDescending<Candidate> { it.year }.thenBy { it.rank }.thenBy { it.artistIndex }
    }
}
