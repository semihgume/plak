package app.plak.auto

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import app.plak.playback.QueuePersistence
import app.plak.playback.YouTubeDataSource
import app.plak.playback.toMediaItem
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/**
 * The media library session's callback: who may connect ([ControllerPolicy]), the browse tree
 * ([BrowseTree]), search (songs from [SongSearch], then albums, artists and playlists from
 * [CatalogSearch]), what a play request means ([PlayRequestResolver]), the like button and
 * playback resumption. Everything slow runs in [scope] off the main thread; every callback
 * returns a future that completes, with an error result rather than an exception where Media3
 * allows one.
 */
@UnstableApi
class LibrarySessionCallback(
    private val ownPackage: String,
    private val isSystemApp: (String) -> Boolean,
    private val tree: BrowseTree,
    private val resolver: PlayRequestResolver,
    private val search: SongSearch,
    private val catalogSearch: CatalogSearch,
    private val persistence: QueuePersistence,
    private val likeButton: LikeButton,
    private val messages: Messages,
    private val scope: CoroutineScope,
    private val mainExecutor: Executor,
) : MediaLibrarySession.Callback {

    /** Short, localized texts the car shows when a request fails. */
    class Messages(
        val noConnection: String,
        val libraryEmpty: String,
        val nothingHere: String,
        val failed: String,
        /** A list (a catalog folder) could not be loaded for another reason than the connection. */
        val loadFailed: String,
        val noResults: (String) -> String,
    )

    /** Root children the connected car can show; from its root hints. */
    private var rootChildrenLimit = BrowseTree.ROOT_CHILDREN

    // --- connection ---

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        val decision = ControllerPolicy.decide(controller.packageName, ownPackage, controller.isTrusted, isSystemApp)
        if (!decision.accepted) {
            AppLog.w(TAG, "rejected controller ${controller.packageName}: ${decision.reason}")
            return MediaSession.ConnectionResult.reject()
        }
        val line = "controller ${controller.packageName} connected (${decision.reason}" +
            (if (controller.isPackageNameVerified) "" else ", package name not verified") + ")"
        if (controller.packageName == ownPackage) AppLog.d(TAG, line) else AppLog.i(TAG, line)
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                    .add(LikeButton.COMMAND)
                    .build(),
            )
            .build()
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> =
        if (customCommand.customAction == LikeButton.COMMAND.customAction) likeButton.onCommand()
        else Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))

    // --- browsing ---

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        params?.extras?.getInt(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, 0)?.takeIf { it > 0 }?.let {
            rootChildrenLimit = it
        }
        AppLog.d(TAG, "library root requested by ${browser.packageName}")
        val rootParams = LibraryParams.Builder().setExtras(tree.root().mediaMetadata.extras ?: Bundle.EMPTY).build()
        return Futures.immediateFuture(LibraryResult.ofItem(tree.root(), rootParams))
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = libraryCall("item", mediaId) {
        tree.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError(SessionError.ERROR_BAD_VALUE, messages.nothingHere))
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = libraryCall("children", parentId) {
        val children = tree.children(parentId, page, pageSize, rootChildrenLimit)
        if (children == null) {
            AppLog.w(TAG, "children of an unknown folder requested by ${browser.packageName}")
            LibraryResult.ofError(SessionError(SessionError.ERROR_BAD_VALUE, messages.nothingHere))
        } else {
            LibraryResult.ofItemList(children, params)
        }
    }

    // --- search ---

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        val songs = search.start(query)
        // Started together with the songs; never fails, and waits for no kind longer than its timeout.
        val more = catalogSearch.start(query)
        scope.launch {
            // A failed search is announced too (with no items): the car then asks for the
            // results and gets the error from onGetSearchResult instead of waiting forever.
            val count = try {
                songs.await().size + more.await().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            }
            try {
                session.notifySearchResultChanged(browser, query, count, params)
            } catch (e: Exception) {
                AppLog.e(TAG, "could not announce search results", e)
            }
        }
        return Futures.immediateFuture(LibraryResult.ofVoid(params))
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.launchFuture {
        try {
            val songs = search.start(query)
            val more = catalogSearch.start(query)
            LibraryResult.ofItemList(tree.searchResults(songs.await(), more.await()).page(page, pageSize), params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "search failed for ${browser.packageName}: ${e.javaClass.simpleName}: ${e.message}")
            LibraryResult.ofError(SessionError(SessionError.ERROR_IO, messages.noConnection))
        }
    }

    // --- playing ---

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> {
        val requests = mediaItems.map { it.toRequest() }
        if (PlayRequestResolver.isPassThrough(requests)) {
            return Futures.immediateFuture(mediaItems.map { it.withUri() }.toMutableList())
        }
        return scope.launchFuture {
            val result = resolver.resolve(requests, C.INDEX_UNSET, C.TIME_UNSET, expand = false)
            toItems(mediaSession, controller, mediaItems, result, "add").mediaItems.toMutableList()
        }
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val requests = mediaItems.map { it.toRequest() }
        if (PlayRequestResolver.isPassThrough(requests)) {
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(mediaItems.map { it.withUri() }, startIndex, startPositionMs),
            )
        }
        return scope.launchFuture {
            val result = resolver.resolve(requests, startIndex, startPositionMs, expand = true)
            toItems(mediaSession, controller, mediaItems, result, "play")
        }
    }

    /**
     * A controller asked to play while the player has no queue (for example a headset or car
     * "play" after the process died, if the saved queue was not restored yet): resume the
     * saved queue. Media3 sets the items, prepares and plays when [isForPlayback] is true;
     * otherwise only the current song is wanted, as metadata.
     */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        AppLog.i("service", "playback resumption requested by ${controller.packageName} (for playback: $isForPlayback)")
        return Futures.transform(
            persistence.load(),
            { saved ->
                if (saved == null) {
                    AppLog.i("service", "nothing to resume")
                    throw IllegalStateException("No saved queue")
                }
                val songs = saved.toSongs()
                AppLog.i("service", "resuming ${songs.size} songs at #${saved.currentIndex}")
                if (isForPlayback) {
                    mediaSession.player.repeatMode = saved.repeatMode
                    MediaSession.MediaItemsWithStartPosition(
                        songs.map { it.toMediaItem() }, saved.currentIndex, saved.positionMs,
                    )
                } else {
                    MediaSession.MediaItemsWithStartPosition(
                        listOf(songs[saved.currentIndex].toMediaItem()), 0, saved.positionMs,
                    )
                }
            },
            mainExecutor,
        )
    }

    /** Builds the player items for [result], or reports the failure to [controller] and throws. */
    private fun toItems(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        requested: List<MediaItem>,
        result: PlayRequestResolver.Result,
        verb: String,
    ): MediaSession.MediaItemsWithStartPosition = when (result) {
        PlayRequestResolver.Result.PassThrough ->
            MediaSession.MediaItemsWithStartPosition(requested.map { it.withUri() }, C.INDEX_UNSET, C.TIME_UNSET)
        is PlayRequestResolver.Result.Items -> {
            AppLog.i(TAG, "$verb request from ${controller.packageName}: ${result.description}")
            result.repeatMode?.let { session.player.repeatMode = it }
            val items = result.entries.map { entry ->
                when (entry) {
                    is PlayRequestResolver.Entry.FromSong -> entry.song.toMediaItem()
                    is PlayRequestResolver.Entry.Original -> requested[entry.requestIndex].withUri()
                }
            }
            MediaSession.MediaItemsWithStartPosition(items, result.startIndex, result.startPositionMs)
        }
        is PlayRequestResolver.Result.Failed -> {
            val (code, message) = describe(result.reason)
            val detail = (result.reason as? PlayRequestResolver.Reason.Unexpected)?.error
            if (detail != null) AppLog.e(TAG, "$verb request from ${controller.packageName} failed", detail)
            else AppLog.w(TAG, "$verb request from ${controller.packageName} failed: ${reasonName(result.reason)}")
            try {
                session.sendError(controller, SessionError(code, message))
            } catch (e: Exception) {
                AppLog.e(TAG, "could not show the error to ${controller.packageName}", e)
            }
            throw PlayRequestFailedException(message)
        }
    }

    private fun describe(reason: PlayRequestResolver.Reason): Pair<Int, String> = when (reason) {
        PlayRequestResolver.Reason.Network -> SessionError.ERROR_IO to messages.noConnection
        is PlayRequestResolver.Reason.NoResults -> SessionError.ERROR_BAD_VALUE to messages.noResults(reason.query)
        PlayRequestResolver.Reason.LibraryEmpty -> SessionError.ERROR_INVALID_STATE to messages.libraryEmpty
        PlayRequestResolver.Reason.NothingHere -> SessionError.ERROR_BAD_VALUE to messages.nothingHere
        is PlayRequestResolver.Reason.Unexpected -> SessionError.ERROR_UNKNOWN to messages.failed
    }

    private fun reasonName(reason: PlayRequestResolver.Reason) = when (reason) {
        PlayRequestResolver.Reason.Network -> "no connection"
        is PlayRequestResolver.Reason.NoResults -> "no search results"
        PlayRequestResolver.Reason.LibraryEmpty -> "library empty"
        PlayRequestResolver.Reason.NothingHere -> "nothing to play there"
        is PlayRequestResolver.Reason.Unexpected -> "unexpected error"
    }

    /**
     * Runs a browse request for [id] in [scope]; any failure becomes an error result instead of a
     * failed future. A catalog folder that cannot be loaded says why in the car (no connection or
     * could not load) and is logged by kind only, without ids or titles.
     */
    private fun <T : Any> libraryCall(what: String, id: String, block: suspend () -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> =
        scope.launchFuture<LibraryResult<T>> {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val parsed = BrowseId.parse(id)
                if (parsed != null && parsed.isCatalog) {
                    AppLog.w(TAG, "catalog $what request failed (${parsed.kind}): ${e.javaClass.simpleName}")
                    when (LoadFailure.of(e)) {
                        LoadFailure.NO_CONNECTION -> LibraryResult.ofError<T>(SessionError(SessionError.ERROR_IO, messages.noConnection))
                        LoadFailure.FAILED -> LibraryResult.ofError<T>(SessionError(SessionError.ERROR_UNKNOWN, messages.loadFailed))
                    }
                } else {
                    AppLog.e(TAG, "library $what request failed", e)
                    LibraryResult.ofError<T>(SessionError(SessionError.ERROR_UNKNOWN, messages.failed))
                }
            }
        }

    private fun MediaItem.toRequest() = PlayRequest(
        mediaId = mediaId,
        searchQuery = requestMetadata.searchQuery,
        hasUri = localConfiguration != null,
    )

    /**
     * Media items arriving from controllers may lack their URI (it is not always carried
     * across the session boundary); rebuild it from the media id, which is the video id.
     */
    private fun MediaItem.withUri(): MediaItem =
        if (localConfiguration != null) this else buildUpon().setUri(YouTubeDataSource.uriFor(mediaId)).build()

    /**
     * Song search with a shared result per query for a few minutes: the car's search, the
     * result list and a voice request for the same words all use one network request.
     */
    class SongSearch(
        private val scope: CoroutineScope,
        private val clock: () -> Long,
        private val searchSongs: suspend (String) -> List<Song>,
    ) {
        private class Entry(val results: Deferred<List<Song>>, val startedAt: Long)

        private val entries = LinkedHashMap<String, Entry>()

        /** Must be called on the thread [scope] runs on (the main thread). */
        fun start(query: String): Deferred<List<Song>> {
            val key = query.trim()
            val now = clock()
            entries.entries.removeAll { (_, e) -> now - e.startedAt > MAX_AGE_MS }
            entries[key]?.let { return it.results }
            lateinit var entry: Entry
            val results = scope.async(start = CoroutineStart.LAZY) {
                try {
                    searchSongs(key)
                } catch (e: Throwable) {
                    // Failures are not kept: the next request for these words tries again.
                    if (entries[key] === entry) entries.remove(key)
                    throw e
                }
            }
            entry = Entry(results, now)
            entries[key] = entry
            results.start()
            while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
            return results
        }

        suspend fun search(query: String): List<Song> = start(query).await()

        private companion object {
            const val MAX_AGE_MS = 5 * 60_000L
            const val MAX_ENTRIES = 8
        }
    }

    private companion object {
        const val TAG = "auto"
    }
}

/** A play request from a controller could not be carried out; the controller was told why. */
class PlayRequestFailedException(message: String) : Exception(message)
