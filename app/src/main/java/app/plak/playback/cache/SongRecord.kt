@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import app.plak.playback.YouTubeDataSource

/**
 * Which audio file of a song some bytes belong to. YouTube can serve a song as different files
 * (another format, or a re-encode with another length); byte offsets only carry over within one.
 */
data class AudioFileId(val itag: Int, val contentLength: Long) {
    override fun toString() = "itag $itag, $contentLength bytes"
}

/** What a cache keeps about a song besides its bytes. [loudnessDb] as in `AudioStream.loudnessDb`. */
data class SongRecord(val file: AudioFileId, val loudnessDb: Double?)

/** A data source that knows, once opened, which file it serves. */
interface IdentifiedDataSource : DataSource {
    /** The file being served, or null when not open. */
    val openedFile: SongRecord?
}

/**
 * The bytes on offer are not the file this read started with (or the file a cache holds for
 * the song). Never retried as is: preparing the song again starts over on one file. Recorded
 * as [PlaybackException.ERROR_CODE_IO_UNSPECIFIED]; [app.plak.playback.RecoveryPolicy] knows it.
 */
class StreamChangedException(message: String) :
    DataSourceException(message, null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)

/** Cache keys: one per song, `plak://song/<videoId>`, never the expiring media URL. */
object SongCacheKeys {
    fun forVideoId(videoId: String): String = "${YouTubeDataSource.SCHEME}://song/$videoId"

    /** The video id of a key made by [forVideoId], or null for any other key. */
    fun videoIdOf(key: String): String? {
        val prefix = forVideoId("")
        if (!key.startsWith(prefix)) return null
        return key.substring(prefix.length).takeIf(YouTubeDataSource::isVideoId)
    }

    /** Keys song URIs by video id; anything else keeps Media3's default key. */
    val factory = CacheKeyFactory { spec: DataSpec ->
        YouTubeDataSource.videoIdOf(spec.uri)?.let(::forVideoId) ?: spec.key ?: spec.uri.toString()
    }
}

/** Reads and writes [SongRecord]s in a cache entry's content metadata. */
object SongRecords {
    private const val KEY_ITAG = ContentMetadata.KEY_CUSTOM_PREFIX + "plak_itag"
    private const val KEY_LENGTH = ContentMetadata.KEY_CUSTOM_PREFIX + "plak_length"
    private const val KEY_LOUDNESS = ContentMetadata.KEY_CUSTOM_PREFIX + "plak_loudness"

    /** The record in [metadata], or null if there is none or it is incomplete. */
    fun read(metadata: ContentMetadata): SongRecord? {
        val itag = metadata.get(KEY_ITAG, C.LENGTH_UNSET.toLong())
        val length = metadata.get(KEY_LENGTH, C.LENGTH_UNSET.toLong())
        if (itag < 0 || length <= 0 || itag > Int.MAX_VALUE) return null
        val loudness = metadata.get(KEY_LOUDNESS, null as String?)?.toDoubleOrNull()?.takeIf { it.isFinite() }
        return SongRecord(AudioFileId(itag.toInt(), length), loudness)
    }

    /** Records [record] and sets the content length to match it. */
    fun write(record: SongRecord): ContentMetadataMutations {
        val mutations = ContentMetadataMutations()
            .set(KEY_ITAG, record.file.itag.toLong())
            .set(KEY_LENGTH, record.file.contentLength)
        if (record.loudnessDb != null) mutations.set(KEY_LOUDNESS, record.loudnessDb.toString())
        else mutations.remove(KEY_LOUDNESS)
        return ContentMetadataMutations.setContentLength(mutations, record.file.contentLength)
    }

    /** Removes the record and the content length (the bytes are removed separately). */
    fun clear(): ContentMetadataMutations = ContentMetadataMutations()
        .remove(KEY_ITAG)
        .remove(KEY_LENGTH)
        .remove(KEY_LOUDNESS)
        .remove(ContentMetadata.KEY_CONTENT_LENGTH)
        .remove(ContentMetadata.KEY_REDIRECTED_URI)
}
