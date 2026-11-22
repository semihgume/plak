@file:OptIn(UnstableApi::class)

package app.plak.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import app.plak.diagnostics.AppLog
import app.plak.innertube.AudioQuality
import app.plak.innertube.AudioStream
import app.plak.playback.cache.AudioFileId
import app.plak.playback.cache.IdentifiedDataSource
import app.plak.playback.cache.SongRecord
import app.plak.playback.cache.StreamChangedException
import app.plak.innertube.InnerTube
import app.plak.innertube.InnerTubeException
import app.plak.innertube.NetworkException
import app.plak.innertube.Redaction
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/**
 * Serves `plak://song/<videoId>` by resolving the video to a direct audio URL and reading
 * it with a sequence of bounded `Range` requests (never one open-ended request: unranged
 * responses are throttled, and some clients' URLs reject large ranges).
 *
 * This is the network end of the playback chain; the caches above it (see
 * [app.plak.playback.cache.AudioCaches]) ask [openedFile] which file it serves. The quality
 * comes with each open ([qualityOf]) and holds for the whole open, re-resolves included.
 */
class YouTubeDataSource(
    private val innerTube: InnerTube,
    private val httpClient: OkHttpClient,
    private val resolvedStreams: ResolvedStreams,
) : BaseDataSource(/* isNetwork = */ true), IdentifiedDataSource {

    class Factory(
        private val innerTube: InnerTube,
        private val httpClient: OkHttpClient,
        private val resolvedStreams: ResolvedStreams,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = YouTubeDataSource(innerTube, httpClient, resolvedStreams)
    }

    private var dataSpec: DataSpec? = null
    private var videoId: String? = null
    private var stream: AudioStream? = null
    private var position = 0L
    private var remaining = 0L
    private var response: Response? = null
    private var body: InputStream? = null
    private var chunkRemaining = 0L
    private var transferStarted = false
    private var reResolved = false
    private var quality = AudioQuality.HIGH

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        reResolved = false
        val id = videoIdOf(dataSpec.uri)
            ?: throw HttpDataSourceException(
                "Not a plak song URI: ${dataSpec.uri}", dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED, HttpDataSourceException.TYPE_OPEN,
            )
        videoId = id
        quality = qualityOf(dataSpec)
        transferInitializing(dataSpec)
        val resolved = resolve(id, dataSpec)
        stream = resolved
        AppLog.d(
            TAG,
            "open $id at byte ${dataSpec.position} (${resolved.clientName} itag ${resolved.itag}, " +
                "${resolved.contentLength} bytes, ${quality.label} quality)",
        )
        if (dataSpec.position > resolved.contentLength) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        position = dataSpec.position
        remaining = ByteRanges.remaining(dataSpec.position, dataSpec.length, resolved.contentLength)
        transferStarted = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (body == null || chunkRemaining == 0L) openChunk()
        val toRead = minOf(length.toLong(), chunkRemaining).toInt()
        val read = try {
            body!!.read(buffer, offset, toRead)
        } catch (e: IOException) {
            throw HttpDataSourceException(
                "Reading audio at byte $position failed: ${e.message}", e, dataSpec!!,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSourceException.TYPE_READ,
            )
        }
        if (read == -1) {
            throw HttpDataSourceException(
                "Audio connection closed early at byte $position ($chunkRemaining bytes of the range missing)",
                dataSpec!!, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSourceException.TYPE_READ,
            )
        }
        position += read
        remaining -= read
        chunkRemaining -= read
        if (chunkRemaining == 0L) closeChunk()
        bytesTransferred(read)
        return read
    }

    /**
     * The song URI, not the media URL: a cache above this source would otherwise store the
     * expiring media URL as a "redirect" in its index.
     */
    override fun getUri(): Uri? = dataSpec?.uri

    override val openedFile: SongRecord?
        get() = stream?.let(::recordOf)

    override fun close() {
        closeChunk()
        stream = null
        videoId = null
        dataSpec = null
        if (transferStarted) {
            transferStarted = false
            transferEnded()
        }
    }

    /** Opens the next bounded range at [position], re-resolving once if the CDN rejects the URL. */
    private fun openChunk() {
        closeChunk()
        val spec = dataSpec!!
        var current = stream!!
        var resp = requestRange(current, spec)
        if (resp.code == 403 || resp.code == 410) {
            val rejected = resp.code
            resp.close()
            AppLog.w(TAG, "CDN answered HTTP $rejected at byte $position (${current.clientName}, host ${Redaction.host(current.url)})")
            if (reResolved) throw rejectedError(rejected, current, spec, afterReResolve = true)
            reResolved = true
            val id = videoId!!
            AppLog.i(TAG, "re-resolving $id")
            innerTube.invalidate(id)
            // The usual cause is an expired URL, so the same client may answer again with a
            // fresh one; the resolver moves on to other clients by itself if it cannot. Asked
            // in the quality this open started with, so it picks the format being read.
            val fresh = resolve(id, spec)
            if (fresh.itag != current.itag || fresh.contentLength != current.contentLength) {
                // Byte offsets only carry over to the very same file. Preparing the song again
                // starts it over on the new file (and lets the caches drop the old one).
                AppLog.w(TAG, "$id: re-resolved to a different file (itag ${fresh.itag}, ${fresh.contentLength} bytes)")
                throw StreamChangedException(
                    "CDN answered HTTP $rejected for ${current.clientName}; the re-resolved stream " +
                        "(${fresh.clientName}) offers a different file (itag ${fresh.itag}, " +
                        "${fresh.contentLength} bytes), cannot continue at byte $position",
                )
            }
            current = fresh
            stream = fresh
            resp = requestRange(current, spec)
            if (resp.code == 403 || resp.code == 410) {
                val code = resp.code
                resp.close()
                AppLog.e(TAG, "CDN answered HTTP $code at byte $position again after re-resolving (host ${Redaction.host(current.url)})")
                throw rejectedError(code, current, spec, afterReResolve = true)
            }
        }
        if (resp.code != 206) {
            val code = resp.code
            val headers = resp.headers.toMultimap()
            val message = resp.message
            resp.close()
            AppLog.e(TAG, "CDN answered HTTP $code instead of 206 at byte $position (host ${Redaction.host(current.url)})")
            throw HttpDataSourceException(
                "CDN answered HTTP $code instead of 206 for ${current.clientName} at byte $position",
                InvalidResponseCodeException(code, message, null, headers, spec, ByteArray(0)),
                spec, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, HttpDataSourceException.TYPE_OPEN,
            )
        }
        val start = ByteRanges.contentRangeStart(resp.header("Content-Range"))
        if (start != null && start != position) {
            resp.close()
            throw HttpDataSourceException(
                "CDN returned bytes from $start, expected $position", spec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED, HttpDataSourceException.TYPE_OPEN,
            )
        }
        val requested = ByteRanges.nextRange(position, remaining, current.maxRangeBytes)
        val declared = resp.body.contentLength()
        chunkRemaining = if (declared in 1..(requested.last - requested.first + 1)) declared
        else requested.last - requested.first + 1
        response = resp
        body = resp.body.byteStream()
    }

    private fun requestRange(stream: AudioStream, spec: DataSpec): Response {
        val range = ByteRanges.nextRange(position, remaining, stream.maxRangeBytes)
        val request = Request.Builder()
            .url(stream.url)
            .header("User-Agent", stream.userAgent)
            .header("Range", ByteRanges.header(range))
            // Byte offsets must refer to the file itself, so no transparent compression.
            .header("Accept-Encoding", "identity")
            .build()
        return try {
            httpClient.newCall(request).execute()
        } catch (e: IOException) {
            throw HttpDataSourceException(
                "Audio request at byte $position failed: ${e.message}", e, spec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSourceException.TYPE_OPEN,
            )
        }
    }

    private fun resolve(id: String, spec: DataSpec): AudioStream =
        resolveBlocking(innerTube, resolvedStreams, id, quality, spec)

    private fun rejectedError(code: Int, stream: AudioStream, spec: DataSpec, afterReResolve: Boolean) =
        HttpDataSourceException(
            "CDN answered HTTP $code for ${stream.clientName} at byte $position" +
                if (afterReResolve) " (already re-resolved once)" else "",
            spec, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, HttpDataSourceException.TYPE_OPEN,
        )

    private fun closeChunk() {
        body = null
        response?.close()
        response = null
        chunkRemaining = 0L
    }

    companion object {
        private const val TAG = "source"
        const val SCHEME = "plak"
        private const val HOST = "song"
        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        fun uriFor(videoId: String): Uri = "$SCHEME://$HOST/$videoId".toUri()

        fun isVideoId(text: String): Boolean = VIDEO_ID.matches(text)

        fun videoIdOf(uri: Uri): String? =
            uri.takeIf { it.scheme == SCHEME && it.host == HOST }
                ?.lastPathSegment
                ?.takeIf { VIDEO_ID.matches(it) }

        /**
         * The quality an open asks for: the [AudioQuality] the player's cache layer put in
         * [DataSpec.customData]. Anything else, downloads included, gets [AudioQuality.HIGH].
         */
        fun qualityOf(spec: DataSpec): AudioQuality = spec.customData as? AudioQuality ?: AudioQuality.HIGH

        /** What the caches record about the file [stream] points at. */
        fun recordOf(stream: AudioStream) =
            SongRecord(AudioFileId(stream.itag, stream.contentLength), stream.loudnessDb)

        /**
         * Resolves [id] in [quality] on the calling (loader) thread and records the result in
         * [resolvedStreams]. Failures become [HttpDataSourceException]s the player and
         * [RecoveryPolicy] understand; an interrupt becomes [InterruptedIOException].
         */
        fun resolveBlocking(
            innerTube: InnerTube,
            resolvedStreams: ResolvedStreams,
            id: String,
            quality: AudioQuality,
            spec: DataSpec,
        ): AudioStream = try {
            runBlocking { innerTube.resolveAudio(id, emptySet(), quality) }.also(resolvedStreams::record)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted while resolving $id")
        } catch (e: InnerTubeException) {
            val code = if (e is NetworkException) PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            else PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            throw HttpDataSourceException(e.message ?: "Could not resolve $id", e, spec, code, HttpDataSourceException.TYPE_OPEN)
        }
    }
}
