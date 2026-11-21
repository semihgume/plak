package app.plak.innertube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlin.coroutines.CoroutineContext

/**
 * Picks a directly fetchable audio file for a video by asking the playback profiles in
 * order, and caches the result until shortly before the URL expires.
 *
 * Concurrent [resolve] calls for the same video (and the same exclusions) share one
 * resolution. The resolution runs in the resolver's own scope, so a cancelled caller does
 * not abort it for the others.
 */
class StreamResolver(
    private val playerApi: PlayerApi,
    private val verifier: StreamVerifier,
    private val profiles: List<ClientProfile> = ClientProfile.PLAYBACK,
    private val clock: () -> Long = System::currentTimeMillis,
    workContext: CoroutineContext = Dispatchers.IO,
    private val events: EventSink = EventSink.NONE,
) {
    private val scope = CoroutineScope(SupervisorJob() + workContext)
    private val lock = Any()
    private val cache = HashMap<String, AudioStream>()
    private val inFlight = HashMap<Pair<String, Set<String>>, Deferred<AudioStream>>()

    suspend fun resolve(videoId: String, exclude: Set<String> = emptySet()): AudioStream {
        var hit: AudioStream? = null
        val pending = synchronized(lock) {
            cache[videoId]?.let { cached ->
                if (!isFresh(cached)) cache.remove(videoId)
                else if (cached.clientName !in exclude) hit = cached
            }
            if (hit != null) return@synchronized null
            val key = videoId to exclude
            inFlight[key] ?: scope.async(start = CoroutineStart.LAZY) { resolveNow(videoId, exclude) }
                .also { job ->
                    inFlight[key] = job
                    job.invokeOnCompletion {
                        synchronized(lock) { if (inFlight[key] === job) inFlight.remove(key) }
                    }
                    job.start()
                }
        }
        hit?.let {
            events.log(
                LogLevel.DEBUG, TAG,
                "$videoId: cache hit (${it.clientName}, itag ${it.itag}, expires in " +
                    "${(it.expiresAtEpochMs - clock()) / 60_000} min)",
            )
            return it
        }
        return pending!!.await()
    }

    fun invalidate(videoId: String) {
        val removed = synchronized(lock) { cache.remove(videoId) }
        events.log(LogLevel.INFO, TAG, "$videoId: invalidated" + if (removed == null) " (was not cached)" else "")
    }

    private fun isFresh(stream: AudioStream): Boolean =
        clock() < stream.expiresAtEpochMs - EXPIRY_MARGIN_MS

    private suspend fun resolveNow(videoId: String, exclude: Set<String>): AudioStream {
        val attempts = mutableListOf<NoStreamException.Attempt>()
        val failures = mutableListOf<Exception>()
        for (profile in profiles) {
            if (profile.clientName in exclude) continue
            val started = System.nanoTime()
            try {
                val stream = tryProfile(videoId, profile)
                synchronized(lock) { cache[videoId] = stream }
                events.log(LogLevel.INFO, TAG, describeSuccess(profile, stream, elapsedMs(started)))
                return stream
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                events.log(LogLevel.WARN, TAG, describeFailure(videoId, profile, e, elapsedMs(started)))
                attempts += NoStreamException.Attempt(profile.clientName, e.message ?: e.javaClass.simpleName)
                failures += e
            }
        }
        val first = failures.firstOrNull()
        val error: Exception = when {
            first == null -> NoStreamException(emptyList())
            failures.all { it is UnplayableException } -> first
            failures.all { it is NetworkException } -> first
            else -> NoStreamException(attempts)
        }
        failures.filter { it !== error }.forEach(error::addSuppressed)
        events.log(LogLevel.ERROR, TAG, "$videoId: no stream (${attempts.size} attempts): ${describe(error)}")
        throw error
    }

    private suspend fun tryProfile(videoId: String, profile: ClientProfile): AudioStream {
        val response = playerApi.player(videoId, profile)
        val status = response.playabilityStatus?.status
        if (status != "OK") {
            throw UnplayableException(status ?: "MISSING", response.playabilityStatus?.reason)
        }
        val streamingData = response.streamingData
            ?: throw ParseException("Status OK but no streamingData")
        val format = selectFormat(streamingData.adaptiveFormats)
            ?: throw ProfileFailure(describeMissingFormat(streamingData.adaptiveFormats))
        val url = format.url!!
        verifier.verify(url, profile.userAgent)
        val expiresInMs = (streamingData.expiresInSeconds?.toLongOrNull() ?: DEFAULT_EXPIRY_SECONDS) * 1000
        return AudioStream(
            videoId = videoId,
            url = url,
            mimeType = format.mimeType,
            itag = format.itag,
            bitrate = format.bitrate,
            contentLength = format.contentLength!!.toLong(),
            durationMs = format.approxDurationMs?.toLongOrNull(),
            expiresAtEpochMs = clock() + expiresInMs,
            userAgent = profile.userAgent,
            clientName = profile.clientName,
            maxRangeBytes = profile.maxRangeBytes,
            loudnessDb = format.loudnessDb ?: response.playerConfig?.audioConfig?.relativeLoudnessDb(),
        )
    }

    private fun describeSuccess(profile: ClientProfile, stream: AudioStream, ms: Long): String =
        "${stream.videoId}: ${profile.clientName} ${profile.clientVersion} OK, itag ${stream.itag} " +
            "${stream.mimeType}, ${stream.bitrate / 1000} kbps, ${stream.contentLength} bytes, " +
            "verified, host ${Redaction.host(stream.url)}, $ms ms"

    private fun describeFailure(videoId: String, profile: ClientProfile, e: Exception, ms: Long): String {
        val what = when (e) {
            is UnplayableException -> "playability ${e.status}" + (e.reason?.let { " (${Redaction.scrub(it)})" } ?: "")
            else -> describe(e)
        }
        return "$videoId: ${profile.clientName} ${profile.clientVersion} failed after $ms ms: $what"
    }

    /** A per-profile failure that fits none of the public categories; only ends up in attempts. */
    private class ProfileFailure(message: String) : Exception(message)

    companion object {
        private const val TAG = "resolver"

        /** Cache entries are dropped this long before the URL actually expires. */
        const val EXPIRY_MARGIN_MS = 60_000L

        /** Used when the response carries no `expiresInSeconds` (has not been observed). */
        const val DEFAULT_EXPIRY_SECONDS = 30 * 60L

        /**
         * Among audio formats with a plain URL and a known size: Opus (`audio/webm`) with the
         * highest bitrate, else AAC (`audio/mp4`, `mp4a` codec) with the highest bitrate.
         */
        fun selectFormat(formats: List<PlayerResponse.Format>): PlayerResponse.Format? {
            val usable = formats.filter {
                it.mimeType.startsWith("audio/") &&
                    !it.url.isNullOrBlank() &&
                    (it.contentLength?.toLongOrNull() ?: 0L) > 0L
            }
            return usable.filter { it.mimeType.startsWith("audio/webm") }.maxByOrNull { it.bitrate }
                ?: usable.filter { it.mimeType.startsWith("audio/mp4") && "mp4a" in it.mimeType }
                    .maxByOrNull { it.bitrate }
        }

        private fun describeMissingFormat(formats: List<PlayerResponse.Format>): String {
            val audio = formats.filter { it.mimeType.startsWith("audio/") }
            val ciphered = audio.count { it.url == null && it.signatureCipher != null }
            return "No usable audio format (${audio.size} audio formats, $ciphered ciphered, " +
                "${audio.count { it.url != null }} with direct URL)"
        }
    }
}
