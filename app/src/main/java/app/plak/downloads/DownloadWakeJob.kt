@file:OptIn(UnstableApi::class)

package app.plak.downloads

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Brings Plak back to finish its downloads when nothing else runs it: after the process died,
 * after a reboot (the job is persisted), after an update, or when the network it waited for
 * came back while Plak was in the background. Scheduled by [JobWakeScheduler] as
 * [WakePlanner] decides.
 *
 * Starting the process is most of the work: the app's [DownloadEngine] resumes Media3's downloads
 * as it starts. The job then reconciles once ([DownloadEngine.onWoken]) and stays running while
 * downloads run, which is what keeps the process alive and unfrozen: from Android 12 a job may not
 * start the foreground [PlakDownloadService], so while the service is not running this job shows
 * the download notification itself. Regular jobs get about 10 minutes; when the system stops this
 * one, the wake is planned again and the system runs it when its quota allows.
 */
class DownloadWakeJob : JobService() {
    private val scope = MainScope()
    private var running: Job? = null
    private var params: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val engine = (application as PlakApp).container.downloadEngine
        isRunning = true
        this.params = params
        val started = System.currentTimeMillis()
        AppLog.i(TAG, "woken by the system to finish downloads")
        running = scope.launch {
            val end = try {
                work(engine)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "woken downloads failed", e)
                WakePlanner.Step.End("failed")
            }
            AppLog.i(TAG, "wake job done after ${(System.currentTimeMillis() - started) / 1000} s: ${end.why}")
            finish(engine, end.notBeforeDelayMs)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) " (reason ${params.stopReason})" else ""
        AppLog.i(TAG, "wake job stopped by the system$reason; planned again")
        running?.cancel()
        running = null
        this.params = null
        isRunning = false
        val engine = (application as PlakApp).container.downloadEngine
        // After this callback returns: the stopped job is gone by then.
        Handler(Looper.getMainLooper()).post { engine.onWakeJobEnded(0L) }
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        isRunning = false
        DownloadNotification.cancel(this, DownloadNotification.WAKE_ID)
        super.onDestroy()
    }

    private suspend fun work(engine: DownloadEngine): WakePlanner.Step.End {
        engine.onWoken()
        var stalledSince = 0L
        try {
            while (true) {
                val now = System.currentTimeMillis()
                stalledSince = when {
                    engine.manager.notMetRequirements == 0 -> 0L
                    stalledSince == 0L -> now
                    else -> stalledSince
                }
                val work = engine.wakeWork()
                when (val step = WakePlanner.step(work, now, if (stalledSince == 0L) 0L else now - stalledSince)) {
                    WakePlanner.Step.Continue -> {
                        DownloadNotification.post(
                            this,
                            DownloadNotification.WAKE_ID,
                            DownloadNotification.build(this, engine.manager.currentDownloads, engine.manager.notMetRequirements),
                        )
                        delay(TICK_MS)
                    }
                    is WakePlanner.Step.End -> {
                        if (step.finishArtwork) engine.awaitArtwork(ARTWORK_WAIT_MS)
                        return step
                    }
                }
            }
        } finally {
            DownloadNotification.cancel(this, DownloadNotification.WAKE_ID)
        }
    }

    @MainThread
    private fun finish(engine: DownloadEngine, notBeforeDelayMs: Long) {
        val current = params ?: return
        params = null
        running = null
        isRunning = false
        jobFinished(current, false)
        Handler(Looper.getMainLooper()).post { engine.onWakeJobEnded(notBeforeDelayMs) }
    }

    companion object {
        /** True while a wake job runs. Main thread. */
        @Volatile
        var isRunning = false
            private set

        private const val TAG = "downloads"
        private const val TICK_MS = 2_000L
        private const val ARTWORK_WAIT_MS = 60_000L
    }
}

/** Keeps the wake job scheduled as [WakePlanner] plans it. Main thread. */
interface WakeScheduler {
    /** Makes [wanted] (null: nothing) the scheduled wake; [work] is for the event log only. */
    fun update(wanted: WakePlanner.Wake?, work: WakePlanner.Work)

    /** The wake job ended without asking to run again, so nothing is scheduled now. */
    fun jobEnded()
}

/** [WakeScheduler] over Android's [JobScheduler]: one persisted job with a network constraint. */
class JobWakeScheduler(
    private val context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
) : WakeScheduler {
    private val jobs: JobScheduler? = context.getSystemService(JobScheduler::class.java)
    private var current: WakePlanner.Wake? = null
    private var known = false

    override fun update(wanted: WakePlanner.Wake?, work: WakePlanner.Work) {
        val scheduler = jobs ?: return
        if (!known) {
            current = read(scheduler)
            known = true
        }
        if (!WakePlanner.needsReschedule(current, wanted)) return
        try {
            if (wanted == null) {
                scheduler.cancel(JOB_ID)
                current = null
                AppLog.i(TAG, "wake cancelled: no download left")
                return
            }
            val delayMs = (wanted.notBeforeMs - clock()).coerceAtLeast(0L)
            val builder = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadWakeJob::class.java))
                .setRequiredNetworkType(if (wanted.unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setRequiresStorageNotLow(wanted.storageNotLow)
                .setPersisted(true)
                .setExtras(
                    PersistableBundle().apply {
                        putBoolean(KEY_UNMETERED, wanted.unmetered)
                        putBoolean(KEY_STORAGE_NOT_LOW, wanted.storageNotLow)
                        putLong(KEY_NOT_BEFORE, wanted.notBeforeMs)
                    },
                )
            if (delayMs > 0) builder.setMinimumLatency(delayMs)
            if (scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS) {
                current = wanted
                AppLog.i(
                    TAG,
                    "wake scheduled: ${work.runnable} to download, ${work.retryDueAtMs.size} waiting to retry" +
                        (if (work.waitingForSpace) ", waiting for free space" else "") +
                        (if (work.serviceRunning) ", as a safety net while the download service runs" else "") +
                        "; needs ${if (wanted.unmetered) "Wi-Fi (unmetered)" else "any network"}" +
                        (if (delayMs > 0) ", not before ${delayMs / 1000} s" else ""),
                )
            } else {
                known = false
                AppLog.w(TAG, "wake could not be scheduled")
            }
        } catch (e: RuntimeException) {
            known = false
            AppLog.w(TAG, "wake could not be scheduled: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    override fun jobEnded() {
        current = null
        known = true
    }

    private fun read(scheduler: JobScheduler): WakePlanner.Wake? {
        val info = try {
            scheduler.getPendingJob(JOB_ID)
        } catch (e: RuntimeException) {
            null
        } ?: return null
        val extras = info.extras
        return WakePlanner.Wake(
            unmetered = extras.getBoolean(KEY_UNMETERED),
            storageNotLow = extras.getBoolean(KEY_STORAGE_NOT_LOW),
            notBeforeMs = extras.getLong(KEY_NOT_BEFORE),
        )
    }

    companion object {
        /** Plak's only job id. */
        const val JOB_ID = 0x504C01
        private const val TAG = "downloads"
        private const val KEY_UNMETERED = "unmetered"
        private const val KEY_STORAGE_NOT_LOW = "storageNotLow"
        private const val KEY_NOT_BEFORE = "notBefore"
    }
}
