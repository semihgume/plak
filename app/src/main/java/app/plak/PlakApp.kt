@file:OptIn(UnstableApi::class)

package app.plak

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import app.plak.diagnostics.AppLog
import app.plak.downloads.DownloadEngine
import app.plak.downloads.Downloads
import app.plak.innertube.InnerTube
import app.plak.library.LibraryBackup
import app.plak.library.LibraryRepository
import app.plak.library.PlakDatabase
import app.plak.playback.ResolvedStreams
import app.plak.playback.SongPlayedListener
import app.plak.playback.YouTubeDataSource
import app.plak.playback.cache.AudioCaches
import app.plak.search.PrefsSearchHistoryStorage
import app.plak.search.SearchHistory
import app.plak.settings.AppSettings
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.ListSortStore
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
import java.util.Locale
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
     * Titles and labels from the service come in the phone's language and its results are
     * ranked for the phone's region, as they are read when the app starts.
     */
    val innerTube = Locale.getDefault().let { locale ->
        InnerTube(
            httpClient,
            hl = locale.language.takeIf { it.matches(LANGUAGE) } ?: "en",
            gl = locale.country.takeIf { it.matches(REGION) } ?: "US",
            events = AppLog,
        )
    }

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

    val audioCaches: AudioCaches = AudioCaches(
        rootDir = File(context.filesDir, "audio"),
        databaseProvider = media3Database,
        cacheLimitBytes = settings.cacheLimitBytes,
        networkSourceFactory = YouTubeDataSource.Factory(innerTube, httpClient, resolvedStreams),
        resolver = { videoId, spec ->
            YouTubeDataSource.recordOf(YouTubeDataSource.resolveBlocking(innerTube, resolvedStreams, videoId, spec))
        },
        scope = scope,
    ).also { it.start() }

    /** Local library database (`plak.db`); opened on first use. Other code goes through [library]. */
    internal val database: PlakDatabase by lazy { PlakDatabase.create(context) }

    val library: LibraryRepository by lazy { LibraryRepository(database) }

    val libraryBackup: LibraryBackup by lazy { LibraryBackup(database) }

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
    ).also { it.start() }

    /** Submitted searches, kept on the phone while the setting allows it. */
    val searchHistory = SearchHistory(PrefsSearchHistoryStorage(context), enabled = { settings.keepSearchHistory.value })
        .also { history ->
            // Turning the setting off deletes what was kept.
            scope.launch { settings.keepSearchHistory.collect { keep -> if (!keep) history.clear() } }
        }

    /** The order chosen for each list of the library; remembered on the phone. */
    val listSorts: ListSortPrefs = ListSortStore(context.getSharedPreferences(ListSortStore.FILE, Context.MODE_PRIVATE))

    /** Songs kept for offline play. */
    val downloads: Downloads get() = downloadEngine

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

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.httpClient })) }
            .build()
}
