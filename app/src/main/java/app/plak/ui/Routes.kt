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

@Serializable data object SettingsRoute
@Serializable data object EventLogRoute

/** The bottom navigation bar's destinations, in display order. */
enum class TopLevelTab(val graph: Any, val root: Any, @param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    SEARCH(SearchGraph, SearchRoute, R.string.tab_search, R.drawable.ic_search),
    LIBRARY(LibraryGraph, LibraryRoute, R.string.tab_library, R.drawable.ic_library),
}
