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
 * Results are cached per video and [AudioQuality]: a request for one quality is never answered
 * with the file picked for the other, except where both pick the very same format (a response
 * without any low format). Concurrent [resolve] calls for the same video, quality and
 * exclusions share one resolution. The resolution runs in the resolver's own scope, so a
 * cancelled caller does not abort it for the others.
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
    private val cache = HashMap<CacheKey, AudioStream>()
    private val inFlight = HashMap<Request, Deferred<AudioStream>>()

    private data class CacheKey(val videoId: String, val quality: AudioQuality)

    private data class Request(val videoId: String, val quality: AudioQuality, val exclude: Set<String>)

    /**
     * The stream of [videoId] in [quality], from the first profile not in [exclude] that serves
     * one. [AudioQuality.HIGH] is what playback always used.
     */
    suspend fun resolve(
        videoId: String,
        exclude: Set<String> = emptySet(),
        quality: AudioQuality = AudioQuality.HIGH,
    ): AudioStream {
        var hit: AudioStream? = null
        val pending = synchronized(lock) {
            val cacheKey = CacheKey(videoId, quality)
            cache[cacheKey]?.let { cached ->
                if (!isFresh(cached)) cache.remove(cacheKey)
                else if (cached.clientName !in exclude) hit = cached
            }
            if (hit != null) return@synchronized null
            val key = Request(videoId, quality, exclude)
            inFlight[key] ?: scope.async(start = CoroutineStart.LAZY) { resolveNow(videoId, quality, exclude) }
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
                "$videoId: cache hit (${it.clientName}, itag ${it.itag}, ${quality.label} quality, expires in " +
                    "${(it.expiresAtEpochMs - clock()) / 60_000} min)",
            )
            return it
        }
        return pending!!.await()
    }

    /** Forgets the cached streams of [videoId] in every quality. */
    fun invalidate(videoId: String) {
        val removed = synchronized(lock) {
            val keys = cache.keys.filter { it.videoId == videoId }
            keys.forEach(cache::remove)
            keys.isNotEmpty()
        }
        events.log(LogLevel.INFO, TAG, "$videoId: invalidated" + if (!removed) " (was not cached)" else "")
    }

    private fun isFresh(stream: AudioStream): Boolean =
        clock() < stream.expiresAtEpochMs - EXPIRY_MARGIN_MS

    private suspend fun resolveNow(videoId: String, quality: AudioQuality, exclude: Set<String>): AudioStream {
        val attempts = mutableListOf<NoStreamException.Attempt>()
        val failures = mutableListOf<Exception>()
        for (profile in profiles) {
            if (profile.clientName in exclude) continue
            val started = System.nanoTime()
            try {
                val answer = tryProfile(videoId, profile, quality)
                synchronized(lock) { answer.qualities.forEach { cache[CacheKey(videoId, it)] = answer.stream } }
                events.log(LogLevel.INFO, TAG, describeSuccess(profile, answer, quality, elapsedMs(started)))
                return answer.stream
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

    /**
     * What one profile answered: the stream, every quality whose pick from the response is that
     * same format, and how long the two steps took (for the event log).
     */
    private class ProfileAnswer(
        val stream: AudioStream,
        val qualities: List<AudioQuality>,
        val playerMs: Long,
        val checkMs: Long,
    )

    private suspend fun tryProfile(
        videoId: String,
        profile: ClientProfile,
        quality: AudioQuality,
    ): ProfileAnswer {
        val playerStarted = System.nanoTime()
        val response = playerApi.player(videoId, profile)
        val playerMs = elapsedMs(playerStarted)
        val status = response.playabilityStatus?.status
        if (status != "OK") {
            throw UnplayableException(status ?: "MISSING", response.playabilityStatus?.reason)
        }
        val streamingData = response.streamingData
            ?: throw ParseException("Status OK but no streamingData")
        val formats = streamingData.adaptiveFormats
        val format = selectFormat(formats, quality)
            ?: throw ProfileFailure(describeMissingFormat(formats))
        val url = format.url!!
        val checkStarted = System.nanoTime()
        verifier.verify(url, profile.userAgent)
        val checkMs = elapsedMs(checkStarted)
        val expiresInMs = (streamingData.expiresInSeconds?.toLongOrNull() ?: DEFAULT_EXPIRY_SECONDS) * 1000
        val stream = AudioStream(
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
        val qualities = AudioQuality.entries.filter { it == quality || selectFormat(formats, it) === format }
        return ProfileAnswer(stream, qualities, playerMs, checkMs)
    }

    private fun describeSuccess(profile: ClientProfile, answer: ProfileAnswer, quality: AudioQuality, ms: Long): String {
        val stream = answer.stream
        return "${stream.videoId}: ${profile.clientName} ${profile.clientVersion} OK, itag ${stream.itag} " +
            "${stream.mimeType}, ${stream.bitrate / 1000} kbps, ${stream.contentLength} bytes, " +
            "${quality.label} quality, verified, host ${Redaction.host(stream.url)}, $ms ms " +
            "(player request ${answer.playerMs} ms, check ${answer.checkMs} ms)"
    }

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
         * Among audio formats with a plain URL and a known size, for [AudioQuality.HIGH]: Opus
         * (`audio/webm`) with the highest bitrate, else AAC (`audio/mp4`, `mp4a` codec) with the
         * highest bitrate. For [AudioQuality.LOW]: the first of [AudioQuality.LOW_ITAGS] offered
         * in its codec (Opus 250, Opus 249, AAC 139), else the [AudioQuality.HIGH] pick.
         * Bitrates are only compared within one codec.
         */
        fun selectFormat(
            formats: List<PlayerResponse.Format>,
            quality: AudioQuality = AudioQuality.HIGH,
        ): PlayerResponse.Format? {
            val usable = formats.filter {
                it.mimeType.startsWith("audio/") &&
                    !it.url.isNullOrBlank() &&
                    (it.contentLength?.toLongOrNull() ?: 0L) > 0L
            }
            val opus = usable.filter { it.mimeType.startsWith("audio/webm") }
            val aac = usable.filter { it.mimeType.startsWith("audio/mp4") && "mp4a" in it.mimeType }
            val high = opus.maxByOrNull { it.bitrate } ?: aac.maxByOrNull { it.bitrate }
            if (quality == AudioQuality.HIGH) return high
            return AudioQuality.LOW_ITAGS.firstNotNullOfOrNull { itag ->
                (if (itag == AAC_LOW_ITAG) aac else opus).firstOrNull { it.itag == itag }
            } ?: high
        }

        /** The one AAC itag among [AudioQuality.LOW_ITAGS] (HE-AAC); the others are Opus. */
        private const val AAC_LOW_ITAG = 139

        private fun describeMissingFormat(formats: List<PlayerResponse.Format>): String {
            val audio = formats.filter { it.mimeType.startsWith("audio/") }
            val ciphered = audio.count { it.url == null && it.signatureCipher != null }
            return "No usable audio format (${audio.size} audio formats, $ciphered ciphered, " +
                "${audio.count { it.url != null }} with direct URL)"
        }
    }
}
