package app.plak.innertube

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient

/** YouTube Music "radio": the queue of songs similar to a seed song, from the `next` endpoint. */
internal class RadioApi(
    private val httpClient: OkHttpClient,
    private val visitorData: VisitorData,
    private val hl: String,
    private val gl: String,
) {
    suspend fun radio(videoId: String): RadioPage = fetch(
        mapOf(
            "videoId" to JsonPrimitive(videoId),
            "playlistId" to JsonPrimitive("RDAMVM$videoId"),
        ),
    )

    suspend fun radioContinuation(continuation: String): RadioPage =
        fetch(mapOf("continuation" to JsonPrimitive(continuation)))

    private suspend fun fetch(body: Map<String, JsonElement>): RadioPage {
        val request = innerTubeRequest(
            profile = ClientProfile.WEB_REMIX,
            endpoint = "next",
            hl = hl,
            gl = gl,
            visitorData = visitorData.get(),
            body = JsonObject(body),
        )
        val text = httpClient.fetchText(request)
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: SerializationException) {
            throw ParseException("Radio response is not JSON: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw ParseException("Radio response is not a JSON object", e)
        }
        return RadioParser.parse(root)
    }
}
