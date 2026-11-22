package app.plak.catalog

import app.plak.innertube.Song

/*
 * Queueing a whole service playlist: playback starts with the songs a page has loaded and the
 * rest follows once it is loaded. These types say what that needs of the player and decide
 * whether the play queue is still the one that was started.
 */

/**
 * One entry of the play queue: its song and the tag the phone's player connection gave it. A
 * whole-playlist start tags its songs with a tag of its own; songs the phone adds ("Play next",
 * "Add to queue") carry a tag too. Songs from autoplay, the car, a voice request or a restored
 * queue carry none.
 */
data class QueueEntry(val videoId: String, val tag: String?)

/** The play queue at one moment, and what can be done to it in that same moment. */
interface QueueAccess {
    val entries: List<QueueEntry>

    /** Index of the current song in [entries], or -1 when the queue is empty. */
    val currentIndex: Int

    /** Replaces the queue with [songs], each tagged [tag], and plays from [startIndex]. */
    fun start(songs: List<Song>, startIndex: Int, tag: String)

    /**
     * Like [start], but the song at [startIndex] starts at [positionMs]: for a queue rebuilt
     * around the song that is playing, which then goes on from where it was.
     */
    fun start(songs: List<Song>, startIndex: Int, tag: String, positionMs: Long) = start(songs, startIndex, tag)

    /**
     * Inserts [songs], each tagged [tag], at [index]. If the player had stopped at the end of the
     * song just before [index], it goes on with the first inserted song.
     */
    fun insert(index: Int, songs: List<Song>, tag: String)
}

/** The play queue, wherever the player is. */
interface QueuePlayer {
    /**
     * Runs [action] on the queue as the player has it now, with nothing else changing it in
     * between, and returns its result; null when the player cannot be reached.
     */
    suspend fun <T> withQueue(action: (QueueAccess) -> T): T?
}

/**
 * What one whole-playlist start put in the queue: [videoIds] in order, each tagged [tag].
 *
 * The rule: the rest is added only while the queue is still exactly what was started, apart from
 * songs autoplay added after it, and one of the started songs is playing; it goes right after
 * the started songs, so ahead of autoplay's. Anything else (another list, a reorder, a removal,
 * a song added from the phone, playing on into autoplay's songs) drops it.
 */
data class StartedQueue(val tag: String, val videoIds: List<String>) {
    /** [entries] begin with exactly the started songs, and nothing after them came from the phone. */
    fun isCurrent(entries: List<QueueEntry>): Boolean {
        if (videoIds.isEmpty() || entries.size < videoIds.size) return false
        for (i in videoIds.indices) {
            val entry = entries[i]
            if (entry.videoId != videoIds[i] || entry.tag != tag) return false
        }
        // Autoplay's songs carry no tag; anything tagged was added by the phone.
        return (videoIds.size until entries.size).all { entries[it].tag == null }
    }

    /** Where the rest of the playlist goes in [queue], or null when it is to be dropped. */
    fun insertionIndex(queue: QueueAccess): Int? =
        if (isCurrent(queue.entries) && queue.currentIndex in videoIds.indices) videoIds.size else null
}

/**
 * The queue as it was when a "Shuffle" began loading. Playback starts only if, by the time
 * everything is loaded, the queue is still that one, apart from songs autoplay added at its end:
 * no other music was started meanwhile (from the phone, the car or by voice).
 */
data class QueueMark(val entries: List<QueueEntry>) {
    fun holds(now: List<QueueEntry>): Boolean {
        if (entries.isEmpty()) return now.isEmpty()
        if (now.size < entries.size || now.subList(0, entries.size) != entries) return false
        return (entries.size until now.size).all { now[it].tag == null }
    }
}
