package app.plak.playback.cache

import app.plak.playback.cache.ReadPlanner.Admission
import app.plak.playback.cache.ReadPlanner.Entry
import app.plak.playback.cache.ReadPlanner.Plan
import app.plak.playback.cache.ReadPlanner.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadPlannerTest {
    private val a = SongRecord(AudioFileId(251, 4_000_000), loudnessDb = 9.3)
    private val b = SongRecord(AudioFileId(140, 5_000_000), loudnessDb = null)

    private fun complete(r: SongRecord) = Entry(r, hasData = true, hasMetadata = true, complete = true)
    private fun partial(r: SongRecord) = Entry(r, hasData = true, hasMetadata = true, complete = false)
    private val untrusted = Entry(null, hasData = true, hasMetadata = false, complete = false)
    private val empty = Entry.EMPTY

    private fun read(plan: Plan) = plan as Plan.Read

    @Test
    fun `a whole song in a cache needs no network`() {
        assertFalse(ReadPlanner.needsResolve(complete(a), empty))
        assertFalse(ReadPlanner.needsResolve(empty, complete(a)))
        assertTrue(ReadPlanner.needsResolve(partial(a), partial(a)))
        assertTrue(ReadPlanner.needsResolve(empty, empty))
    }

    @Test
    fun `the download cache wins and a different playback entry below it is dropped`() {
        val plan = read(ReadPlanner.plan(complete(a), partial(b), resolved = null, served = null))
        assertEquals(Source.DOWNLOAD_CACHE, plan.source)
        assertTrue(plan.useDownloadCache)
        assertTrue(plan.discardPlaybackCache)
        assertEquals(a.file, plan.expected)
        assertEquals(9.3, plan.record!!.loudnessDb!!, 0.0)
        assertFalse(read(ReadPlanner.plan(complete(a), partial(a), null, null)).discardPlaybackCache)
    }

    @Test
    fun `a whole playback entry is read alone unless the download holds the same file`() {
        val same = read(ReadPlanner.plan(partial(a), complete(a), null, null))
        assertEquals(Source.PLAYBACK_CACHE, same.source)
        assertTrue(same.useDownloadCache)
        val other = read(ReadPlanner.plan(partial(b), complete(a), null, null))
        assertFalse(other.useDownloadCache)
        assertFalse(other.discardPlaybackCache)
    }

    @Test
    fun `mismatch found before reading drops the playback entry and skips the download`() {
        val plan = read(ReadPlanner.plan(partial(a), partial(a), resolved = b, served = null))
        assertEquals(Source.NETWORK, plan.source)
        assertFalse(plan.useDownloadCache)
        assertTrue(plan.discardPlaybackCache)
        assertEquals(b.file, plan.expected)
    }

    @Test
    fun `matching partial entries are used`() {
        val plan = read(ReadPlanner.plan(partial(a), partial(a), resolved = a, served = null))
        assertTrue(plan.useDownloadCache)
        assertFalse(plan.discardPlaybackCache)
    }

    @Test
    fun `bytes without a record are never trusted`() {
        assertTrue(read(ReadPlanner.plan(empty, untrusted, resolved = a, served = null)).discardPlaybackCache)
        assertFalse(read(ReadPlanner.plan(untrusted, empty, resolved = a, served = null)).useDownloadCache)
        val offline = read(ReadPlanner.plan(empty, untrusted, resolved = null, served = null))
        assertTrue(offline.discardPlaybackCache)
        assertEquals(null, offline.expected)
        // A record without bytes that names another file is dropped too (its length would bound the read).
        val stale = Entry(a, hasData = false, hasMetadata = true, complete = false)
        assertTrue(read(ReadPlanner.plan(empty, stale, resolved = b, served = null)).discardPlaybackCache)
    }

    @Test
    fun `offline the cached part is served, playback cache first`() {
        val plan = read(ReadPlanner.plan(partial(b), partial(a), resolved = null, served = null))
        assertEquals(Source.CACHE_ONLY_OFFLINE, plan.source)
        assertEquals(a.file, plan.expected)
        assertFalse(plan.useDownloadCache)
        val downloadOnly = read(ReadPlanner.plan(partial(b), empty, resolved = null, served = null))
        assertTrue(downloadOnly.useDownloadCache)
        assertEquals(b.file, downloadOnly.expected)
    }

    @Test
    fun `a later open must serve the file the read started with`() {
        assertTrue(ReadPlanner.plan(empty, partial(a), resolved = b, served = a.file) is Plan.Refuse)
        assertTrue(ReadPlanner.plan(complete(b), empty, resolved = null, served = a.file) is Plan.Refuse)
        assertEquals(a.file, read(ReadPlanner.plan(empty, partial(a), resolved = a, served = a.file)).expected)
        // Nothing known now: the network will be checked against what was served.
        assertEquals(a.file, read(ReadPlanner.plan(empty, empty, resolved = null, served = a.file)).expected)
    }

    @Test
    fun `the network end admits only the expected file into a matching entry`() {
        assertEquals(Admission.Admit(writeRecord = true), ReadPlanner.admit(empty, a, expected = null))
        assertEquals(Admission.Admit(writeRecord = false), ReadPlanner.admit(partial(a), a, expected = a.file))
        // The entry lacks the loudness the network now knows: record it.
        val noLoudness = partial(a.copy(loudnessDb = null))
        assertEquals(Admission.Admit(writeRecord = true), ReadPlanner.admit(noLoudness, a, expected = a.file))

        val unexpected = ReadPlanner.admit(partial(a), b, expected = a.file) as Admission.Refuse
        assertTrue(unexpected.discard)
        val otherEntry = ReadPlanner.admit(partial(a), b, expected = null) as Admission.Refuse
        assertTrue(otherEntry.discard)
        // The cache already holds the network's file; only this read expected another.
        val readOnly = ReadPlanner.admit(partial(b), b, expected = a.file) as Admission.Refuse
        assertFalse(readOnly.discard)
        assertTrue((ReadPlanner.admit(untrusted, a, expected = null) as Admission.Refuse).discard)
    }
}
