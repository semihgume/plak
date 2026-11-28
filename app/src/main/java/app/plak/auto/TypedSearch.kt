package app.plak.auto

import app.plak.innertube.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The car's search box. Android Auto sends a search for every character typed, and each search
 * costs four requests (the songs from [startSongs]; albums, artists and playlists from
 * [startCatalog]), so a query is searched only once its controller has sent nothing newer for
 * [pauseMs]: typing "tarkan" costs one search instead of six. The pause is short next to the
 * search itself, which the car waits for anyway.
 *
 * A query replaced by a newer one during its pause is neither searched nor announced. Announcing
 * it, even with no results, would make Media3 ask [LibrarySessionCallback.onGetSearchResult] for
 * its results straight away, which starts the requests after all; and the car has no use for the
 * results of words no longer in its search box. Media3 keeps each unanswered search of a car
 * until that car disconnects (a few small objects per keystroke).
 *
 * Once its pause is over a query is no longer replaced: its requests are under way, so it is
 * announced when they end, also if more has been typed since.
 *
 * Each controller (key [K]) has its own pause, so one controller's typing never holds back or
 * drops another's search. Voice requests and the result pages do not come through here and are
 * not delayed: they share the results through the caches behind [startSongs]
 * ([LibrarySessionCallback.SongSearch]) and [startCatalog] ([CatalogSearch]).
 *
 * Main thread only (the thread [scope] runs on).
 */
class TypedSearch<K : Any>(
    private val scope: CoroutineScope,
    private val startSongs: (String) -> Deferred<List<Song>>,
    private val startCatalog: (String) -> Deferred<CatalogSearch.Results>,
    private val pauseMs: Long = PAUSE_MS,
    /** Gets short notes without the query. */
    private val log: (String) -> Unit = {},
) {
    /** A query in its pause; [replaced] counts the queries it replaced, for the log. */
    private class Waiting(val job: Job, val replaced: Int)

    private val waiting = HashMap<K, Waiting>()

    /**
     * Searches [query] for [key] once [key] has submitted nothing newer for [pauseMs], then calls
     * [announce] with the number of results. A failed search is announced too, with none: the car
     * then asks for the results and gets the error instead of waiting forever. A blank query
     * replaces the one in its pause but is not searched.
     */
    fun submit(key: K, query: String, announce: (count: Int) -> Unit) {
        val replaced = waiting.remove(key)?.let { previous ->
            previous.job.cancel()
            previous.replaced + 1
        } ?: 0
        if (query.isBlank()) return
        lateinit var job: Job
        job = scope.launch {
            delay(pauseMs)
            if (waiting[key]?.job === job) waiting.remove(key)
            if (replaced > 0) log("car search for a ${query.length}-character query; $replaced typed before it not searched")
            val count = try {
                val found = startSongs(query)
                // Started together with the songs; never fails, and waits for no kind longer than its timeout.
                val more = startCatalog(query)
                found.await().size + more.await().size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            }
            announce(count)
        }
        waiting[key] = Waiting(job, replaced)
    }

    companion object {
        /**
         * Longer than the gap between two characters typed on a car screen, short next to the
         * search that follows it.
         */
        const val PAUSE_MS = 600L
    }
}
