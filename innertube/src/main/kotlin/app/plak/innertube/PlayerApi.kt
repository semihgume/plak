package app.plak.innertube

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient

/** The `player` endpoint, abstracted so the resolver can be tested without a network. */
interface PlayerApi {
    suspend fun player(videoId: String, profile: ClientProfile): PlayerResponse
}

internal class HttpPlayerApi(
    private val httpClient: OkHttpClient,
    private val visitorData: VisitorData,
    private val hl: String,
    private val gl: String,
) : PlayerApi {
    override suspend fun player(videoId: String, profile: ClientProfile): PlayerResponse {
        val request = innerTubeRequest(
            profile = profile,
            endpoint = "player",
            hl = hl,
            gl = gl,
            visitorData = visitorData.get(),
            body = JsonObject(
                mapOf(
                    "videoId" to JsonPrimitive(videoId),
                    "contentCheckOk" to JsonPrimitive(true),
                    "racyCheckOk" to JsonPrimitive(true),
                ),
            ),
        )
        val text = httpClient.fetchText(request)
        return try {
            json.decodeFromString(PlayerResponse.serializer(), text)
        } catch (e: SerializationException) {
            throw ParseException("Unexpected player response for ${profile.clientName}: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw ParseException("Unexpected player response for ${profile.clientName}: ${e.message}", e)
        }
    }
}
