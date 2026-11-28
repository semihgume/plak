@file:OptIn(UnstableApi::class)

package app.plak

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import app.plak.artwork.ImageDownload
import app.plak.artwork.OfflineArtwork
import app.plak.artwork.OfflineArtworkInterceptor
import app.plak.catalog.SavedCopies
import app.plak.catalog.SavedCopyStore
import app.plak.diagnostics.AppLog
import app.plak.downloads.DownloadEngine
import app.plak.downloads.Downloads
import app.plak.innertube.InnerTube
import app.plak.library.LibraryBackup
import app.plak.library.LibraryRepository
import app.plak.library.ListeningStats
import app.plak.library.PlakDatabase
import app.plak.playback.EqualizerStore
import app.plak.playback.MeteredNetwork
import app.plak.playback.PlaybackSpeedStore
import app.plak.playback.PrefsSleepTimerStorage
import app.plak.playback.QueueStore
import app.plak.playback.ResolvedStreams
import app.plak.playback.SleepTimer
import app.plak.playback.SongPlayedListener
import app.plak.playback.YouTubeDataSource
import app.plak.playback.systemTimerClock
import app.plak.playback.cache.AudioCaches
import app.plak.releases.ArtistReleaseCache
import app.plak.search.PrefsSearchHistoryStorage
import app.plak.search.SearchHistory
import app.plak.settings.AppSettings
import app.plak.sorting.CollectionSortPrefs
import app.plak.sorting.CollectionSortStore
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.ListSortStore
import app.plak.ui.CATALOG_TAG
import app.plak.ui.DiscoveryCache
import app.plak.widget.WidgetUpdater
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import android.content.res.Configuration
import android.content.res.Resources
import android.os.SystemClock
import java.util.concurrent.TimeUnit

private val LANGUAGE = Regex("[a-z]{2,3}")
private val REGION = Regex("[A-Z]{2}")

/** Shared singletons for the whole app; no DI framework in M1. */
class AppContainer(context: Context) {
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Titles and labels from the service come in the app's language, and its results are ranked
     * for the phone's region; see [applyLocale].
     */
    val innerTube = InnerTube(
        httpClient,
        hl = requestLanguage(context.resources.configuration),
        gl = requestRegion(),
        events = AppLog,
    )

    /** The language and region requests are made in; set with [innerTube]'s. */
    private var requestLocale = requestLanguage(context.resources.configuration) to requestRegion()

    /**
     * Call when the configuration may have a new language: requests follow it from then on. It is
     * called on every configuration change and activity start, so the discovery pages are dropped
     * only when the language or region really changed (their titles follow it).
     */
    fun applyLocale(configuration: Configuration) {
        val locale = requestLanguage(configuration) to requestRegion()
        if (locale == requestLocale) return
        requestLocale = locale
        innerTube.setLocale(locale.first, locale.second)
        discoveryCache.clear()
    }

    /** The app's language: the one chosen in settings, else the phone's. */
    private fun requestLanguage(configuration: Configuration): String =
        configuration.locales[0].language.takeIf { it.matches(LANGUAGE) } ?: "en"

    /** The phone's region, whatever language the app is set to. */
    private fun requestRegion(): String =
        Resources.getSystem().configuration.locales[0].country.takeIf { it.matches(REGION) } ?: "US"

    /** The discovery pages for a while; cleared with the language, since their titles follow it. */
    val discoveryCache = DiscoveryCache(
        SystemClock::elapsedRealtime,
        onServed = { kind -> AppLog.d(CATALOG_TAG, "$kind page served from memory") },
    )

    val settings = AppSettings(context)

    /** Latest resolved stream per video; fed by the data source, read by playback and diagnostics. */
    val resolvedStreams = ResolvedStreams()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The playback cache and the download cache (in `files/audio/`), the player's data source
     * over them and the download engine's. Opened in the background at start.
     */
    /** Media3's own database (cache indexes, the download index); one per process. */
    private val media3Database = StandaloneDatabaseProvider(context)

    /** Whether the phone is on mobile data now, for the audio quality setting. */
    val meteredNetwork = MeteredNetwork(context)

