package app.plak.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.max
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import app.plak.R
import app.plak.downloads.DownloadedSong
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.LogLevel
import app.plak.innertube.PlaylistItem
import app.plak.innertube.ServiceLink
import app.plak.innertube.ServiceLinks
import app.plak.innertube.Song
import app.plak.playback.PlayerConnection
import app.plak.settings.AppLanguages
import app.plak.settings.AppSettings
import app.plak.sorting.SongListId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * The whole UI: a NavHost for the screens (three tabs with their sub-screens, plus settings), the
 * mini player and the bottom navigation bar under it, and the full-screen player and its queue
 * as overlays above everything. Also owns the app-wide snackbar and the "add to playlist" picker.
 */
@Composable
fun AppRoot(
    playerConnection: PlayerConnection,
    settings: AppSettings,
    askForNotificationsOnce: () -> Unit,
    /** Puts the diagnostics report on the clipboard; true when the app should confirm it. */
    copyReport: (String) -> Boolean,
    /** Texts shared to the app ("Share > Plak"), each delivered once; a link in one is opened. */
    sharedTexts: Flow<String> = emptyFlow(),
) {
    // Activity-scoped: survives leaving the screens that use it (see LibraryViewModel).
    val activityOwner = checkNotNull(LocalViewModelStoreOwner.current)
    val library: LibraryViewModel = viewModel(factory = LibraryViewModel.Factory)
    val playerState by playerConnection.state.collectAsStateWithLifecycle()
    val sleepTimer by playerConnection.sleepTimer.collectAsStateWithLifecycle()
    val sleepTimerActions = remember(playerConnection) {
        SleepTimerActions(
            playerConnection::startSleepTimer,
            playerConnection::startSleepTimerAtEndOfSong,
            playerConnection::cancelSleepTimer,
        )
    }
    val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
    val pickerSongs by library.playlistPicker.collectAsStateWithLifecycle()
    val downloads: DownloadsViewModel = viewModel(factory = DownloadsViewModel.Factory)
    // Held as State objects, never read here: the states change on every progress tick, and only
    // the song rows that show a changed song should recompose (see DownloadUi).
    val downloadStates = downloads.states.collectAsStateWithLifecycle()
    val pinnedSongIds = downloads.pinnedSongIds.collectAsStateWithLifecycle()
    val downloadLikedState = settings.downloadLiked.collectAsStateWithLifecycle()
    val pinnedAlbumSongIds = downloads.pinnedAlbumSongIds.collectAsStateWithLifecycle()
    val downloadUi = remember(downloadStates, pinnedSongIds, downloadLikedState, pinnedAlbumSongIds) {
        DownloadUi(downloadStates, pinnedSongIds, downloadLikedState, pinnedAlbumSongIds)
    }
    val saver: SaveCopyViewModel = viewModel(factory = SaveCopyViewModel.Factory)
    val collections: CollectionsViewModel = viewModel(factory = CollectionsViewModel.Factory)
    val playlistQueue: PlaylistQueueViewModel = viewModel(factory = PlaylistQueueViewModel.Factory)
    // The view model outlives a rotation; the activity's player connection does not.
    LaunchedEffect(playlistQueue, playerConnection) { playlistQueue.attach(playerConnection) }
    val links: OpenLinkViewModel = viewModel(factory = OpenLinkViewModel.Factory)
    val resources = LocalResources.current
    val context = LocalContext.current
    val navController = rememberNavController()

    // The player and its queue are layers over every screen, not navigation destinations.
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }

    // Close the player when the queue ends. Only on a change from "has media": after a
    // rotation the state starts empty until the controller reconnects.
    var hadMedia by remember { mutableStateOf(false) }
    LaunchedEffect(playerState.hasMedia) {
        if (hadMedia && !playerState.hasMedia) {
            showPlayer = false
            showQueue = false
        }
        hadMedia = playerState.hasMedia
    }

    // One snackbar for the whole app, so a message shows once whichever screen is on top.
    // Messages are launched outside the effect that triggers them: consuming the error changes
    // the effect's key, which would otherwise cancel the snackbar.
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showMessage: (String) -> Unit = { text ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    val error = playerState.error
    LaunchedEffect(error?.id) {
        if (error != null) {
            playerConnection.consumeError(error.id)
            showMessage(resources.getString(R.string.playback_error, error.message))
        }
    }
    LaunchedEffect(library) {
        library.events.collect { event ->
            if (event is LibraryEvent.RemovedFromPlaylist) {
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result = snackbar.showSnackbar(
                        message = event.message(resources),
                        actionLabel = resources.getString(R.string.undo),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) library.undoRemoval(event.removed)
                }
            } else {
                showMessage(event.message(resources))
            }
        }
    }
    LaunchedEffect(downloads) {
        downloads.events.collect { showMessage(it.message(resources)) }
    }
    LaunchedEffect(playlistQueue) {
        playlistQueue.events.collect { showMessage(it.message(resources)) }
    }
    LaunchedEffect(collections) {
        collections.events.collect { showMessage(it.message(resources)) }
    }

    /**
     * Opens a catalog page in the tab the user is in, from anywhere: the player and the queue
     * close, and settings (which covers the tabs) is left first.
     */
    val openCatalogPage: (Any) -> Unit = { route ->
        showQueue = false
        showPlayer = false
        navController.leaveSettings()
        navController.navigate(route)
    }
    /** Opens one of the user's playlists in the Library tab, from anywhere (a saved copy). */
    val openOwnPlaylist: (Long) -> Unit = { id ->
        showQueue = false
        showPlayer = false
        navController.leaveSettings()
        navController.selectTab(TopLevelTab.LIBRARY)
        navController.navigate(PlaylistRoute(id))
    }
    LaunchedEffect(saver) {
        saver.events.collect { event ->
            if (event is SaveCopyEvent.Saved) {
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result = snackbar.showSnackbar(
                        message = event.message(resources),
                        actionLabel = resources.getString(R.string.open),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) openOwnPlaylist(event.playlistId)
                }
            } else {
                showMessage(event.message(resources))
            }
        }
    }
    // A link shared to the app or typed in search: a page opens in the current tab, a song plays
    // with its radio.
    val openLink: (ServiceLink) -> Unit = links::open
    LaunchedEffect(links) {
        links.targets.collect { target ->
            when (target) {
                is LinkTarget.Open -> openCatalogPage(target.route)
                is LinkTarget.PlaySong -> {
                    askForNotificationsOnce()
                    playlistQueue.playSongLink(target.videoId)
                }
                is LinkTarget.Failed -> showMessage(
                    resources.getString(if (target.network) R.string.link_no_connection_message else R.string.link_failed_message),
                )
            }
        }
    }
    LaunchedEffect(sharedTexts) {
        sharedTexts.collect { text ->
            val link = ServiceLinks.find(text)
            if (link != null) openLink(link) else showMessage(resources.getString(R.string.no_link_message))
        }
    }
    val shareSong: (Song) -> Unit = { song -> ShareContent.song(song)?.let { shareLink(context, it) } }

    val savedBefore by saver.question.collectAsStateWithLifecycle()
    savedBefore?.let { question ->
        SavedBeforeDialog(
            copyName = question.playlistName,
            onOpen = {
                saver.dismissQuestion()
                openOwnPlaylist(question.playlistId)
            },
            onSaveAnother = saver::saveAnother,
            onDismiss = saver::dismissQuestion,
        )
    }

    val playList: (List<Song>, Int) -> Unit = { songs, index ->
        askForNotificationsOnce()
        // A newer request replaces a whole playlist that is still loading.
        playlistQueue.cancel()
        playerConnection.playAll(songs, index)
    }
    val shuffle: (List<Song>) -> Unit = { songs -> if (songs.isNotEmpty()) playList(songs.shuffled(), 0) }
    val songActions = remember(playerConnection, library, downloads, resources) {
        SongActions(
            playNext = { song ->
                askForNotificationsOnce()
                playerConnection.playNext(song)
                showMessage(resources.getString(R.string.playing_next, song.title))
            },
            addToQueue = { song ->
                askForNotificationsOnce()
                playerConnection.addToQueue(song)
                showMessage(resources.getString(R.string.added_to_queue, song.title))
            },
            addToPlaylist = { song -> library.openPlaylistPicker(listOf(song)) },
            setLiked = library::setLiked,
            setDownloaded = downloads::setSongPinned,
            goToArtist = { id -> openCatalogPage(ArtistRoute(id)) },
            goToAlbum = { id -> openCatalogPage(AlbumRoute(id)) },
            startRadio = { song ->
                askForNotificationsOnce()
                playlistQueue.startRadio(song)
            },
            share = shareSong,
        )
    }

    pickerSongs?.let {
        val playlists by library.playlists.collectAsStateWithLifecycle()
        PlaylistPickerDialog(
            playlists = playlists,
            onPick = library::addPickedTo,
            onCreate = library::addPickedToNewPlaylist,
            onDismiss = library::dismissPlaylistPicker,
        )
    }

    CompositionLocalProvider(
        LocalSongActions provides songActions,
        LocalDownloadUi provides downloadUi,
        LocalCoveredByPlayer provides showPlayer,
    ) {
        Box(Modifier.fillMaxSize()) {
            val backStackEntry by navController.currentBackStackEntryAsState()
            val destination = backStackEntry?.destination
            // Before the first destination is set, assume the start screen (a tab's root).
            val showTabs = destination == null || TopLevelTab.entries.any { destination.hasRoute(it.root::class) }
            var bottomBarPx by remember { mutableIntStateOf(0) }

            Scaffold(
                // Screens under the player are hidden from accessibility services.
                modifier = if (showPlayer) Modifier.clearAndSetSemantics {} else Modifier,
                // Each screen handles the status bar itself (its own top app bar).
                contentWindowInsets = WindowInsets(0),
                bottomBar = {
                    Column(Modifier.onSizeChanged { bottomBarPx = it.height }) {
                        if (playerState.hasMedia) {
                            MiniPlayer(
                                state = playerState,
                                onOpen = { showPlayer = true },
                                onTogglePlayPause = playerConnection::togglePlayPause,
                                onNext = playerConnection::skipNext,
                                navigationBarInset = !showTabs,
                            )
                        }
                        if (showTabs) TabBar(navController, destination)
                    }
                },
            ) { padding ->
                NavHost(
                    navController = navController,
                    startDestination = SearchGraph,
                    // The bottom bar already covers the navigation bar inset; the screens'
                    // own Scaffolds must not add it again.
                    modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                    enterTransition = { fadeIn(tween(TRANSITION_MS)) },
                    exitTransition = { fadeOut(tween(TRANSITION_MS)) },
                    popEnterTransition = { fadeIn(tween(TRANSITION_MS)) },
                    popExitTransition = { fadeOut(tween(TRANSITION_MS)) },
                ) {
                    navigation<SearchGraph>(startDestination = SearchRoute) {
                        composable<SearchRoute> { entry ->
                            val search: SearchViewModel = viewModel(factory = SearchViewModel.Factory)
                            val query by search.query.collectAsStateWithLifecycle()
                            val results by search.results.collectAsStateWithLifecycle()
                            val suggestions by search.suggestions.collectAsStateWithLifecycle()
                            val history by search.history.collectAsStateWithLifecycle()
                            // Like dropUnlessResumed: a double tap opens a page once.
                            val open: (Any) -> Unit = { route ->
                                if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                    navController.navigate(route)
                                }
                            }
                            SearchScreen(
                                query = query,
                                results = results,
                                suggestions = suggestions,
                                history = history,
                                favoriteIds = favoriteIds,
                                onQueryChange = search::onQueryChange,
                                onFieldFocused = search::onFieldFocused,
                                onSearch = { search.search()?.let(openLink) },
                                onSearchText = { text -> search.search(text)?.let(openLink) },
                                onSelectTab = search::selectTab,
                                onRetry = search::retry,
                                onLoadMore = search::loadMore,
                                onItemClick = { item ->
                                    when (item) {
                                        // Just this song; the service continues with similar songs.
                                        is Song -> playList(listOf(item), 0)
                                        is AlbumItem -> open(AlbumRoute(item.browseId))
                                        is ArtistItem -> open(ArtistRoute(item.browseId))
                                        is PlaylistItem -> open(CatalogPlaylistRoute(item.playlistId))
                                    }
                                },
                                onRemoveHistory = search::removeFromHistory,
                                onClearHistory = search::clearHistory,
                                onOpenSettings = dropUnlessResumed { navController.navigate(SettingsRoute) },
                            )
                        }
                        catalogPages(navController, library, saver, collections, playlistQueue, askForNotificationsOnce, playList)
                    }
                    navigation<ExploreGraph>(startDestination = ExploreRoute) {
                        composable<ExploreRoute> { entry ->
                            val explore: ExploreViewModel = viewModel(factory = ExploreViewModel.Factory)
                            val exploreState by explore.state.collectAsStateWithLifecycle()
                            ExploreScreen(
                                state = exploreState,
                                favoriteIds = favoriteIds,
                                onRefresh = explore::refresh,
                                onRetry = explore::retry,
                                onLoadMore = explore::loadMore,
                                onNearEnd = explore::loadMoreIfIdle,
                                onOpen = { route -> navController.openFrom(entry, route) },
                                onPlay = playList,
                                onOpenSettings = dropUnlessResumed { navController.navigate(SettingsRoute) },
                            )
                        }
                        catalogPages(navController, library, saver, collections, playlistQueue, askForNotificationsOnce, playList)
                    }
                    navigation<LibraryGraph>(startDestination = LibraryRoute) {
                        composable<LibraryRoute> { entry ->
                            val favorites by library.favorites.collectAsStateWithLifecycle()
                            val playlists by library.sortedPlaylists.collectAsStateWithLifecycle()
                            val playlistSort by library.playlistSort.collectAsStateWithLifecycle()
                            val downloadedSongs by downloads.songs.collectAsStateWithLifecycle()
                            val savedAlbums by collections.savedAlbums.collectAsStateWithLifecycle()
                            val followedArtists by collections.followedArtists.collectAsStateWithLifecycle()
                            LibraryScreen(
                                likedCount = favorites?.size,
                                playlists = playlists,
                                playlistSort = playlistSort,
                                onSelectPlaylistSort = library::selectPlaylistSort,
                                onOpenLiked = dropUnlessResumed { navController.navigate(LikedSongsRoute) },
                                onOpenRecentlyPlayed = dropUnlessResumed { navController.navigate(RecentlyPlayedRoute) },
                                downloadCount = downloadedSongs?.size,
                                onOpenDownloads = dropUnlessResumed { navController.navigate(DownloadsRoute) },
                                albumCount = savedAlbums?.size,
                                onOpenAlbums = dropUnlessResumed { navController.navigate(SavedAlbumsRoute) },
                                artistCount = followedArtists?.size,
                                onOpenArtists = dropUnlessResumed { navController.navigate(FollowedArtistsRoute) },
                                onOpenReleases = dropUnlessResumed { navController.navigate(FollowedReleasesRoute) },
                                onOpenPlaylist = { id ->
                                    // Like dropUnlessResumed: a double tap opens it once.
                                    if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                        navController.navigate(PlaylistRoute(id))
                                    }
                                },
                                onCreatePlaylist = library::createPlaylist,
                                onOpenSettings = dropUnlessResumed { navController.navigate(SettingsRoute) },
                                onOpenStats = dropUnlessResumed { navController.navigate(StatsRoute) },
                            )
                        }
                        composable<StatsRoute> { entry ->
                            val statsVm: StatsViewModel = viewModel(factory = StatsViewModel.Factory)
                            val statsState by statsVm.state.collectAsStateWithLifecycle()
                            StatsScreen(
                                state = statsState,
                                favoriteIds = favoriteIds,
                                onSelectPeriod = statsVm::select,
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onPlay = playList,
                                onOpenArtist = { id -> navController.openFrom(entry, ArtistRoute(id)) },
                                onOpenAlbum = { id -> navController.openFrom(entry, AlbumRoute(id)) },
                            )
                        }
                        composable<LikedSongsRoute> {
                            val favorites by library.favorites.collectAsStateWithLifecycle()
                            val downloadLiked by downloadLikedState
                            val liked: SongListViewModel<Song> =
                                viewModel(factory = SongListViewModel.songs(SongListId.Liked, library.favorites))
                            SongListScreen(
                                title = stringResource(R.string.liked_songs),
                                list = liked.list,
                                favoriteIds = favoriteIds,
                                emptyText = stringResource(R.string.liked_songs_empty),
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onPlay = playList,
                                onShuffle = shuffle,
                                header = {
                                    val ids = remember(favorites) { favorites.orEmpty().map { it.videoId } }
                                    DownloadToggleRow(
                                        title = stringResource(R.string.download_liked),
                                        checked = downloadLiked,
                                        videoIds = ids,
                                        onCheckedChange = downloads::setDownloadLiked,
                                        confirmOffText = stringResource(R.string.remove_liked_downloads_text),
                                    )
                                },
                            )
                        }
                        composable<RecentlyPlayedRoute> {
                            val recent by library.recentlyPlayed.collectAsStateWithLifecycle()
                            var confirmingClear by rememberSaveable { mutableStateOf(false) }
                            if (confirmingClear) {
                                ConfirmDialog(
                                    title = stringResource(R.string.clear_history_title),
                                    text = stringResource(R.string.clear_history_text),
                                    confirmLabel = stringResource(R.string.clear),
                                    onConfirm = {
                                        confirmingClear = false
                                        library.clearHistory()
                                    },
                                    onDismiss = { confirmingClear = false },
                                )
                            }
                            val recentList: SongListViewModel<Song> =
                                viewModel(factory = SongListViewModel.songs(SongListId.Recent, library.recentlyPlayed))
                            SongListScreen(
                                title = stringResource(R.string.recently_played),
                                list = recentList.list,
                                favoriteIds = favoriteIds,
                                emptyText = stringResource(R.string.recently_played_empty),
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onPlay = playList,
                                onShuffle = shuffle,
                                actions = {
                                    if (!recent.isNullOrEmpty()) {
                                        TextButton(onClick = { confirmingClear = true }) {
                                            Text(stringResource(R.string.clear_history))
                                        }
                                    }
                                },
                            )
                        }
                        composable<DownloadsRoute> {
                            val downloadList: SongListViewModel<DownloadedSong> =
                                viewModel(factory = SongListViewModel.downloads(downloads.songs))
                            val storage by downloads.storage.collectAsStateWithLifecycle()
                            val wifiOnly by settings.downloadOnWifiOnly.collectAsStateWithLifecycle()
                            val waitingForSpace by downloads.waitingForSpace.collectAsStateWithLifecycle()
                            DownloadsScreen(
                                list = downloadList.list,
                                storage = storage,
                                favoriteIds = favoriteIds,
                                downloadOnWifiOnly = wifiOnly,
                                waitingForSpace = waitingForSpace,
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onPlay = playList,
                                onShuffle = shuffle,
                                onRetry = downloads::retry,
                                onRetryFailed = downloads::retryFailed,
                                onRemoveAll = downloads::removeAll,
                            )
                        }
                        composable<SavedAlbumsRoute> { entry ->
                            val albums by collections.savedAlbums.collectAsStateWithLifecycle()
                            val sort by collections.albumSort.collectAsStateWithLifecycle()
                            SavedAlbumsScreen(
                                albums = albums,
                                sort = sort,
                                onSelectSort = collections::selectAlbumSort,
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onOpen = { id -> navController.openFrom(entry, SavedAlbumRoute(id)) },
                            )
                        }
                        composable<SavedAlbumRoute> { entry ->
                            val albumVm: SavedAlbumViewModel = viewModel(factory = SavedAlbumViewModel.Factory)
                            val state by albumVm.state.collectAsStateWithLifecycle()
                            val pinnedAlbums by downloads.pinnedAlbumIds.collectAsStateWithLifecycle()
                            val back = dropUnlessResumed { navController.popBackStack() }
                            // Removed (here, on its album page or by a restore elsewhere): leave,
                            // but only if this screen is still the current one.
                            if (state == SavedAlbumUiState.Missing) LaunchedEffect(Unit) { back() }
                            val album = (state as? SavedAlbumUiState.Loaded)?.album
                            SavedAlbumScreen(
                                album = album,
                                favoriteIds = favoriteIds,
                                onBack = back,
                                onPlay = playList,
                                onShuffle = shuffle,
                                onOpenArtist = { id -> navController.openFrom(entry, ArtistRoute(id)) },
                                downloadPinned = albumVm.browseId in pinnedAlbums,
                                onDownloadChange = { pinned -> downloads.setAlbumPinned(albumVm.browseId, pinned) },
                                onRemove = {
                                    collections.removeAlbum(albumVm.browseId, album?.details?.title.orEmpty())
                                    back()
                                },
                            )
                        }
                        composable<FollowedArtistsRoute> { entry ->
                            val artists by collections.followedArtists.collectAsStateWithLifecycle()
                            val sort by collections.artistSort.collectAsStateWithLifecycle()
                            FollowedArtistsScreen(
                                artists = artists,
                                sort = sort,
                                onSelectSort = collections::selectArtistSort,
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onOpen = { id -> navController.openFrom(entry, ArtistRoute(id)) },
                                onUnfollow = { artist -> collections.unfollowArtist(artist.browseId, artist.name) },
                            )
                        }
                        composable<FollowedReleasesRoute> { entry ->
                            val releasesVm: FollowedReleasesViewModel = viewModel(factory = FollowedReleasesViewModel.Factory)
                            val feed by releasesVm.state.collectAsStateWithLifecycle()
                            val savedAlbumIds by collections.savedAlbumIds.collectAsStateWithLifecycle()
                            FollowedReleasesScreen(
                                feed = feed,
                                savedAlbumIds = savedAlbumIds,
                                onBack = dropUnlessResumed { navController.popBackStack() },
                                onRefresh = releasesVm::refresh,
                                onRetryFailed = releasesVm::retryFailed,
                                onOpen = { id -> navController.openFrom(entry, AlbumRoute(id)) },
                            )
                        }
                        composable<PlaylistRoute> {
                            val playlistVm: PlaylistViewModel = viewModel(factory = PlaylistViewModel.Factory)
                            val state by playlistVm.state.collectAsStateWithLifecycle()
                            val pinnedPlaylists by downloads.pinnedPlaylistIds.collectAsStateWithLifecycle()
                            val back = dropUnlessResumed { navController.popBackStack() }
                            // Deleted (here or by a restore elsewhere): leave, but only if this
                            // screen is still the current one.
                            if (state == PlaylistUiState.Missing) LaunchedEffect(Unit) { back() }
                            val playlist = (state as? PlaylistUiState.Loaded)?.playlist
                            PlaylistScreen(
                                playlist = playlist,
                                favoriteIds = favoriteIds,
                                onBack = back,
                                onPlay = playList,
                                onShuffle = shuffle,
                                onRename = { name -> library.renamePlaylist(playlistVm.playlistId, name) },
                                onDelete = {
                                    library.deletePlaylist(playlistVm.playlistId, playlist?.name.orEmpty())
                                    back()
                                },
                                onRemoveEntry = library::removeFromPlaylist,
                                onMove = { from, to -> library.moveInPlaylist(playlistVm.playlistId, from, to) },
                                downloadPinned = playlistVm.playlistId in pinnedPlaylists,
                                onDownloadChange = { pinned -> downloads.setPlaylistPinned(playlistVm.playlistId, pinned) },
                                list = playlistVm.entries,
                            )
                        }
                        catalogPages(navController, library, saver, collections, playlistQueue, askForNotificationsOnce, playList)
                    }
                    composable<SettingsRoute> {
                        // Activity-scoped, as before: a running self-test outlives the screen.
                        val diagnostics: DiagnosticsViewModel =
                            viewModel(viewModelStoreOwner = activityOwner, factory = DiagnosticsViewModel.Factory)
                        val entries by diagnostics.entries.collectAsStateWithLifecycle()
                        val lastError by diagnostics.lastError.collectAsStateWithLifecycle()
                        val selfTest by diagnostics.selfTest.collectAsStateWithLifecycle()
                        val normalizeLoudness by settings.normalizeLoudness.collectAsStateWithLifecycle()
                        val skipSilence by settings.skipSilence.collectAsStateWithLifecycle()
                        val equalizer: EqualizerViewModel = viewModel(factory = EqualizerViewModel.Factory)
                        val equalizerAvailability by equalizer.availability.collectAsStateWithLifecycle()
                        val equalizerSettings by equalizer.settings.collectAsStateWithLifecycle()
                        val audioQuality by settings.audioQuality.collectAsStateWithLifecycle()
                        val autoplay by settings.autoplay.collectAsStateWithLifecycle()
                        val keepSearchHistory by settings.keepSearchHistory.collectAsStateWithLifecycle()
                        val backup by library.backupState.collectAsStateWithLifecycle()
                        val storageUse by downloads.storage.collectAsStateWithLifecycle()
                        val cacheLimit by settings.cacheLimitBytes.collectAsStateWithLifecycle()
                        val wifiOnly by settings.downloadOnWifiOnly.collectAsStateWithLifecycle()
                        val downloadLiked by downloadLikedState
                        val exportLauncher = rememberLauncherForActivityResult(
                            ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE),
                        ) { uri -> if (uri != null) library.exportTo(uri) }
                        val restoreLauncher = rememberLauncherForActivityResult(
                            ActivityResultContracts.OpenDocument(),
                        ) { uri -> if (uri != null) library.importFrom(uri) }
                        val settingsContext = LocalContext.current
                        SettingsScreen(
                            language = if (AppLanguages.isSupported) AppLanguages.current(settingsContext) else null,
                            onLanguageChange = { if (AppLanguages.isSupported) AppLanguages.set(settingsContext, it) },
                            info = diagnostics.buildInfo,
                            lastError = lastError,
                            selfTest = selfTest,
                            logCount = entries.size,
                            logErrorCount = remember(entries) { entries.count { it.level == LogLevel.ERROR } },
                            backup = backup,
                            autoplay = autoplay,
                            onAutoplayChange = settings::setAutoplay,
                            normalizeLoudness = normalizeLoudness,
                            onNormalizeLoudnessChange = settings::setNormalizeLoudness,
                            skipSilence = skipSilence,
                            onSkipSilenceChange = settings::setSkipSilence,
                            equalizerRow = {
                                EqualizerSettingsRow(
                                    equalizerAvailability,
                                    equalizerSettings,
                                    onOpen = dropUnlessResumed { navController.navigate(EqualizerRoute) },
                                )
                            },
                            audioQuality = audioQuality,
                            onWifiAudioQualityChange = settings::setWifiAudioQuality,
                            onMobileAudioQualityChange = settings::setMobileAudioQuality,
                            keepSearchHistory = keepSearchHistory,
                            onKeepSearchHistoryChange = settings::setKeepSearchHistory,
                            storage = StorageSettingsState(storageUse, cacheLimit, wifiOnly, downloadLiked),
                            onCacheLimitChange = settings::setCacheLimitBytes,
                            onClearCache = downloads::clearCache,
                            onDownloadOnWifiOnlyChange = settings::setDownloadOnWifiOnly,
                            onDownloadLikedChange = downloads::setDownloadLiked,
                            // Read at the moment the switch is turned off; reading the states here
                            // would recompose settings on every progress tick.
                            likedDownloadsExist = {
                                val progress = downloadProgress(favoriteIds, downloadStates.value)
                                confirmTurningOff(progress)
                            },
                            onBack = dropUnlessResumed { navController.popBackStack() },
                            onRunSelfTest = diagnostics::runSelfTest,
                            onCopyReport = { copyReport(diagnostics.report()) },
                            onOpenEventLog = dropUnlessResumed { navController.navigate(EventLogRoute) },
                            onExportBackup = { exportLauncher.launch(backupFileName(LocalDate.now())) },
                            // Some file managers do not label .json files as JSON.
                            onRestoreBackup = { restoreLauncher.launch(RESTORE_MIME_TYPES) },
                            onDismissBackupResult = library::dismissBackupResult,
                        )
                    }
                    composable<EqualizerRoute> {
                        val equalizer: EqualizerViewModel = viewModel(factory = EqualizerViewModel.Factory)
                        val availability by equalizer.availability.collectAsStateWithLifecycle()
                        val equalizerSettings by equalizer.settings.collectAsStateWithLifecycle()
                        EqualizerScreen(
                            availability = availability,
                            settings = equalizerSettings,
                            onEnabledChange = equalizer::setEnabled,
                            onSelectPreset = equalizer::selectPreset,
                            onBandLevelChange = equalizer::setBandLevel,
                            onReset = equalizer::reset,
                            onBack = dropUnlessResumed { navController.popBackStack() },
                        )
                    }
                    composable<EventLogRoute> {
                        val diagnostics: DiagnosticsViewModel =
                            viewModel(viewModelStoreOwner = activityOwner, factory = DiagnosticsViewModel.Factory)
                        val entries by diagnostics.entries.collectAsStateWithLifecycle()
                        EventLogScreen(
                            entries = entries,
                            onBack = dropUnlessResumed { navController.popBackStack() },
                            onClearLog = diagnostics::clearLog,
                        )
                    }
                }
                // The player's back handlers are composed after the NavHost, in the same
                // (sub)composition, so they are registered after its own and win while the
                // player is open. Each is enabled only while its layer is the top one;
                // otherwise back belongs to the NavHost (sub-screens) or the system
                // (predictive back-to-home on a tab's root).
                BackHandler(enabled = showPlayer && !showQueue) { showPlayer = false }
                BackHandler(enabled = showPlayer && showQueue) { showQueue = false }
            }

            AnimatedVisibility(
                visible = showPlayer,
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                val current = playerState.current
                PlayerScreen(
                    state = playerState,
                    onCollapse = { showPlayer = false },
                    onOpenQueue = { showQueue = true },
                    onTogglePlayPause = playerConnection::togglePlayPause,
                    onSkipPrevious = playerConnection::skipPrevious,
                    onSkipNext = playerConnection::skipNext,
                    onSeek = playerConnection::seekTo,
                    onShuffleUpcoming = {
                        playerConnection.shuffleUpcoming()
                        showMessage(resources.getString(R.string.shuffled_upcoming))
                    },
                    onCycleRepeat = playerConnection::cycleRepeat,
                    liked = current != null && current.videoId in favoriteIds,
                    onToggleLike = { current?.let { library.setLiked(it, it.videoId !in favoriteIds) } },
                    onAddToPlaylist = { current?.let { library.openPlaylistPicker(listOf(it)) } },
                    onDownload = { current?.let { downloads.toggleSong(it, it.videoId in favoriteIds) } },
                    onGoToArtist = current?.artistId?.let { id -> { openCatalogPage(ArtistRoute(id)) } },
                    onGoToAlbum = current?.albumId?.let { id -> { openCatalogPage(AlbumRoute(id)) } },
                    sleepTimer = sleepTimer,
                    sleepTimerActions = sleepTimerActions,
                    onSetSpeed = playerConnection::setSpeed,
                    onStartRadio = current?.let { song ->
                        {
                            askForNotificationsOnce()
                            // The song plays on from where it is.
                            playlistQueue.startRadio(song, playerState.positionMs)
                        }
                    },
                    onShare = current?.let { song -> { shareSong(song) } },
                    modifier = if (showQueue) Modifier.clearAndSetSemantics {} else Modifier,
                )
            }

            AnimatedVisibility(
                visible = showPlayer && showQueue,
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                QueueScreen(
                    state = playerState,
                    favoriteIds = favoriteIds,
                    onBack = { showQueue = false },
                    onSkipTo = playerConnection::skipTo,
                    onRemove = playerConnection::removeAt,
                    onMove = playerConnection::move,
                )
            }

            val snackbarPlacement = if (showPlayer && !showQueue) {
                // The full player's controls are at the bottom: show it under the player's
                // header instead of over them.
                Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = PlayerHeaderHeight)
            } else {
                // Above the mini player and the tab bar when they are on screen, else above the
                // navigation bar or the keyboard.
                val density = LocalDensity.current
                val bottomBar = if (showPlayer) 0 else bottomBarPx
                val bottom = max(
                    with(density) { bottomBar.toDp() },
                    max(
                        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                        WindowInsets.ime.asPaddingValues().calculateBottomPadding(),
                    ),
                )
                Modifier.align(Alignment.BottomCenter).padding(bottom = bottom)
            }
            SnackbarHost(
                snackbar,
                Modifier
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .then(snackbarPlacement),
            )
        }
    }
}

