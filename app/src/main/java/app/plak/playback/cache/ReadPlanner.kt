package app.plak.playback.cache

/**
 * The integrity rules of the song caches, as pure functions so they can be tested on the JVM.
 *
 * Every cache entry (one per song and cache) carries a [SongRecord] naming the file its bytes
 * came from. Bytes of two different files must never meet: not in one cache entry, and not in
 * one read, where the player may take some bytes from the download cache, some from the
 * playback cache and the rest from the network.
 */
object ReadPlanner {

    /** What one cache holds for a song. */
    data class Entry(
        /** The trusted record, or null if there is none (or it contradicts the stored length). */
        val record: SongRecord?,
        /** Some bytes are stored. */
        val hasData: Boolean,
        /** Any record or length is stored, trusted or not. */
        val hasMetadata: Boolean,
        /** All bytes of [record]'s file are stored. */
        val complete: Boolean,
    ) {
        val file: AudioFileId? get() = record?.file

        /** Holds something that is not [file] (bytes or metadata). */
        fun isStaleFor(file: AudioFileId): Boolean = (hasData || hasMetadata) && this.file != file

        companion object {
            val EMPTY = Entry(record = null, hasData = false, hasMetadata = false, complete = false)
        }
    }

    enum class Source {
        /** Everything is in the download cache. */
        DOWNLOAD_CACHE,

        /** Everything is in the playback cache. */
        PLAYBACK_CACHE,

        /** At least part comes from the network (possibly after cached bytes). */
        NETWORK,

        /** No network answer; only cached bytes can be served, the rest will fail. */
        CACHE_ONLY_OFFLINE,
    }

    sealed interface Plan {
        /** Open the chain. */
        data class Read(
            val source: Source,
            /** Read through the download cache (else it is skipped for this read). */
            val useDownloadCache: Boolean,
            /** Drop the playback cache's bytes and record for this song before reading. */
            val discardPlaybackCache: Boolean,
            /** The file this read serves, or null if nothing says yet (the network will). */
            val expected: AudioFileId?,
            /** The record the bytes are served from, for its loudness. */
            val record: SongRecord?,
        ) : Plan

        /** This read cannot continue without mixing files; prepare the song again. */
        data class Refuse(val why: String) : Plan
    }

    /** Whether the network must be asked which file it serves before this read. */
    fun needsResolve(download: Entry, playback: Entry): Boolean = !download.complete && !playback.complete

    /**
     * Plans one open of a song.
     *
     * [resolved] is the file the network serves now, or null when it was not asked (a cache
     * holds the whole song) or could not answer (offline). [served] is the file earlier opens of
     * the same player read already served; a later open must serve the same file.
     */
    fun plan(download: Entry, playback: Entry, resolved: SongRecord?, served: AudioFileId?): Plan {
        val read = when {
            download.complete -> Plan.Read(
                source = Source.DOWNLOAD_CACHE,
                useDownloadCache = true,
                // The playback cache sits below; it is read if download bytes vanish mid-read.
                discardPlaybackCache = playback.isStaleFor(download.file!!),
                expected = download.file,
                record = download.record,
            )
            playback.complete -> Plan.Read(
                source = Source.PLAYBACK_CACHE,
                useDownloadCache = download.hasData && download.file == playback.file,
                discardPlaybackCache = false,
                expected = playback.file,
                record = playback.record,
            )
            resolved != null -> Plan.Read(
                source = Source.NETWORK,
                // A partial download of another file is left to the download engine to fix.
                useDownloadCache = download.hasData && download.file == resolved.file,
                discardPlaybackCache = playback.isStaleFor(resolved.file),
                expected = resolved.file,
                record = resolved,
            )
            playback.hasData && playback.file != null -> Plan.Read(
                source = Source.CACHE_ONLY_OFFLINE,
                useDownloadCache = download.hasData && download.file == playback.file,
                discardPlaybackCache = false,
                expected = playback.file,
                record = playback.record,
            )
            download.hasData && download.file != null -> Plan.Read(
                source = Source.CACHE_ONLY_OFFLINE,
                useDownloadCache = true,
                // Bytes without a trusted record must not be read below the download bytes.
                discardPlaybackCache = playback.isStaleFor(download.file!!),
                expected = download.file,
                record = download.record,
            )
            else -> Plan.Read(
                source = Source.CACHE_ONLY_OFFLINE,
                useDownloadCache = false,
                // Nothing trustworthy is cached; untrusted leftovers go.
                discardPlaybackCache = playback.hasData || playback.hasMetadata,
                expected = null,
                record = null,
            )
        }
        if (served != null && read.expected != null && read.expected != served) {
            return Plan.Refuse("this read started on $served, now ${read.source.name.lowercase()} offers ${read.expected}")
        }
        return if (read.expected == null && served != null) read.copy(expected = served) else read
    }

    /** What the network end of a chain does with the file it was given. */
    sealed interface Admission {
        /** Serve it; [writeRecord] when the cache has no record yet (or lacks the loudness). */
        data class Admit(val writeRecord: Boolean) : Admission

        /**
         * Refuse it. [discard] when the cache entry holds another file (or bytes of unknown
         * origin) that must go before anything else is written.
         */
        data class Refuse(val discard: Boolean, val why: String) : Admission
    }

    /**
     * The network serves [opened] for a read that [expected] a file (null: no expectation yet)
     * and writes into a cache entry that is [entry] now.
     */
    fun admit(entry: Entry, opened: SongRecord, expected: AudioFileId?): Admission {
        val stale = entry.isStaleFor(opened.file)
        if (expected != null && opened.file != expected) {
            return Admission.Refuse(discard = stale, why = "expected $expected, the network serves ${opened.file}")
        }
        if (stale) {
            val holds = entry.file?.toString() ?: "bytes without a record"
            return Admission.Refuse(discard = true, why = "the cache holds $holds, the network serves ${opened.file}")
        }
        val writeRecord = entry.record == null ||
            (entry.record.loudnessDb == null && opened.loudnessDb != null)
        return Admission.Admit(writeRecord)
    }
}
