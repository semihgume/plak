package app.plak.downloads

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The wake as Android's job scheduler holds it. */
@RunWith(RobolectricTestRunner::class)
class JobWakeSchedulerTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val now = 1_000_000L
    private val work = WakePlanner.Work(1, emptyList(), waitingForSpace = false, serviceRunning = false)

    private fun pending(): JobInfo? = jobs.getPendingJob(JobWakeScheduler.JOB_ID)

    @Test
    fun theWakeIsAPersistedJobWithTheNetworkItNeedsAndGoesAwayWhenNothingIsLeft() {
        val scheduler = JobWakeScheduler(context) { now }
        scheduler.update(WakePlanner.Wake(unmetered = false, storageNotLow = false, notBeforeMs = now), work)
        val any = pending()!!
        assertTrue(any.isPersisted)
        @Suppress("DEPRECATION")
        assertEquals(JobInfo.NETWORK_TYPE_ANY, any.networkType)
        assertEquals(0L, any.minLatencyMillis)
        assertEquals(DownloadWakeJob::class.java.name, any.service.className)

        scheduler.update(WakePlanner.Wake(unmetered = true, storageNotLow = true, notBeforeMs = now + 60_000), work)
        val wifi = pending()!!
        @Suppress("DEPRECATION")
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, wifi.networkType)
        assertTrue(wifi.isRequireStorageNotLow)
        assertEquals(60_000L, wifi.minLatencyMillis)

        // A new process reads what is scheduled instead of scheduling it again.
        val fresh = JobWakeScheduler(context) { now }
        fresh.update(null, WakePlanner.Work.NONE)
        assertNull(pending())
    }

    @Test
    fun afterTheJobEndedTheWakeIsScheduledAgain() {
        val scheduler = JobWakeScheduler(context) { now }
        val wake = WakePlanner.Wake(unmetered = false, storageNotLow = false, notBeforeMs = now)
        scheduler.update(wake, work)
        jobs.cancel(JobWakeScheduler.JOB_ID) // as the system drops a finished job
        scheduler.jobEnded()
        scheduler.update(wake, work)
        assertEquals(JobWakeScheduler.JOB_ID, pending()!!.id)
    }
}
