package app.plak.ui

import app.plak.library.ImportResult
import java.time.LocalDate

/** Pure helpers for the library screens; free of Android and Compose so they can be unit tested. */

/** The name suggested in the system's save dialog for a backup made on [date]. */
fun backupFileName(date: LocalDate): String = "plak-library-$date.json"

/** One line of the restore summary. */
enum class ImportSummaryItem {
    LIKED_ADDED, PLAYLISTS_ADDED, PLAYLISTS_SKIPPED, ALBUMS_ADDED, ARTISTS_ADDED, PLAYS_ADDED, SONGS_ADDED, SONGS_UPDATED,
}

/**
 * The non-zero counts of [result] worth telling the user, in display order. Empty when the
 * backup changed nothing and skipped nothing. Favorites whose like time moved earlier are not
 * listed: nothing visible changes for the user.
 */
fun importSummaryItems(result: ImportResult): List<Pair<ImportSummaryItem, Int>> = listOf(
    ImportSummaryItem.LIKED_ADDED to result.favoritesAdded,
    ImportSummaryItem.PLAYLISTS_ADDED to result.playlistsAdded,
    ImportSummaryItem.PLAYLISTS_SKIPPED to result.playlistsSkipped,
    ImportSummaryItem.ALBUMS_ADDED to result.albumsAdded,
    ImportSummaryItem.ARTISTS_ADDED to result.artistsAdded,
    ImportSummaryItem.PLAYS_ADDED to result.historyAdded,
    ImportSummaryItem.SONGS_ADDED to result.songsAdded,
    ImportSummaryItem.SONGS_UPDATED to result.songsUpdated,
).filter { it.second > 0 }

/** How a playlist cover is drawn from its thumbnails. */
enum class CoverLayout { PLACEHOLDER, SINGLE, GRID }

/** A 2x2 grid needs four distinct images; with fewer the first one fills the cover. */
fun coverLayout(thumbnailCount: Int): CoverLayout = when {
    thumbnailCount <= 0 -> CoverLayout.PLACEHOLDER
    thumbnailCount < 4 -> CoverLayout.SINGLE
    else -> CoverLayout.GRID
}
