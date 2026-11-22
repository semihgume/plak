package app.plak.ui

import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.plak.R
import app.plak.innertube.Song

/**
 * Registers the catalog pages (album, artist, service playlist, an artist's albums) in the graph
 * being built. AppRoot calls it inside every tab's graph, so a page opens within the tab it was
 * reached from and that tab's back stack keeps it.
 *
 * @param saver activity-scoped, so a "Save to library" of a service playlist outlives the page that started it.
 * @param collections activity-scoped: saving an album and following an artist.
 * @param playlistQueue activity-scoped, so the rest of a service playlist is queued after its
 *   page is closed.
 * @param beforePlay called when the user starts playback from a service playlist (the other pages
 *   go through [playList], which calls it itself).
 */
fun NavGraphBuilder.catalogPages(
    navController: NavController,
    library: LibraryViewModel,
    saver: SaveCopyViewModel,
    collections: CollectionsViewModel,
    playlistQueue: PlaylistQueueViewModel,
    beforePlay: () -> Unit,
    playList: (List<Song>, Int) -> Unit,
) {
    val shuffle: (List<Song>) -> Unit = { songs -> if (songs.isNotEmpty()) playList(songs.shuffled(), 0) }

    composable<AlbumRoute> { entry ->
        val vm: AlbumViewModel = viewModel(factory = AlbumViewModel.Factory)
        val state by vm.state.collectAsStateWithLifecycle()
        val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
        val savedAlbumIds by collections.savedAlbumIds.collectAsStateWithLifecycle()
        val browseId = entry.toRoute<AlbumRoute>().browseId
        AlbumScreen(
            state = state,
            favoriteIds = favoriteIds,
            saved = savedAlbumIds?.let { browseId in it },
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
            onPlay = playList,
            onShuffle = shuffle,
            onSave = collections::saveAlbum,
            onRemove = { album -> collections.removeAlbum(album.browseId, album.title) },
        )
    }
    composable<ArtistRoute> { entry ->
        val vm: ArtistViewModel = viewModel(factory = ArtistViewModel.Factory)
        val state by vm.state.collectAsStateWithLifecycle()
        val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
        val followedArtistIds by collections.followedArtistIds.collectAsStateWithLifecycle()
        val browseId = entry.toRoute<ArtistRoute>().browseId
        ArtistScreen(
            state = state,
            favoriteIds = favoriteIds,
            followed = followedArtistIds?.let { browseId in it },
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
            onPlay = playList,
            onFollow = collections::followArtist,
            onUnfollow = { artist -> collections.unfollowArtist(artist.browseId, artist.name) },
        )
    }
    composable<CatalogPlaylistRoute> { entry ->
        val vm: CatalogPlaylistViewModel = viewModel(factory = CatalogPlaylistViewModel.Factory)
        val state by vm.state.collectAsStateWithLifecycle()
        val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
        val saving by saver.saving.collectAsStateWithLifecycle()
        val key = SaveCopyViewModel.playlistKey(entry.toRoute<CatalogPlaylistRoute>().playlistId)
        val untitled = stringResource(R.string.untitled_playlist)
        val nameOf = { content: PlaylistContent -> content.header.title.ifBlank { untitled } }
        CatalogPlaylistScreen(
            state = state,
            favoriteIds = favoriteIds,
            saving = key in saving,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onLoadMore = vm::loadMore,
            onNearEnd = vm::loadMoreIfIdle,
            // The whole playlist: playback starts with what is loaded, the rest follows.
            onPlay = { content, index ->
                beforePlay()
                playlistQueue.play(nameOf(content), content.songs, index, content.continuation)
            },
            // Loads every page first; runs in the page's scope, so closing the page cancels it.
            onShuffle = { content ->
                beforePlay()
                val name = nameOf(content)
                vm.shuffle { loaded -> playlistQueue.shuffle(name, loaded.songs, loaded.continuation) }
            },
            onSave = { content -> saver.save(key, nameOf(content), content.songs, content.continuation) },
        )
    }
    composable<ArtistAlbumsRoute> { entry ->
        val vm: ArtistAlbumsViewModel = viewModel(factory = ArtistAlbumsViewModel.Factory)
        val state by vm.state.collectAsStateWithLifecycle()
        ArtistAlbumsScreen(
            title = entry.toRoute<ArtistAlbumsRoute>().title,
            state = state,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
        )
    }
    discoveryPages(navController, library, playList)
}

/** Opens [route] from the page of [entry], unless that page is no longer the resumed one (a double tap). */
fun NavController.openFrom(entry: NavBackStackEntry, route: Any) {
    if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) navigate(route)
}
