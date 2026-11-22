package app.plak.catalog

import app.plak.innertube.RadioPage
import app.plak.innertube.Song

/*
 * "Start radio" and opening a song link: a song followed by its radio (the service's similar
 * songs). These decide what goes into the queue; the view model carries it out.
 */

/**
 * The song [videoId] as its own radio describes it: the radio's first entry is the seed song
 * itself (measured; see the live test). Null when the first entry is another song, which is what
 * an unknown id brings, if anything.
 */
fun RadioPage.seed(videoId: String): Song? = songs.firstOrNull()?.takeIf { it.videoId == videoId }

/**
 * The songs of [radio] to queue after the seed [seedVideoId]: in radio order, without the seed,
 * without repeats and without songs already in [present].
 */
fun radioSongsToAdd(seedVideoId: String, radio: List<Song>, present: Collection<String> = emptyList()): List<Song> {
    val skip = present.toHashSet() + seedVideoId
    return radio.filter { it.videoId !in skip }.distinctBy { it.videoId }
}

/**
 * What a "start radio" did once its radio arrived (or failed), for the log and the user.
 * The rule: the radio goes right after the seed only while the queue is still exactly the
 * started seed, playing. A queue that was replaced or edited keeps what the user made of it, and
 * a queue that autoplay already extended with the same seed's radio is left alone, so the two
 * never add the same songs twice or interleave two orders of them.
 */
sealed interface RadioOutcome {
    /** [songs] were inserted after the seed. */
    data class Added(val songs: List<Song>) : RadioOutcome

    /** Other music was started, or the queue was edited: nothing to add. */
    data object QueueChanged : RadioOutcome

    /** Autoplay continued the queue first: its songs stay, nothing is added. */
    data object AlreadyExtended : RadioOutcome

    /** The radio brought no song that is not in the queue already. */
    data object NothingNew : RadioOutcome
}

/** Decides what to do with [radio] for the started seed [start] on [queue]; see [RadioOutcome]. */
fun radioOutcome(start: StartedQueue, radio: List<Song>, queue: QueueAccess): RadioOutcome {
    val entries = queue.entries
    if (start.insertionIndex(queue) == null) return RadioOutcome.QueueChanged
    if (entries.size > start.videoIds.size) return RadioOutcome.AlreadyExtended
    val seed = start.videoIds.last()
    val songs = radioSongsToAdd(seed, radio, entries.map { it.videoId })
    return if (songs.isEmpty()) RadioOutcome.NothingNew else RadioOutcome.Added(songs)
}

/**
 * Whether a failed radio request is worth telling the user about: only while the started seed
 * is still the whole queue and playing, so not after other music was started or autoplay
 * already found similar songs.
 */
fun radioFailureMatters(start: StartedQueue, queue: QueueAccess): Boolean =
    start.insertionIndex(queue) != null && queue.entries.size == start.videoIds.size
