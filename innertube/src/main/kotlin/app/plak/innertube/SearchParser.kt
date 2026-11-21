package app.plak.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Turns a YouTube Music search response into [Song]s by walking the JSON tree. There are
 * deliberately no typed models: the surrounding renderer structure changes often, the list
 * item renderer itself much less.
 *
 * Shape of one item (as of 2026-11), second flex column runs:
 * `Artist[UC…]`, `", "`, `Artist[UC…]`, `" • "`, `Album[MPREb…]`, `" • "`, `"6:10"`.
 */
object SearchParser {
    private val DURATION = Regex("""^\d+(:\d\d)+$""")

    fun parse(root: JsonObject): List<Song> =
        findAll(root, "musicResponsiveListItemRenderer")
            .mapNotNull { (it as? JsonObject)?.let(::parseItem) }

    internal fun parseItem(item: JsonObject): Song? {
        val videoId = item.obj("playlistItemData")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: return null
        val columns = item.arr("flexColumns")?.map { col ->
            (col as? JsonObject)?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")?.arr("runs")?.mapNotNull { it as? JsonObject }
                .orEmpty()
        }.orEmpty()

        val title = columns.getOrNull(0)?.firstOrNull()?.str("text")?.takeIf { it.isNotBlank() }
            ?: return null
        val details = columns.getOrNull(1).orEmpty()

        val artists = details.filter { it.browseId()?.startsWith("UC") == true }
            .mapNotNull { it.str("text") }
            .joinToString(", ")
            .ifBlank { details.firstOrNull()?.str("text").orEmpty() }
        val albumRun = details.firstOrNull { it.browseId()?.startsWith("MPREb") == true }
        val artistId = details.firstOrNull { it.pageType() == "MUSIC_PAGE_TYPE_ARTIST" }?.browseId()

        val fixedRuns = item.arr("fixedColumns")?.flatMap { col ->
            (col as? JsonObject)?.obj("musicResponsiveListItemFixedColumnRenderer")
                ?.obj("text")?.arr("runs")?.mapNotNull { it as? JsonObject }
                .orEmpty()
        }.orEmpty()
        val duration = (details + fixedRuns).mapNotNull { it.str("text")?.trim() }
            .firstOrNull { DURATION.matches(it) }

        val thumbnail = item.obj("thumbnail")?.obj("musicThumbnailRenderer")?.obj("thumbnail")
            ?.arr("thumbnails")?.mapNotNull { it as? JsonObject }
            ?.maxByOrNull { (it.int("width") ?: 0).toLong() * (it.int("height") ?: 0) }
            ?.str("url")

        return Song(
            videoId = videoId,
            title = title,
            artists = artists,
            album = albumRun?.str("text"),
            durationText = duration,
            thumbnailUrl = thumbnail,
            artistId = artistId,
            albumId = albumRun?.browseId(),
        )
    }

    private fun JsonObject.browseId(): String? =
        obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")

    private fun JsonObject.pageType(): String? =
        obj("navigationEndpoint")?.obj("browseEndpoint")?.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

    private fun findAll(node: JsonElement, key: String, out: MutableList<JsonElement> = mutableListOf()): List<JsonElement> {
        when (node) {
            is JsonObject -> node.forEach { (k, v) ->
                if (k == key) out += v else findAll(v, key, out)
            }
            is JsonArray -> node.forEach { findAll(it, key, out) }
            else -> Unit
        }
        return out
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
}
