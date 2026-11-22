package app.plak.innertube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

private val JSON_MEDIA_TYPE = "application/json".toMediaType()

/** Suspends until the call completes; cancelling the coroutine cancels the call. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }
    })
}

/**
 * Executes [request] and returns the body as text, mapping failures to [NetworkException].
 * [Call.await] resumes on the caller's dispatcher and reading the body blocks until all of it has
 * arrived (catalog pages can be megabytes), so the whole exchange runs on [Dispatchers.IO]; a
 * caller on the main thread is never held up by it.
 */
internal suspend fun OkHttpClient.fetchText(request: Request): String = withContext(Dispatchers.IO) {
    val response = try {
        newCall(request).await()
    } catch (e: IOException) {
        throw NetworkException("${request.method} ${request.url.host}${request.url.encodedPath} failed: ${e.message}", e)
    }
    response.use {
        val body = try {
            it.body.string()
        } catch (e: IOException) {
            throw NetworkException("Reading response from ${request.url.host} failed: ${e.message}", e)
        }
        if (!it.isSuccessful) {
            throw NetworkException(
                "HTTP ${it.code} from ${request.url.host}${request.url.encodedPath}",
                httpCode = it.code,
            )
        }
        body
    }
}

/** Builds the `context` object and headers of an InnerTube POST for [profile]. */
internal fun innerTubeRequest(
    profile: ClientProfile,
    endpoint: String,
    hl: String,
    gl: String,
    visitorData: String?,
    body: JsonObject,
): Request {
    val context = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", profile.clientName)
            put("clientVersion", profile.clientVersion)
            put("hl", hl)
            put("gl", gl)
            profile.osName?.let { put("osName", it) }
            profile.osVersion?.let { put("osVersion", it) }
            profile.deviceMake?.let { put("deviceMake", it) }
            profile.deviceModel?.let { put("deviceModel", it) }
            profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
            visitorData?.let { put("visitorData", it) }
        })
    }
    val full = JsonObject(mapOf("context" to context) + body)
    return Request.Builder()
        .url("https://${profile.host}/youtubei/v1/$endpoint?prettyPrint=false")
        .header("User-Agent", profile.userAgent)
        .header("X-YouTube-Client-Name", profile.clientId)
        .header("X-YouTube-Client-Version", profile.clientVersion)
        .header("Origin", "https://${profile.host}")
        .apply { visitorData?.let { header("X-Goog-Visitor-Id", it) } }
        .post(full.toString().toRequestBody(JSON_MEDIA_TYPE))
        .build()
}
