@file:OptIn(UnstableApi::class)

package app.plak.widget

import android.app.ForegroundServiceStartNotAllowedException
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Build
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaButtonReceiver
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import app.plak.innertube.thumbnailUrl
import app.plak.library.LibraryRepository
import app.plak.playback.SavedQueue
import app.plak.playback.toSongOrNull
import app.plak.ui.ArtworkSizes
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.toBitmap
import coil3.transform.RoundedCornersTransformation
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the home-screen widgets showing what plays and carries out their buttons.
 *
 * Where the state comes from:
 * - while the playback service runs, its player ([attachService]); every player event that can
 *   change the song or the play/pause icon redraws (only when the result differs);
 * - otherwise the current song of the saved queue: handed over by the stopping service
 *   ([detachService]), or read from [queueFile] when the process starts without the service;
 * - the liked state from the library, observed while a widget is placed.
 *
 * The texts and buttons are drawn at once; the artwork follows when Coil has it (from its disk
 * cache when offline). An image is kept with the address it was loaded for, so a late image of
 * the previous song is never drawn under the current one.
 *
 * Nothing is observed or drawn while no widget is placed: every entry point checks the placed
 * widget ids first. Main thread only.
 */
class WidgetUpdater(
    context: Context,
    private val library: () -> LibraryRepository,
    private val queueFile: File,
) {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val views = WidgetViews(this.context)
    private val component = ComponentName(this.context, PlakWidgetProvider::class.java)

    private var active = false

    /** The service's player and session while it runs. */
    private var player: Player? = null
    private var sessionToken: MediaSession.Token? = null

    /**
     * The service started with an empty player and has not put a queue in it yet (it restores
     * the saved queue in the background): until then the widget keeps the saved song instead of
     * flashing "Nothing playing".
     */
    private var awaitingQueue = false

    private var likesJob: Job? = null
    private var likedIds: Set<String>? = null

    /** Without the service: the saved current song, valid once [savedKnown]. */
    private var saved: Song? = null
    private var savedKnown = false
    private var savedLoad: Job? = null

    /** What the widgets show now; null forces the next draw. */
    private var shown: WidgetContent? = null
    private var shownArtwork: Bitmap? = null

    private class LoadedArtwork(val url: String, val bitmap: Bitmap?)

    private var artwork: LoadedArtwork? = null
    private var artworkUrl: String? = null
    private var artworkJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
                )
            ) {
                if (player.mediaItemCount > 0) awaitingQueue = false
                render(force = false)
            }
        }
    }

    // --- lifecycle ---

    /**
     * Redraws every widget from scratch (placed, resized, phone started, app updated). The job
     * completes once the widgets show the current state, the artwork included or given up on,
     * so a broadcast receiver can keep the process awake until then.
     */
    fun refresh(): Job {
        if (!updateActive()) return Job().apply { complete() }
        shown = null
        // A failed image gets another chance.
        if (artwork?.bitmap == null) artwork = null
        render(force = true)
        return scope.launch {
            savedLoad?.join()
            artworkJob?.let { job -> withTimeoutOrNull(ARTWORK_WAIT_MS) { job.join() } }
        }
    }

    /** The last widget was removed: stop following anything. */
    fun stop() {
        if (!active) return
        active = false
        player?.removeListener(playerListener)
        likesJob?.cancel()
        likesJob = null
        likedIds = null
        savedLoad?.cancel()
        saved = null
        savedKnown = false
        artworkJob?.cancel()
        artwork = null
        artworkUrl = null
        shown = null
        shownArtwork = null
        AppLog.i(TAG, "no widget placed any more")
    }

    /** The playback service started; [player] is its player, [token] its session. */
    fun attachService(player: Player, token: MediaSession.Token) {
        this.player = player
        sessionToken = token
        awaitingQueue = player.mediaItemCount == 0
        if (active) player.addListener(playerListener) else updateActive()
        render(force = false)
    }

    /** The playback service is stopping; the widget keeps its song with a play icon. */
    fun detachService() {
        val p = player ?: return
        if (active) {
            p.removeListener(playerListener)
            saved = p.currentMediaItem?.toSongOrNull()
            savedKnown = true
        }
        player = null
        sessionToken = null
        awaitingQueue = false
        render(force = false)
    }

    private fun updateActive(): Boolean {
        val placed = placedIds().isNotEmpty()
        if (placed && !active) start() else if (!placed && active) stop()
        return active
    }

    private fun start() {
        active = true
        player?.let { p ->
            p.addListener(playerListener)
            if (p.mediaItemCount > 0) awaitingQueue = false
        }
        likesJob = scope.launch {
            try {
                library().favoriteIds().collect {
                    likedIds = it
                    render(force = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "cannot watch liked songs; the widget's heart stays as it is", e)
            }
        }
        AppLog.i(TAG, "widget placed; following playback")
    }

    // --- buttons ---

    /**
     * Carries out a widget button. [shownVideoId] and [shownPause] are what the pressed widget
     * showed. The job completes when the press has been handled.
     */
    fun onButton(action: WidgetAction, shownVideoId: String?, shownPause: Boolean): Job {
        updateActive()
        val route = WidgetCommands.route(action, serviceRunning = sessionToken != null, shownPause = shownPause)
        AppLog.d(TAG, "widget ${action.name.lowercase()} pressed: ${route.name.lowercase()}")
        when (route) {
            WidgetCommands.Route.SESSION -> sendToSession(action)
            WidgetCommands.Route.START_WITH_PLAY_KEY -> startWithPlayKey()
            WidgetCommands.Route.LIBRARY -> return scope.launch { toggleLike(shownVideoId) }
            // A press that cannot act may come from an out-of-date widget (the process was
            // killed while playing): redraw it so it shows what is true now.
            WidgetCommands.Route.REFRESH, WidgetCommands.Route.IGNORE -> return refresh()
        }
        return Job().apply { complete() }
    }

    /** Through the session's platform controls, like the system media controls and Bluetooth. */
    private fun sendToSession(action: WidgetAction) {
        val token = sessionToken ?: return
        val controls = MediaController(context, token).transportControls
        when (action) {
            WidgetAction.PLAY_PAUSE ->
                if (player?.let { !Util.shouldShowPlayButton(it) } == true) controls.pause() else controls.play()
            WidgetAction.NEXT -> controls.skipToNext()
            WidgetAction.PREVIOUS -> controls.skipToPrevious()
            WidgetAction.LIKE -> Unit
        }
    }

    /**
     * A "play" key through Media3's media button receiver, the path a headset's play key takes
     * after the process died: it starts the service, which resumes the saved queue.
     */
    private fun startWithPlayKey() {
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setComponent(ComponentName(context, MediaButtonReceiver::class.java))
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        try {
            object : MediaButtonReceiver() {
                override fun onForegroundServiceStartNotAllowedException(
                    context: Context,
                    intent: Intent,
                    e: ForegroundServiceStartNotAllowedException,
                ) {
                    AppLog.w(TAG, "the system did not allow starting playback from the widget")
                }
            }.onReceive(context, intent)
        } catch (e: Exception) {
            AppLog.e(TAG, "could not start playback from the widget", e)
        }
    }

    private suspend fun toggleLike(shownVideoId: String?) {
        // The song the widget shows now; the saved queue is read here if not known yet.
        val song = when (val snapshot = snapshot()) {
            is PlaybackSnapshot.Live -> snapshot.current
            is PlaybackSnapshot.Saved -> snapshot.current
            null -> readSavedSong()
        }
        if (song == null || song.videoId != shownVideoId) {
            AppLog.i(TAG, "widget like ignored: the widget showed another song than the current one")
            render(force = true)
            return
        }
        try {
            val liked = library().toggleFavorite(song)
            AppLog.i(TAG, if (liked) "liked a song from the widget" else "unliked a song from the widget")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "could not change a like from the widget", e)
        }
    }

    // --- drawing ---

    private fun snapshot(): PlaybackSnapshot? {
        val p = player
        if (p != null) {
            val current = p.currentMediaItem?.toSongOrNull()
            if (current == null && awaitingQueue) {
                if (!savedKnown) {
                    loadSaved()
                    return null
                }
                return PlaybackSnapshot.Live(saved, showPause = false)
            }
            return PlaybackSnapshot.Live(current, !Util.shouldShowPlayButton(p))
        }
        if (!savedKnown) {
            loadSaved()
            return null
        }
        return PlaybackSnapshot.Saved(saved)
    }

    private fun loadSaved() {
        if (savedLoad?.isActive == true) return
        savedLoad = scope.launch {
            val song = readSavedSong()
            if (savedKnown || !active) return@launch
            saved = song
            savedKnown = true
            render(force = false)
        }
    }

    /** The saved queue's current song; never changes or deletes the file (the service owns it). */
    private suspend fun readSavedSong(): Song? = withContext(Dispatchers.IO) {
        try {
            if (!queueFile.exists()) return@withContext null
            val queue = SavedQueue.decode(queueFile.readText())
            queue.songs[queue.currentIndex].toSong()
        } catch (e: Exception) {
            AppLog.w(TAG, "widget could not read the saved queue (${e.javaClass.simpleName})")
            null
        }
    }

    private fun render(force: Boolean) {
        if (!active) return
        val snapshot = snapshot() ?: return
        val content = WidgetContent.of(snapshot, likedIds)
        val url = (content as? WidgetContent.NowPlaying)?.song?.thumbnailUrl
        val loaded = artwork?.takeIf { url != null && it.url == url }
        val bitmap = loaded?.bitmap
        if (!force && content == shown && bitmap === shownArtwork) return
        if (push(content, bitmap)) {
            shown = content
            shownArtwork = bitmap
        }
        when {
            url == null -> {
                artworkJob?.cancel()
                artworkUrl = null
            }
            loaded == null -> loadArtwork(url)
        }
    }

    private fun loadArtwork(url: String) {
        if (artworkUrl == url && artworkJob?.isActive == true) return
        artworkJob?.cancel()
        artworkUrl = url
        artworkJob = scope.launch {
            val bitmap = try {
                loadBitmap(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "widget artwork not loaded (${e.javaClass.simpleName})")
                null
            }
            if (artworkUrl != url) return@launch
            artwork = LoadedArtwork(url, bitmap)
            render(force = false)
        }
    }

    private suspend fun loadBitmap(url: String): Bitmap? {
        val px = WidgetArtwork.sizePx(context.resources.displayMetrics.density)
        val request = ImageRequest.Builder(context)
            // The size buckets the app's screens ask for, so the disk cache usually has it.
            .data(thumbnailUrl(url, ArtworkSizes.bucketFor(px)))
            .size(px)
            .transformations(RoundedCornersTransformation(px * CORNER_FRACTION))
            // Widget bitmaps are sent to the launcher; hardware bitmaps cannot be.
            .allowHardware(false)
            .build()
        val result = SingletonImageLoader.get(context).execute(request)
        return (result as? SuccessResult)?.image?.toBitmap()
    }

    /** Sends [content] to every placed widget; false if it could not. */
    private fun push(content: WidgetContent, artwork: Bitmap?): Boolean {
        val manager = manager() ?: return false
        return try {
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.updateAppWidget(ids, views.sized(content, artwork))
            } else {
                val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
                for (id in ids) {
                    val o = manager.getAppWidgetOptions(id)
                    val size = WidgetLayout.legacySize(
                        portrait,
                        minWidth = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
                        maxWidth = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
                        minHeight = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
                        maxHeight = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
                    )
                    manager.updateAppWidget(id, views.single(content, artwork, WidgetLayout.forSize(size.width, size.height)))
                }
            }
            AppLog.d(TAG, "widget updated (${describe(content)}${if (artwork != null) ", artwork" else ""})")
            true
        } catch (e: Exception) {
            AppLog.e(TAG, "widget update failed", e)
            false
        }
    }

    private fun describe(content: WidgetContent) = when (content) {
        WidgetContent.Empty -> "empty"
        is WidgetContent.NowPlaying -> if (content.showPause) "playing" else "paused"
    }

    private fun placedIds(): IntArray = try {
        manager()?.getAppWidgetIds(component) ?: IntArray(0)
    } catch (e: Exception) {
        AppLog.e(TAG, "cannot read the placed widgets", e)
        IntArray(0)
    }

    /** Null on devices without widget support. */
    private fun manager(): AppWidgetManager? = AppWidgetManager.getInstance(context)

    private companion object {
        const val TAG = "widget"

        /** How long a refresh keeps its receiver alive waiting for the artwork. */
        const val ARTWORK_WAIT_MS = 8_000L

        /** Corner radius of the artwork, as a share of its side. */
        const val CORNER_FRACTION = 0.08f
    }
}