/**
 * The bottom navigation bar. Switching tabs saves the current tab's back stack and restores the
 * other one's, so each tab keeps its sub-screen, search results and scroll positions.
 */
@Composable
private fun TabBar(navController: NavController, destination: NavDestination?) {
    NavigationBar {
        TopLevelTab.entries.forEach { tab ->
            val selected = destination?.hierarchy?.any { it.hasRoute(tab.graph::class) }
                ?: (tab == TopLevelTab.SEARCH)
            NavigationBarItem(
                selected = selected,
                onClick = { if (!selected) navController.selectTab(tab) },
                icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                label = { Text(stringResource(tab.label)) },
            )
        }
    }
}

/**
 * Switches to [tab], saving the current tab's back stack and restoring [tab]'s, unless [tab] is
 * the current one already.
 */
private fun NavController.selectTab(tab: TopLevelTab) {
    if (currentDestination?.hierarchy?.any { it.hasRoute(tab.graph::class) } == true) return
    navigate(tab.graph) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * Closes settings and the event log above it, uncovering the tab under them. Does nothing when
 * settings is not open (popBackStack finds no such entry).
 */
private fun NavController.leaveSettings() {
    popBackStack(SettingsRoute, inclusive = true)
}

private fun SaveCopyEvent.message(resources: Resources): String = when (this) {
    is SaveCopyEvent.Saved -> if (truncated) {
        resources.getQuantityString(R.plurals.save_copy_truncated_message, count, name, count)
    } else {
        resources.getString(R.string.save_copy_saved_message, name)
    }
    is SaveCopyEvent.LoadFailed -> resources.getString(R.string.save_copy_load_failed_message, name)
    is SaveCopyEvent.NoSongs -> resources.getString(R.string.save_copy_no_songs_message, name)
    is SaveCopyEvent.WriteFailed -> resources.getString(R.string.save_copy_write_failed_message, name, detail)
}

private fun PlaylistQueueEvent.message(resources: Resources): String = when (this) {
    is PlaylistQueueEvent.RestFailed -> resources.getString(R.string.queue_playlist_rest_failed_message, name)
    is PlaylistQueueEvent.ShuffleIncomplete -> resources.getString(R.string.queue_playlist_shuffle_incomplete_message, name)
    is PlaylistQueueEvent.RadioFailed -> resources.getString(R.string.radio_failed_message, title)
    is PlaylistQueueEvent.SongLinkFailed ->
        resources.getString(if (network) R.string.link_no_connection_message else R.string.song_link_failed_message)
}

private fun LibraryEvent.message(resources: Resources): String = when (this) {
    is LibraryEvent.Liked -> resources.getString(R.string.liked_message, title)
    is LibraryEvent.Unliked -> resources.getString(R.string.unliked_message, title)
    is LibraryEvent.AddedToPlaylist -> resources.getString(R.string.added_to_playlist_message, playlistName)
    is LibraryEvent.PlaylistCreated -> resources.getString(R.string.playlist_created_message, name)
    is LibraryEvent.PlaylistDeleted -> resources.getString(R.string.playlist_deleted_message, name)
    is LibraryEvent.RemovedFromPlaylist ->
        resources.getString(R.string.removed_from_playlist_message, removed.song.title)
    LibraryEvent.HistoryCleared -> resources.getString(R.string.history_cleared_message)
    LibraryEvent.BackupSaved -> resources.getString(R.string.backup_saved_message)
    is LibraryEvent.Failed -> resources.getString(R.string.library_error_message, detail)
}

private fun DownloadEvent.message(resources: Resources): String = when (this) {
    is DownloadEvent.SongAdded -> resources.getString(R.string.download_added_message, title)
    is DownloadEvent.SongRemoved -> resources.getString(R.string.download_removed_message, title)
    is DownloadEvent.KeptWithLiked -> resources.getString(R.string.kept_with_liked_message, title)
    is DownloadEvent.KeptWithPlaylist -> resources.getString(R.string.kept_with_playlist_message, title)
    is DownloadEvent.KeptWithAlbum -> resources.getString(R.string.kept_with_album_message, title)
    DownloadEvent.Retrying -> resources.getString(R.string.retrying_downloads_message)
    DownloadEvent.AllRemoved -> resources.getString(R.string.all_downloads_removed_message)
    DownloadEvent.CacheCleared -> resources.getString(R.string.cache_cleared_message)
    is DownloadEvent.Failed -> resources.getString(R.string.download_error_message, detail)
}

private fun CollectionEvent.message(resources: Resources): String = when (this) {
    is CollectionEvent.AlbumSaved -> resources.getString(R.string.album_saved_message, title)
    is CollectionEvent.AlbumRemoved -> resources.getString(R.string.album_removed_message, title)
    is CollectionEvent.ArtistFollowed -> resources.getString(R.string.artist_followed_message, name)
    is CollectionEvent.ArtistUnfollowed -> resources.getString(R.string.artist_unfollowed_message, name)
    is CollectionEvent.Failed -> resources.getString(R.string.library_error_message, detail)
}

private const val TRANSITION_MS = 200
private const val BACKUP_MIME_TYPE = "application/json"
private val RESTORE_MIME_TYPES = arrayOf("application/json", "text/*", "application/octet-stream")
