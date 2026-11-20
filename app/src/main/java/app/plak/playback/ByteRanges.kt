package app.plak.playback

/**
 * Range arithmetic of [YouTubeDataSource], kept free of Android types so it can be unit
 * tested on the JVM.
 */
object ByteRanges {
    /** Same value as Media3's `C.LENGTH_UNSET`. */
    const val LENGTH_UNSET = -1L

    /**
     * Number of bytes to serve for a read starting at [position]. [requestedLength] is the
     * DataSpec length or [LENGTH_UNSET] for "until the end". Never reaches past the file.
     */
    fun remaining(position: Long, requestedLength: Long, contentLength: Long): Long {
        require(position >= 0) { "negative position $position" }
        require(position <= contentLength) { "position $position beyond content length $contentLength" }
        val available = contentLength - position
        return if (requestedLength == LENGTH_UNSET) available else minOf(requestedLength, available)
    }

    /** The next request's inclusive byte range: at most [maxRangeBytes] and never more than [remaining]. */
    fun nextRange(position: Long, remaining: Long, maxRangeBytes: Long): LongRange {
        require(remaining > 0) { "nothing left to request" }
        require(maxRangeBytes > 0) { "maxRangeBytes must be positive" }
        val size = minOf(maxRangeBytes, remaining)
        return position until position + size
    }

    /** `Range` header value for [range]. */
    fun header(range: LongRange): String = "bytes=${range.first}-${range.last}"

    /** Start offset of a `Content-Range: bytes a-b/total` header, or null if it does not parse. */
    fun contentRangeStart(header: String?): Long? =
        header?.trim()?.removePrefix("bytes")?.trim()?.substringBefore('-')?.toLongOrNull()
}
