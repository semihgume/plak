@file:OptIn(UnstableApi::class)

package app.plak.playback

import android.app.PendingIntent
import androidx.annotation.OptIn
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.ui.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.Executor

/** Owns the player and the media session; Media3 provides the media notification. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var loudness: LoudnessController? = null
    private var network: NetworkMonitor? = null
    private var recovery: PlaybackRecovery? = null
    private var autoplay: Autoplay? = null
    private var playTracking: PlayTracking? = null
    private var persistence: QueuePersistence? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as PlakApp).container
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    YouTubeDataSource.Factory(container.innerTube, container.httpClient, container.resolvedStreams),
                ).setLoadErrorHandlingPolicy(RefusalAwareLoadErrorPolicy()),
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(PlaybackEventLogger())
        AppLog.i("service", "created")
        loudness = LoudnessController(player, container.resolvedStreams, container.settings.normalizeLoudness)
            .also { it.start() }
        // Queue keeping: recovery, autoplay, play tracking and persistence all listen to the
        // player; the network monitor starts last so its first callback finds them ready.
        val queueIdentity = QueueIdentity()
        val networkMonitor = NetworkMonitor(this)
        val playbackRecovery = PlaybackRecovery(this, player, queueIdentity, networkMonitor)
        playbackRecovery.start()
        val queueAutoplay = Autoplay(
            player, container.innerTube, container.settings.autoplay, queueIdentity, networkMonitor, playbackRecovery,
        )
        queueAutoplay.start()
        val tracking = PlayTracking(player) { container.songPlayedListener }
        tracking.start()
        val store = QueueStore(File(filesDir, "queue/queue.json")) { message, error -> AppLog.e("queue", message, error) }
        val queuePersistence = QueuePersistence(player, store)
        queuePersistence.start()
        networkMonitor.start()
        network = networkMonitor
        recovery = playbackRecovery
        autoplay = queueAutoplay
        playTracking = tracking
        persistence = queuePersistence
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(SessionCallback(queuePersistence, ContextCompat.getMainExecutor(this)))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        AppLog.i("service", "task removed (playWhenReady=${player?.playWhenReady}, items=${player?.mediaItemCount})")
        persistence?.saveNow("task removed")
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        AppLog.i("service", "destroyed")
        persistence?.release()
        persistence = null
        autoplay?.release()
        autoplay = null
        playTracking?.release()
        playTracking = null
        recovery?.release()
        recovery = null
        network?.stop()
        network = null
        loudness?.release()
        loudness = null
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private class SessionCallback(
        private val persistence: QueuePersistence,
        private val mainExecutor: Executor,
    ) : MediaSession.Callback {
        /**
         * Media items arriving from controllers may lack their URI (it is not always carried
         * across the session boundary); rebuild it from the media id, which is the video id.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { item ->
                if (item.localConfiguration != null) item
                else item.buildUpon().setUri(YouTubeDataSource.uriFor(item.mediaId)).build()
            }.toMutableList(),
        )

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
    }
}