    val audioCaches: AudioCaches = AudioCaches(
        rootDir = File(context.filesDir, "audio"),
        databaseProvider = media3Database,
        cacheLimitBytes = settings.cacheLimitBytes,
        networkSourceFactory = YouTubeDataSource.Factory(innerTube, httpClient, resolvedStreams),
        resolver = { videoId, quality, spec ->
            YouTubeDataSource.recordOf(YouTubeDataSource.resolveBlocking(innerTube, resolvedStreams, videoId, quality, spec))
        },
        audioQuality = settings.audioQuality,
        isMeteredNetwork = meteredNetwork::isMetered,
        scope = scope,
    ).also { it.start() }

    /** Local library database (`plak.db`); opened on first use. Other code goes through [library]. */
    internal val database: PlakDatabase by lazy { PlakDatabase.create(context) }

    val library: LibraryRepository by lazy { LibraryRepository(database) }

    val listeningStats: ListeningStats by lazy { ListeningStats(database) }

    val libraryBackup: LibraryBackup by lazy { LibraryBackup(database) }

    /**
     * The artwork of downloaded songs, kept in `files/artwork/`; the download engine says which.
     * Fetched under the same network requirement as the audio downloads.
     */
    val offlineArtwork: OfflineArtwork = OfflineArtwork(
        dir = File(context.filesDir, OfflineArtwork.DIR),
        scope = scope,
        mayFetch = {
            DownloadEngine.requirementsFor(settings.downloadOnWifiOnly.value).getNotMetRequirements(context) == 0
        },
        fetch = { url -> ImageDownload.fetch(httpClient, url) },
    ).also { it.start() }

    /**
     * The download engine: keeps pinned, pinned-playlist and (optionally) liked songs on the
     * phone. Created on the main thread; it reconciles with the library in the background.
     */
    val downloadEngine: DownloadEngine = DownloadEngine(
        context = context,
        library = library,
        settings = settings,
        caches = audioCaches,
        databaseProvider = media3Database,
        scope = scope,
        artwork = offlineArtwork,
    ).also { it.start() }

    /** Submitted searches, kept on the phone while the setting allows it. */
    val searchHistory = SearchHistory(PrefsSearchHistoryStorage(context), enabled = { settings.keepSearchHistory.value })
        .also { history ->
            // Turning the setting off deletes what was kept.
            scope.launch { settings.keepSearchHistory.collect { keep -> if (!keep) history.clear() } }
        }

    /** The order chosen for each list of the library; remembered on the phone. */
    val listSorts: ListSortPrefs = ListSortStore(context.getSharedPreferences(ListSortStore.FILE, Context.MODE_PRIVATE))

    /** The order chosen for the saved albums and the followed artists; same file as [listSorts]. */
    val collectionSorts: CollectionSortPrefs =
        CollectionSortStore(context.getSharedPreferences(ListSortStore.FILE, Context.MODE_PRIVATE))

    /** Which playlist each album or service playlist was saved as; on the phone only, not in the backup. */
    val savedCopies: SavedCopies =
        SavedCopyStore(context.getSharedPreferences(SavedCopyStore.FILE, Context.MODE_PRIVATE))

    /** Songs kept for offline play. */
    val downloads: Downloads get() = downloadEngine

    /** The home-screen widget's state and rendering; does nothing while no widget is placed. */
    val widget = WidgetUpdater(context, library = { library }, queueFile = QueueStore.fileIn(context.filesDir))

    /** Set from the player screen, carried out by the playback service; kept across restarts. */
    val sleepTimer = SleepTimer(PrefsSleepTimerStorage(context), systemTimerClock(context))

    /** The playback speed last chosen; the playback service starts every player at it. */
    val playbackSpeed = PlaybackSpeedStore(context)

    /** The equalizer's saved settings and what the phone's equalizer can do. */
    val equalizer = EqualizerStore(context)

    /** Followed artists' releases for the "new from your artists" page, kept in memory for a while. */
    val artistReleases = ArtistReleaseCache(innerTube, android.os.SystemClock::elapsedRealtime)

    /**
     * Told by the playback service once per playthrough that a song was really played (see
     * [SongPlayedListener]); adds it to the play history.
     */
    val songPlayedListener = SongPlayedListener { song ->
        scope.launch {
            try {
                library.recordPlay(song)
            } catch (e: Exception) {
                AppLog.e("library", "could not record the play of ${song.videoId}", e)
            }
        }
    }
}

class PlakApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        container = AppContainer(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        container.applyLocale(newConfig)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OfflineArtworkInterceptor { container.offlineArtwork })
                add(OkHttpNetworkFetcherFactory(callFactory = { container.httpClient }))
            }
            .build()
}
