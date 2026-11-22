package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.innertube.CatalogApi
import app.plak.innertube.NetworkException
import app.plak.innertube.ServiceLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** What opening a link comes to; the UI carries it out. */
sealed interface LinkTarget {
    /** Open the catalog page [route] ([AlbumRoute], [ArtistRoute] or [CatalogPlaylistRoute]). */
    data class Open(val route: Any) : LinkTarget

    /** Play the song [videoId] with its radio (`PlaylistQueueViewModel.playSongLink`). */
    data class PlaySong(val videoId: String) : LinkTarget

    /** The link could not be opened; [network] when the service could not be reached. */
    data class Failed(val network: Boolean) : LinkTarget
}

/**
 * Where [link] leads without asking the service, or null when it needs a request first: an
 * album's audio playlist (`OLAK5uy_…`, what the service's "share album" gives) is opened as its
 * album page, whose id only the playlist's songs carry.
 */
fun directTarget(link: ServiceLink): LinkTarget? = when (link) {
    is ServiceLink.SongLink -> LinkTarget.PlaySong(link.videoId)
    is ServiceLink.AlbumLink -> LinkTarget.Open(AlbumRoute(link.browseId))
    is ServiceLink.ArtistLink -> LinkTarget.Open(ArtistRoute(link.channelId))
    is ServiceLink.PlaylistLink -> if (link.isAlbumAudio) null else LinkTarget.Open(CatalogPlaylistRoute(link.playlistId))
}

/**
 * Turns a link (shared to the app or typed in search) into a [LinkTarget], one link at a time:
 * a newer link replaces one still being looked up. Scoped to the activity, so a lookup survives
 * a rotation and its result is delivered once.
 */
class OpenLinkViewModel(
    private val catalog: CatalogApi,
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {
    private var pending: Job? = null
    private val _targets = Channel<LinkTarget>(Channel.BUFFERED)
    val targets: Flow<LinkTarget> = _targets.receiveAsFlow()

    fun open(link: ServiceLink) {
        pending?.cancel()
        pending = viewModelScope.launch {
            _targets.send(directTarget(link) ?: albumOfAudioPlaylist((link as ServiceLink.PlaylistLink).playlistId))
        }
    }

    /** The album page of the audio playlist [playlistId]; its playlist page when no song names the album. */
    private suspend fun albumOfAudioPlaylist(playlistId: String): LinkTarget {
        val page = try {
            catalog.playlist(playlistId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "Album link: loading its audio playlist failed: ${e.javaClass.simpleName}")
            return LinkTarget.Failed(network = e is NetworkException)
        }
        val albumId = page.songs.firstNotNullOfOrNull { it.albumId }
        if (albumId == null) AppLog.i(TAG, "Album link: no song names the album; opening the playlist")
        return LinkTarget.Open(albumId?.let(::AlbumRoute) ?: CatalogPlaylistRoute(playlistId))
    }

    companion object {
        private const val TAG = "links"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                OpenLinkViewModel(app.container.innerTube)
            }
        }
    }
}
