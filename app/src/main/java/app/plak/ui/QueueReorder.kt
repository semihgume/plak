package app.plak.ui

import app.plak.innertube.Song

/**
 * Pure helpers behind the queue list and its drag-to-reorder; kept free of Compose so they can
 * be unit tested.
 */

/** One row of the queue: [index] is the song's position in the player's queue. */
data class QueueEntry(val key: String, val index: Int, val song: Song)

/**
 * List keys for [ids] that stay the same when items are appended and that are unique even when
 * an id repeats: the n-th occurrence of `id` gets `id#n`.
 */
fun occurrenceKeys(ids: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return ids.map { id ->
        val n = (seen[id] ?: 0) + 1
        seen[id] = n
        "$id#$n"
    }
}

fun queueEntries(queue: List<Song>): List<QueueEntry> {
    val keys = occurrenceKeys(queue.map { it.videoId })
    return queue.mapIndexed { i, song -> QueueEntry(keys[i], i, song) }
}

/** [this] with the item at [from] taken out and put back so that it ends up at [to]. */
fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from == to || from !in indices || to !in indices) return this
    val result = toMutableList()
    result.add(to, result.removeAt(from))
    return result
}

/** Where a laid-out list item sits along the scroll axis, in pixels. */
data class ItemSpan(val key: String, val start: Int, val size: Int) {
    val end: Int get() = start + size
}

/**
 * The item the dragged one should swap places with: the other visible item under the dragged
 * item's centre, or null. [draggedStart] is where the dragged item is drawn (layout position
 * plus finger offset), not where it is laid out.
 */
fun reorderTarget(draggedKey: String, draggedStart: Float, draggedSize: Int, visible: List<ItemSpan>): String? {
    val centre = draggedStart + draggedSize / 2f
    return visible.firstOrNull { it.key != draggedKey && centre >= it.start && centre < it.end }?.key
}

/**
 * How far to scroll this frame while an item is dragged near an edge of the viewport
 * (`[viewportStart, viewportEnd)`): zero outside the [edge] zones, growing linearly to
 * [maxStep] at (and past) the edge itself. Negative scrolls towards the start.
 */
fun autoScrollStep(
    draggedStart: Float,
    draggedEnd: Float,
    viewportStart: Float,
    viewportEnd: Float,
    edge: Float,
    maxStep: Float,
): Float {
    if (edge <= 0f) return 0f
    val intoEnd = draggedEnd - (viewportEnd - edge)
    val intoStart = (viewportStart + edge) - draggedStart
    return when {
        intoEnd > 0f && intoEnd >= intoStart -> maxStep * (intoEnd / edge).coerceAtMost(1f)
        intoStart > 0f -> -maxStep * (intoStart / edge).coerceAtMost(1f)
        else -> 0f
    }
}
