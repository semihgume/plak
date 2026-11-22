@file:OptIn(UnstableApi::class)

package app.plak.playback

import android.app.PendingIntent
import androidx.annotation.OptIn
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import app.plak.PlakApp
import app.plak.artwork.OfflineBitmapLoader
import app.plak.auto.AutoSupport
import app.plak.diagnostics.AppLog
import app.plak.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Owns the player and the media library session; Media3 provides the media notification. The
 * library side (browse tree, search, voice requests, who may connect: Android Auto and other
 * controllers) lives in [AutoSupport].
 */
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var auto: AutoSupport? = null
    private var loudness: LoudnessController? = null
    private var network: NetworkMonitor? = null
    private var recovery: PlaybackRecovery? = null
    private var autoplay: Autoplay? = null
    private var playTracking: PlayTracking? = null
    private var persistence: QueuePersistence? = null
    private var sleepTimer: SleepTimerDriver? = null
    private var equalizer: EqualizerController? = null
    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        val container = (application as PlakApp).container
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                // Download cache, then playback cache, then the network (see AudioCaches).
                DefaultMediaSourceFactory(container.audioCaches.playerDataSourceFactory)
                    .setLoadErrorHandlingPolicy(RefusalAwareLoadErrorPolicy()),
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
        // The speed chosen last time, kept until it is changed (see PlaybackSpeed).
        player.setPlaybackSpeed(container.playbackSpeed.speed)
        player.addListener(object : Player.Listener {
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                container.playbackSpeed.save(playbackParameters.speed)
            }
        })
        AppLog.i("service", "created")
        // The loudness gain and the sleep timer's fade each set their own factor of the volume.
        val volume = PlayerVolume { value -> if (player.volume != value) player.volume = value }
        loudness = LoudnessController(
            player, container.resolvedStreams, container.audioCaches.cachedLoudness, container.settings.normalizeLoudness,
            volume,
        ).also { it.start() }
        sleepTimer = SleepTimerDriver(player, container.sleepTimer, volume).also { it.start() }
        equalizer = EqualizerController(player, container.equalizer).also { it.start() }
        scope.launch { container.settings.skipSilence.collect { player.skipSilenceEnabled = it } }
        // Queue keeping: recovery, autoplay, play tracking and persistence all listen to the
        // player; the network monitor starts last so its first callback finds them ready.
        val queueIdentity = QueueIdentity()
        val networkMonitor = NetworkMonitor(this)
        val playbackRecovery = PlaybackRecovery(
            this, player, queueIdentity, networkMonitor, container.audioCaches::isAvailableOffline,
        )
        playbackRecovery.start()
        val queueAutoplay = Autoplay(
            player, container.innerTube, container.settings.autoplay, queueIdentity, networkMonitor, playbackRecovery,
            downloadedSongs = { container.downloads.getDownloadedSongs() },
        )
        queueAutoplay.start()
        val tracking = PlayTracking(player) { container.songPlayedListener }
        tracking.start()
        val store = QueueStore(QueueStore.fileIn(filesDir)) { message, error -> AppLog.e("queue", message, error) }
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
        val autoSupport = AutoSupport(this, container, player, queuePersistence)
        auto = autoSupport
        session = MediaLibrarySession.Builder(this, autoSupport.player, autoSupport.callback)
            .setSessionActivity(openApp)
            // Downloaded songs' covers come from the phone (notification, lock screen, car).
            .setBitmapLoader(OfflineBitmapLoader(this, container.offlineArtwork))
            .build()
            .also { autoSupport.attach(it) }
        // The home-screen widget follows this player while the service runs (no-op without a widget).
        container.widget.attachService(player, session!!.platformToken)
    }

    /** Every controller gets the session; [AutoSupport] decides in `onConnect` who is accepted. */
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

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
        (application as PlakApp).container.widget.detachService()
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
        scope.cancel()
        sleepTimer?.release()
        sleepTimer = null
        equalizer?.release()
        equalizer = null
        loudness?.release()
        loudness = null
        auto?.release()
        auto = null
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
