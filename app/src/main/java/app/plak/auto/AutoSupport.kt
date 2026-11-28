package app.plak.auto

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import app.plak.AppContainer
import app.plak.R
import app.plak.diagnostics.AppLog
import app.plak.downloads.DownloadStatus
import app.plak.innertube.InnerTube
import app.plak.innertube.Song
import app.plak.playback.QueuePersistence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Everything the media library session needs for Android Auto (and other browsing controllers,
 * the assistant, Bluetooth), built in one place so [app.plak.playback.PlaybackService] stays thin:
 * the session's [player] wrapper, the [callback] with the library and the catalog behind it, the
 * like button and the browse change notifications. Main thread only.
 */
@UnstableApi
class AutoSupport(
    context: Context,
    private val container: AppContainer,
    /** The real player; recovery, autoplay and the rest keep listening to it directly. */
    exoPlayer: Player,
    persistence: QueuePersistence,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val res = context.resources

    /** The player to give the session: errors carry short, localized messages. */
    val player: Player = UserFacingErrorPlayer(exoPlayer) { error ->
        when (UserFacingErrorPlayer.kindOf(error)) {
            UserFacingErrorPlayer.Kind.NO_CONNECTION -> res.getString(R.string.auto_error_no_connection)
            UserFacingErrorPlayer.Kind.SONG_UNPLAYABLE -> res.getString(R.string.auto_error_song_unplayable)
        }
    }

    private val library = CarLibrary.of(container.library, container.downloads, container.listSorts)
    private val search = LibrarySessionCallback.SongSearch(scope, SystemClock::elapsedRealtime) { query ->
        searchWithTimeout(container.innerTube, query)
    }

    private val catalog = CarCatalog.of(container.innerTube, log = { note -> AppLog.w(TAG, note) })
    private val catalogFolders = CatalogFolders(catalog, scope, SystemClock::elapsedRealtime, log = { note -> AppLog.w(TAG, note) })
    private val catalogSearch = CatalogSearch(scope, SystemClock::elapsedRealtime, catalog::search) { kind, error ->
        AppLog.w(TAG, "car search: $kind left out (${error?.javaClass?.simpleName ?: "timed out"})")
    }

    private val likeButton = LikeButton(
        player = exoPlayer,
        favoriteIds = container.library.favoriteIds(),
        toggleFavorite = { song -> container.library.toggleFavorite(song) },
        labels = LikeButton.Labels(like = res.getString(R.string.like), unlike = res.getString(R.string.unlike)),
        scope = scope,
    )

    private val tree = BrowseTree(
        library = library,
        catalog = catalogFolders,
        labels = BrowseTree.Labels(
            recentlyPlayed = res.getString(R.string.recently_played),
            liked = res.getString(R.string.liked_songs),
            playlists = res.getString(R.string.playlists),
            downloads = res.getString(R.string.downloads),
            explore = res.getString(R.string.tab_explore),
            songsGroup = res.getString(R.string.search_tab_songs),
            albumsGroup = res.getString(R.string.search_tab_albums),
            artistsGroup = res.getString(R.string.search_tab_artists),
            playlistsGroup = res.getString(R.string.search_tab_playlists),
            shuffle = res.getString(R.string.shuffle),
            songCount = { n -> res.getQuantityString(R.plurals.song_count, n, n) },
        ),
        artworkUri = { url -> ArtworkUris.contentUri(artworkAuthority(context), url)?.toUri() },
        icons = BrowseTree.Icons(
            recent = resourceUri(context, R.drawable.ic_auto_history),
            liked = resourceUri(context, R.drawable.ic_auto_favorite),
            playlists = resourceUri(context, R.drawable.ic_auto_playlists),
            downloads = resourceUri(context, R.drawable.ic_auto_downloads),
            explore = resourceUri(context, R.drawable.ic_auto_explore),
            emptyPlaylist = resourceUri(context, R.drawable.ic_auto_music_note),
            shuffle = resourceUri(context, R.drawable.ic_auto_shuffle),
        ),
    )

    val callback = LibrarySessionCallback(
        ownPackage = context.packageName,
        isSystemApp = { packageName -> isSystemApp(context, packageName) },
        tree = tree,
        resolver = PlayRequestResolver(
            library,
            catalogSongs = catalogFolders::songsOf,
            search = search::search,
            savedQueue = { persistence.load().await() },
        ),
        search = search,
        catalogSearch = catalogSearch,
        persistence = persistence,
        likeButton = likeButton,
        messages = LibrarySessionCallback.Messages(
            noConnection = res.getString(R.string.auto_error_no_connection),
            libraryEmpty = res.getString(R.string.auto_error_library_empty),
            nothingHere = res.getString(R.string.auto_error_nothing_here),
            failed = res.getString(R.string.auto_error_failed),
            loadFailed = res.getString(R.string.auto_error_load_failed),
            noResults = { query -> res.getString(R.string.search_empty, query) },
        ),
        scope = scope,
        mainExecutor = ContextCompat.getMainExecutor(context),
    )

    private var notifier: BrowseChangeNotifier? = null

    /** Starts the parts that need the built session. */
    fun attach(session: MediaLibrarySession) {
        likeButton.start(session)
        notifier = BrowseChangeNotifier(
            scope = scope,
            recentlyPlayed = container.library.recentlyPlayed(CarLibrary.RECENT_LIMIT),
            liked = container.library.favorites(),
            playlists = container.library.playlists(),
            downloaded = container.downloads.songs()
                .map { songs -> songs.filter { it.state.status == DownloadStatus.DOWNLOADED }.map { it.song } }
                .distinctUntilChanged(),
            songSort = container.listSorts::songSort,
            playlistSort = container.listSorts.playlistSort,
            onError = { e -> AppLog.e(TAG, "cannot watch the library for car updates", e) },
        ) { parentId, count ->
            try {
                session.notifyChildrenChanged(parentId, count, null)
            } catch (e: Exception) {
                AppLog.e(TAG, "could not notify a folder change", e)
            }
        }.also { it.start() }
    }

    fun release() {
        notifier?.stop()
        notifier = null
        likeButton.release()
        scope.cancel()
    }

    private companion object {
        const val TAG = "auto"

        /** Voice and car searches give up after this long; the car shows "no connection". */
        const val SEARCH_TIMEOUT_MS = 10_000L

        fun artworkAuthority(context: Context) = "${context.packageName}.artwork"

        fun resourceUri(context: Context, @DrawableRes id: Int): Uri = Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(context.packageName)
            .appendPath(context.resources.getResourceTypeName(id))
            .appendPath(context.resources.getResourceEntryName(id))
            .build()

        suspend fun searchWithTimeout(innerTube: InnerTube, query: String): List<Song> =
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { innerTube.searchSongs(query) }
            } ?: throw SearchTimeoutException()
    }
}

/** A search took longer than the car should wait; treated like a network failure. */
class SearchTimeoutException : IOException("Search timed out")

/** True if [packageName] is installed as part of the system image (also after a Play update). */
private fun isSystemApp(context: Context, packageName: String): Boolean = try {
    val flags = context.packageManager.getApplicationInfo(packageName, 0).flags
    flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
} catch (_: PackageManager.NameNotFoundException) {
    false
}
