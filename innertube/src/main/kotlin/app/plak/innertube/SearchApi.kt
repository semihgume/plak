package app.plak.innertube

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient

/** YouTube Music search, restricted to the "Songs" tab. */
internal class SearchApi(
    private val httpClient: OkHttpClient,
    private val visitorData: VisitorData,
    private val hl: String,
    private val gl: String,
) {
    suspend fun searchSongs(query: String): List<Song> {
        val request = innerTubeRequest(
            profile = ClientProfile.WEB_REMIX,
            endpoint = "search",
            hl = hl,
            gl = gl,
            visitorData = visitorData.get(),
            body = JsonObject(
                mapOf(
                    "query" to JsonPrimitive(query),
                    "params" to JsonPrimitive(SONGS_FILTER),
                ),
            ),
        )
        val text = httpClient.fetchText(request)
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: SerializationException) {
            throw ParseException("Search response is not JSON: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw ParseException("Search response is not a JSON object", e)
        }
        return SearchParser.parse(root)
    }

    companion object {
        /** `params` value selecting the "Songs" filter of YouTube Music search. */
        const val SONGS_FILTER = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
    }
}
