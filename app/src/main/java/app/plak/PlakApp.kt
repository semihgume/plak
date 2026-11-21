package app.plak

import android.app.Application
import android.content.Context
import app.plak.diagnostics.AppLog
import app.plak.innertube.InnerTube
import app.plak.library.LibraryBackup
import app.plak.library.LibraryRepository
import app.plak.library.PlakDatabase
import app.plak.playback.ResolvedStreams
import app.plak.settings.AppSettings
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Shared singletons for the whole app; no DI framework in M1. */
class AppContainer(context: Context) {
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val innerTube = InnerTube(httpClient, events = AppLog)

    val settings = AppSettings(context)

    /** Latest resolved stream per video; fed by the data source, read by playback and diagnostics. */
    val resolvedStreams = ResolvedStreams()

    /** Local library database (`plak.db`); opened on first use. Other code goes through [library]. */
    internal val database: PlakDatabase by lazy { PlakDatabase.create(context) }

    val library: LibraryRepository by lazy { LibraryRepository(database) }

    val libraryBackup: LibraryBackup by lazy { LibraryBackup(database) }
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
