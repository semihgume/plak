package app.plak.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Turns a `next` (radio) response into a [RadioPage]. The first page keeps its panel under
 * `contents…musicQueueRenderer…playlistPanelRenderer`, continuation pages under
 * `continuationContents.playlistPanelContinuation`; both hold the same `contents` and
 * `continuations` fields. Items that are not a `playlistPanelVideoRenderer` are skipped.
 */
object RadioParser {
    fun parse(root: JsonObject): RadioPage {
        val panel = findPanel(root) ?: throw ParseException("Radio response has no playlist panel")
        val songs = panel.arr("contents").orEmpty()
            .mapNotNull { (it as? JsonObject)?.obj("playlistPanelVideoRenderer")?.let(::parseItem) }
        // An exhausted radio still carries a token, but following it would only loop.
        val continuation = if (songs.isEmpty()) null else {
            panel.arr("continuations")?.firstNotNullOfOrNull {
                (it as? JsonObject)?.obj("nextRadioContinuationData")?.str("continuation")
            }?.takeIf { it.isNotBlank() }
        }
        return RadioPage(songs, continuation)
    }

    private fun findPanel(root: JsonObject): JsonObject? =
        root.obj("continuationContents")?.obj("playlistPanelContinuation")
            ?: root.obj("contents")?.obj("singleColumnMusicWatchNextResultsRenderer")
                ?.obj("tabbedRenderer")?.obj("watchNextTabbedResultsRenderer")
                ?.arr("tabs")?.firstOrNull()?.let { it as? JsonObject }
                ?.obj("tabRenderer")?.obj("content")?.obj("musicQueueRenderer")
                ?.obj("content")?.obj("playlistPanelRenderer")

    internal fun parseItem(item: JsonObject): Song? {
        val videoId = item.str("videoId")?.takeIf { it.isNotBlank() } ?: return null
        val title = item.obj("title").runsText()?.takeIf { it.isNotBlank() } ?: return null
        val artists = item.obj("shortBylineText").runsText()?.trim().orEmpty()
        val bylineRuns = item.obj("longBylineText")?.arr("runs")?.mapNotNull { it as? JsonObject }.orEmpty()
        val albumRun = bylineRuns.firstOrNull(CatalogItemParser::isAlbumRun)
        val album = albumRun?.str("text")
        val albumId = albumRun?.browseEndpoint()?.str("browseId")?.takeIf { it.isNotBlank() }
        val artistId = bylineRuns.firstOrNull(CatalogItemParser::isArtistRun)
            ?.browseEndpoint()?.str("browseId")?.takeIf { it.isNotBlank() }
        val duration = item.obj("lengthText")?.arr("runs")?.firstOrNull()
            ?.let { it as? JsonObject }?.str("text")
        val thumbnail = item.obj("thumbnail")?.arr("thumbnails")?.mapNotNull { it as? JsonObject }
            ?.maxByOrNull { it.int("width") ?: 0 }?.str("url")
        return Song(
            videoId = videoId,
            title = title,
            artists = artists,
            album = album,
            durationText = duration,
            thumbnailUrl = thumbnail,
            artistId = artistId,
            albumId = albumId,
        )
    }

    private fun JsonObject.browseEndpoint(): JsonObject? = obj("navigationEndpoint")?.obj("browseEndpoint")

    private fun JsonObject?.runsText(): String? =
        this?.arr("runs")?.mapNotNull { (it as? JsonObject)?.str("text") }?.joinToString("")

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
}
