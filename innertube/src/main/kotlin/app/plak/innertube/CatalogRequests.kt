package app.plak.innertube

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient

/**
 * The HTTP side of the catalog: `search`, `music/get_search_suggestions` and `browse` with the
 * WEB_REMIX identity and an anonymous visitor id. Returns the raw response for [CatalogParser].
 * Continuations of every kind go to the endpoint that issued them as `{"continuation": token}`.
 */
internal class CatalogRequests(
    private val httpClient: OkHttpClient,
    private val visitorData: VisitorData,
    private val hl: String,
    private val gl: String,
) {
    suspend fun search(query: String, filter: SearchFilter): JsonObject =
        post("search", mapOf("query" to JsonPrimitive(query), "params" to JsonPrimitive(filterParams(filter))))

    suspend fun searchContinuation(continuation: String): JsonObject =
        post("search", mapOf("continuation" to JsonPrimitive(continuation)))

    suspend fun searchSuggestions(input: String): JsonObject =
        post("music/get_search_suggestions", mapOf("input" to JsonPrimitive(input)))

    suspend fun browse(browseId: String, params: String? = null): JsonObject =
        post(
            "browse",
            buildMap {
                put("browseId", JsonPrimitive(browseId))
                // Sent exactly as the service handed it out, percent-encoding included.
                params?.let { put("params", JsonPrimitive(it)) }
            },
        )

    suspend fun browseContinuation(continuation: String): JsonObject =
        post("browse", mapOf("continuation" to JsonPrimitive(continuation)))

    private suspend fun post(endpoint: String, body: Map<String, JsonElement>): JsonObject {
        val request = innerTubeRequest(
            profile = ClientProfile.WEB_REMIX,
            endpoint = endpoint,
            hl = hl,
            gl = gl,
            visitorData = visitorData.get(),
            body = JsonObject(body),
        )
        val text = httpClient.fetchText(request)
        return try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: SerializationException) {
            throw ParseException("Response of $endpoint is not JSON: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw ParseException("Response of $endpoint is not a JSON object", e)
        }
    }

    companion object {
        /** `params` of the search filter chips, as the chips carried them on 2026-11-21. */
        fun filterParams(filter: SearchFilter): String = when (filter) {
            SearchFilter.SONGS -> "EgWKAQIIAWoMEA4QChADEAQQCRAF"
            SearchFilter.ALBUMS -> "EgWKAQIYAWoMEA4QChADEAQQCRAF"
            SearchFilter.ARTISTS -> "EgWKAQIgAWoMEA4QChADEAQQCRAF"
            SearchFilter.COMMUNITY_PLAYLISTS -> "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU%3D"
            SearchFilter.FEATURED_PLAYLISTS -> "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU%3D"
        }
    }
}
