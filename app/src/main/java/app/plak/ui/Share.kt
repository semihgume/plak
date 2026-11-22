package app.plak.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import app.plak.diagnostics.AppLog
import app.plak.innertube.ServiceLinks
import app.plak.innertube.Song

/**
 * What a share sends: [label] (title, and artist where there is one) as the subject, and as the
 * text the label followed by the [link] on its own line, so that receivers showing only the text
 * still name what it is. [ServiceLinks.find] reads the link back out of such a text.
 */
data class ShareContent(val label: String, val link: String) {
    val text: String get() = if (label.isBlank()) link else "$label\n$link"

    /** Each factory gives null when the id is not one a link can be built from. */
    companion object {
        fun song(song: Song): ShareContent? = build(label(song.title, song.artists)) { ServiceLinks.song(song.videoId) }

        /** [audioPlaylistId] (`AlbumPage.audioPlaylistId`) gives the service's own album link when known. */
        fun album(title: String, artists: String?, browseId: String, audioPlaylistId: String? = null): ShareContent? =
            build(label(title, artists)) { ServiceLinks.album(browseId, audioPlaylistId) }

        fun artist(name: String, channelId: String): ShareContent? = build(name.trim()) { ServiceLinks.artist(channelId) }

        fun playlist(title: String, playlistId: String): ShareContent? =
            build(title.trim()) { ServiceLinks.playlist(playlistId) }

        private fun build(label: String, link: () -> String): ShareContent? = try {
            ShareContent(label, link())
        } catch (_: IllegalArgumentException) {
            null
        }

        /** "Title – Artist", or the one that is not blank. */
        internal fun label(title: String, by: String?): String =
            listOfNotNull(title.trim().takeIf { it.isNotEmpty() }, by?.trim()?.takeIf { it.isNotEmpty() })
                .joinToString(" – ")
    }
}

/**
 * Opens the system share sheet with [content] as plain text. Build [content] with the
 * [ShareContent] factories (song, album, artist, playlist).
 */
fun shareLink(context: Context, content: ShareContent) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, content.text)
        if (content.label.isNotBlank()) {
            putExtra(Intent.EXTRA_SUBJECT, content.label)
            // The share sheet's preview title.
            putExtra(Intent.EXTRA_TITLE, content.label)
        }
    }
    val chooser = Intent.createChooser(send, null)
    if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(chooser)
    } catch (e: ActivityNotFoundException) {
        AppLog.w("share", "No share sheet: ${e.javaClass.simpleName}")
    }
}
