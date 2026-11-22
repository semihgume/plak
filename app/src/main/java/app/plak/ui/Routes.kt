package app.plak.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.plak.R
import kotlinx.serialization.Serializable

/*
 * Navigation destinations (type-safe routes for navigation-compose). Each bottom-bar tab is a
 * nested graph so that switching tabs saves and restores that tab's whole back stack.
 * Settings sits at the root: it is opened from either tab and covers the bottom bar, as does
 * the event log that is opened from it.
 * The full-screen player and the queue are not destinations; they are overlays (see AppRoot).
 */

@Serializable data object SearchGraph
@Serializable data object SearchRoute

@Serializable data object LibraryGraph
@Serializable data object LibraryRoute
@Serializable data object LikedSongsRoute
@Serializable data object RecentlyPlayedRoute
@Serializable data class PlaylistRoute(val id: Long)
@Serializable data object DownloadsRoute
@Serializable data object SavedAlbumsRoute

/** A saved album as stored in the library; [AlbumRoute] is the album's catalog page. */
@Serializable data class SavedAlbumRoute(val browseId: String)
@Serializable data object FollowedArtistsRoute

/** The recent albums and singles of the followed artists. */
@Serializable data object FollowedReleasesRoute
@Serializable data object StatsRoute

@Serializable data object ExploreGraph
@Serializable data object ExploreRoute

// Catalog pages. They are registered inside every tab's graph, so a page opens within the tab
// it was reached from and that tab's back stack keeps it.
@Serializable data class AlbumRoute(val browseId: String)
@Serializable data class ArtistRoute(val browseId: String)

/** A playlist of the service; [PlaylistRoute] is one of the user's own. */
@Serializable data class CatalogPlaylistRoute(val playlistId: String, val params: String? = null)

/** The full album or singles list of an artist; [title] is the shelf title it was opened from. */
@Serializable data class ArtistAlbumsRoute(val browseId: String, val params: String?, val title: String)

// Discovery pages, opened from the top of the Explore tab; registered with the catalog pages.
@Serializable data object MoodsRoute

/** A mood or genre category; [title] is the button or shelf it was opened from, shown until the page's own arrives. */
@Serializable data class MoodCategoryRoute(val params: String, val title: String)
@Serializable data object ChartsRoute
@Serializable data object NewReleasesRoute

/** Every card behind a new-releases shelf; [title] is that shelf's title. */
@Serializable data class CardGridRoute(val browseId: String, val params: String?, val title: String)

@Serializable data object SettingsRoute
@Serializable data object EventLogRoute
@Serializable data object EqualizerRoute

/** The bottom navigation bar's destinations, in display order. */
enum class TopLevelTab(val graph: Any, val root: Any, @param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    SEARCH(SearchGraph, SearchRoute, R.string.tab_search, R.drawable.ic_search),
    EXPLORE(ExploreGraph, ExploreRoute, R.string.tab_explore, R.drawable.ic_explore),
    LIBRARY(LibraryGraph, LibraryRoute, R.string.tab_library, R.drawable.ic_library),
}
