package app.plak.playback

import app.plak.innertube.RadioPage
import app.plak.innertube.Song
import app.plak.playback.AutoplayPlanner.Action
import app.plak.playback.AutoplayPlanner.Outcome
import app.plak.playback.AutoplayPlanner.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayPlannerTest {
    private var now = 1_000_000L
    private val planner = AutoplayPlanner(clock = { now })

    private fun song(id: String) = Song(id, "t$id", "a", null, null, null)
    private fun page(vararg ids: String, continuation: String? = null) = RadioPage(ids.map(::song), continuation)

    private fun queue(
        ids: List<String>,
        current: Int = ids.lastIndex,
        generation: Long = 1,
        repeatOff: Boolean = true,
        enabled: Boolean = true,
        active: Boolean = true,
    ) = AutoplayPlanner.Queue(generation, ids, current, repeatOff, enabled, active)

    private fun start(q: AutoplayPlanner.Queue): Action.StartRadio = planner.evaluate(q) as Action.StartRadio

    @Test
    fun `single song queue starts its radio at once, seeded by that song`() {
        val action = start(queue(listOf("seed")))
        assertEquals("seed", action.seedVideoId)
    }

    @Test
    fun `seed is the last song of the queue`() {
        val action = start(queue(listOf("a", "b", "c"), current = 1))
        assertEquals("c", action.seedVideoId)
    }

    @Test
    fun `nothing happens with three or more songs left`() {
        assertEquals(Action.None(Reason.ENOUGH_SONGS), planner.evaluate(queue(listOf("a", "b", "c", "d"), current = 0)))
        assertTrue(planner.evaluate(queue(listOf("a", "b", "c", "d"), current = 1)) is Action.StartRadio)
    }

    @Test
    fun `nothing happens when disabled, repeating, empty or inactive`() {
        assertEquals(Action.None(Reason.DISABLED), planner.evaluate(queue(listOf("a"), enabled = false)))
        assertEquals(Action.None(Reason.REPEAT_ON), planner.evaluate(queue(listOf("a"), repeatOff = false)))
        assertEquals(Action.None(Reason.EMPTY), planner.evaluate(queue(emptyList(), current = -1)))
        assertEquals(Action.None(Reason.INACTIVE), planner.evaluate(queue(listOf("a"), active = false)))
    }

    @Test
    fun `only one request at a time`() {
        start(queue(listOf("a")))
        assertEquals(Action.None(Reason.IN_FLIGHT), planner.evaluate(queue(listOf("a"))))
    }

    @Test
    fun `appends only new songs, never the seed, without duplicates`() {
        val q = queue(listOf("x", "seed"))
        val action = start(q)
        val outcome = planner.onPage(action.requestId, page("seed", "x", "n1", "n2", "n1", "n3", continuation = "c1"), q)
        outcome as Outcome.Append
        assertEquals(listOf("n1", "n2", "n3"), outcome.songs.map { it.videoId })
        assertEquals(6, outcome.fetched)
        assertTrue(outcome.hasMore)
        assertFalse(outcome.exhausted)
    }

    @Test
    fun `seed is not appended even if the user removed it from the queue`() {
        val action = start(queue(listOf("a", "seed")))
        val outcome = planner.onPage(action.requestId, page("seed", "n1", continuation = "c"), queue(listOf("a")))
        assertEquals(listOf("n1"), (outcome as Outcome.Append).songs.map { it.videoId })
    }

    @Test
    fun `continues the radio of this queue, dropping repeats of earlier pages`() {
        val first = start(queue(listOf("seed")))
        planner.onPage(first.requestId, page("seed", "n1", "n2", continuation = "c1"), queue(listOf("seed")))
        val q = queue(listOf("seed", "n1", "n2"), current = 1)
        val next = planner.evaluate(q) as Action.ContinueRadio
        assertEquals("c1", next.continuation)
        assertEquals("seed", next.seedVideoId)
        val outcome = planner.onPage(next.requestId, page("n2", "n1", "n3", continuation = "c2"), q) as Outcome.Append
        assertEquals(listOf("n3"), outcome.songs.map { it.videoId })
    }

    @Test
    fun `a replaced queue starts a new radio and drops the old result`() {
        val old = start(queue(listOf("a"), generation = 1))
        val fresh = start(queue(listOf("b"), generation = 2))
        assertEquals("b", fresh.seedVideoId)
        assertEquals(Outcome.Discarded("superseded"), planner.onPage(old.requestId, page("a", "n1"), queue(listOf("b"), generation = 2)))
        val outcome = planner.onPage(fresh.requestId, page("b", "m1", continuation = "c"), queue(listOf("b"), generation = 2))
        assertEquals(listOf("m1"), (outcome as Outcome.Append).songs.map { it.videoId })
    }

    @Test
    fun `result arriving after the queue was replaced is discarded`() {
        val action = start(queue(listOf("a"), generation = 1))
        val outcome = planner.onPage(action.requestId, page("a", "n1"), queue(listOf("z"), generation = 2))
        assertEquals(Outcome.Discarded("queue replaced"), outcome)
    }

    @Test
    fun `result arriving after autoplay was turned off or repeat turned on is discarded`() {
        var action = start(queue(listOf("a")))
        assertEquals(Outcome.Discarded("autoplay turned off"), planner.onPage(action.requestId, page("a", "n1"), queue(listOf("a"), enabled = false)))
        action = start(queue(listOf("a")))
        assertEquals(Outcome.Discarded("repeat turned on"), planner.onPage(action.requestId, page("a", "n1"), queue(listOf("a"), repeatOff = false)))
        // Nothing is left in flight.
        assertTrue(planner.evaluate(queue(listOf("a"))) is Action.StartRadio)
    }

    @Test
    fun `continuation of an old queue is not used for a new one`() {
        val first = start(queue(listOf("a"), generation = 1))
        planner.onPage(first.requestId, page("a", "n1", continuation = "c1"), queue(listOf("a"), generation = 1))
        val action = planner.evaluate(queue(listOf("b"), generation = 2))
        assertEquals("b", (action as Action.StartRadio).seedVideoId)
    }

    @Test
    fun `exhausted radio stops autoplay until the queue changes`() {
        val q = queue(listOf("a", "b"))
        val action = start(q)
        val outcome = planner.onPage(action.requestId, page("b", "a"), q) as Outcome.Append
        assertTrue(outcome.songs.isEmpty())
        assertTrue(outcome.exhausted)
        assertEquals(Action.None(Reason.EXHAUSTED), planner.evaluate(q))
        assertEquals(Action.None(Reason.EXHAUSTED), planner.evaluate(q.copy(currentIndex = 0)))
        // The user adds a song: a new radio seeded by it.
        val edited = start(queue(listOf("a", "b", "u")))
        assertEquals("u", edited.seedVideoId)
    }

    @Test
    fun `a radio with no continuation but new songs is not exhausted`() {
        val q = queue(listOf("a"))
        val action = start(q)
        val outcome = planner.onPage(action.requestId, page("a", "n1"), q) as Outcome.Append
        assertFalse(outcome.exhausted)
        assertFalse(outcome.hasMore)
        // Next time: a new radio seeded by the last song.
        assertEquals("n1", start(queue(listOf("a", "n1"))).seedVideoId)
    }

    @Test
    fun `pages with only repeats end the radio after a bounded number`() {
        val q = queue(listOf("seed", "n1"))
        val first = start(queue(listOf("seed")))
        planner.onPage(first.requestId, page("seed", "n1", continuation = "c1"), queue(listOf("seed")))
        var requests = 0
        while (true) {
            val action = planner.evaluate(q)
            if (action !is Action.ContinueRadio) {
                assertEquals(Action.None(Reason.EXHAUSTED), action)
                break
            }
            requests++
            assertTrue("too many requests", requests <= AutoplayPlanner.MAX_EMPTY_PAGES)
            planner.onPage(action.requestId, page("n1", "seed", continuation = "more"), q)
        }
        assertEquals(AutoplayPlanner.MAX_EMPTY_PAGES, requests)
    }

    @Test
    fun `failure backs off for 15 seconds`() {
        val q = queue(listOf("a"))
        val action = start(q)
        val outcome = planner.onFailure(action.requestId) as Outcome.Failed
        assertEquals(now + 15_000L, outcome.retryAt)
        assertEquals(1, outcome.failuresInARow)
        assertEquals(Action.None(Reason.BACKOFF), planner.evaluate(q))
        now += 14_999
        assertEquals(Action.None(Reason.BACKOFF), planner.evaluate(q))
        now += 1
        val retry = start(q)
        planner.onPage(retry.requestId, page("a", "n1", continuation = "c"), q)
        assertEquals(0, planner.failuresInARow)
    }

    @Test
    fun `failed continuation is retried, then the radio restarts from the last song`() {
        val first = start(queue(listOf("seed")))
        planner.onPage(first.requestId, page("seed", "n1", continuation = "c1"), queue(listOf("seed")))
        val q = queue(listOf("seed", "n1"))
        val c1 = planner.evaluate(q) as Action.ContinueRadio
        planner.onFailure(c1.requestId)
        now += 15_000
        val c2 = planner.evaluate(q) as Action.ContinueRadio
        assertEquals("c1", c2.continuation)
        planner.onFailure(c2.requestId)
        now += 15_000
        assertEquals("n1", start(q).seedVideoId)
    }

    @Test
    fun `stale failure and cancellation are ignored`() {
        val old = start(queue(listOf("a"), generation = 1))
        val fresh = start(queue(listOf("b"), generation = 2))
        assertEquals(Outcome.Discarded("superseded"), planner.onFailure(old.requestId))
        planner.onCancelled(old.requestId)
        assertEquals(Action.None(Reason.IN_FLIGHT), planner.evaluate(queue(listOf("b"), generation = 2)))
        planner.onCancelled(fresh.requestId)
        assertTrue(planner.evaluate(queue(listOf("b"), generation = 2)) is Action.StartRadio)
    }

    private val downloaded = (1..15).map { song("d$it") }

    @Test
    fun `offline failure fills the queue once with downloaded songs not yet queued`() {
        val q = queue(listOf("a", "d1", "d2"), current = 1)
        val request = start(q)
        val failed = planner.onFailure(request.requestId, offline = true) as Outcome.Failed
        assertTrue(failed.fillFromDownloads)
        val fill = planner.onDownloadedSongs(request.requestId, downloaded, q, kotlin.random.Random(7)) as Outcome.AppendOffline
        assertEquals(10, fill.songs.size)
        assertEquals(13, fill.available)
        assertTrue(fill.songs.none { it.videoId in q.videoIds })
        assertEquals(fill.songs.size, fill.songs.map { it.videoId }.toSet().size)
        // Shuffled, not in the downloads' order.
        assertTrue(fill.songs.map { it.videoId } != downloaded.filter { it.videoId !in q.videoIds }.take(10).map { it.videoId })
        // Once per failure.
        assertEquals(Outcome.Discarded("superseded"), planner.onDownloadedSongs(request.requestId, downloaded, q, kotlin.random.Random(7)))
    }

    @Test
    fun `no fill after an online failure, for a replaced queue or when the queue is no longer low`() {
        val q = queue(listOf("a"))
        val online = start(q)
        assertFalse((planner.onFailure(online.requestId, offline = false) as Outcome.Failed).fillFromDownloads)
        assertEquals(Outcome.Discarded("superseded"), planner.onDownloadedSongs(online.requestId, downloaded, q, kotlin.random.Random(1)))

        now += AutoplayPlanner.FAILURE_BACKOFF_MS
        val second = start(q)
        planner.onFailure(second.requestId, offline = true)
        assertEquals(
            Outcome.Discarded("queue replaced"),
            planner.onDownloadedSongs(second.requestId, downloaded, queue(listOf("x"), generation = 2), kotlin.random.Random(1)),
        )

        now += AutoplayPlanner.FAILURE_BACKOFF_MS
        val third = start(q)
        planner.onFailure(third.requestId, offline = true)
        assertEquals(
            Outcome.Discarded("enough songs"),
            planner.onDownloadedSongs(third.requestId, downloaded, queue(listOf("a", "b", "c", "e"), current = 0), kotlin.random.Random(1)),
        )
    }

    @Test
    fun `after an offline fill the radio resumes from the queue's new end`() {
        val q = queue(listOf("a"))
        val request = start(q)
        planner.onFailure(request.requestId, offline = true)
        val fill = planner.onDownloadedSongs(request.requestId, downloaded.take(2), q, kotlin.random.Random(3)) as Outcome.AppendOffline
        val extended = queue(listOf("a") + fill.songs.map { it.videoId }, current = 0)
        assertEquals(Action.None(Reason.BACKOFF), planner.evaluate(extended))
        now += AutoplayPlanner.FAILURE_BACKOFF_MS
        assertEquals(extended.videoIds.last(), start(extended).seedVideoId)
    }
}

class QueueIdentityTest {
    @Test
    fun `edits keep the generation, replacements change it`() {
        val identity = QueueIdentity()
        assertFalse(identity.update(emptyList()))
        assertTrue(identity.update(listOf("u1")))
        val first = identity.generation
        assertFalse(identity.update(listOf("u1", "u2", "u3"))) // appended
        assertFalse(identity.update(listOf("u3", "u1"))) // removed and moved
        assertFalse(identity.update(listOf("u3", "u1"))) // idempotent
        assertEquals(first, identity.generation)
        assertTrue(identity.update(listOf("v1", "v2"))) // replaced
        assertTrue(identity.update(emptyList())) // cleared
        assertTrue(identity.update(listOf("w1"))) // new queue
        assertEquals(first + 3, identity.generation)
    }
}
