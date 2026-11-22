package app.plak.downloads

/**
 * When the system should bring Plak back to finish its downloads, and when the job that does so
 * is done. Pure; tested on the JVM. [DownloadWakeJob] carries it out.
 *
 * A job with a network constraint is kept scheduled while songs are still to be downloaded, so
 * that after a process death, a reboot or an update the system starts Plak again as soon as the
 * required network is there. With nothing left, nothing stays scheduled.
 */
object WakePlanner {

    /** What is left of the downloads right now. */
    data class Work(
        /** Downloads queued, running or restarting. */
        val runnable: Int,
        /** When each download waiting for its next automatic attempt becomes due (wall clock). */
        val retryDueAtMs: List<Long>,
        /** Downloads are held because the phone is short of free space ([FreeSpacePolicy]). */
        val waitingForSpace: Boolean,
        /** The download service keeps the process alive now. */
        val serviceRunning: Boolean,
    ) {
        val pending: Int get() = runnable + retryDueAtMs.size

        companion object {
            val NONE = Work(0, emptyList(), waitingForSpace = false, serviceRunning = false)
        }
    }

    /** A scheduled wake: its network, whether it waits for the system's "storage not low", and its earliest time. */
    data class Wake(val unmetered: Boolean, val storageNotLow: Boolean, val notBeforeMs: Long)

    /**
     * The wake to keep scheduled for [work], or null when nothing should wake Plak.
     *
     * - Waiting for free space: wake when the system says storage is not low, but not before
     *   [SPACE_RECHECK_MS] (the system's threshold and [FreeSpacePolicy]'s floor differ).
     * - The download service runs: it keeps the process; a wake after [SAFETY_NET_MS] only
     *   covers the process dying under it.
     * - Something can run: wake as soon as the network is there.
     * - Only retries are waiting: wake when the first one is due.
     *
     * @param notBeforeMs no earlier than this (after a job that could not make progress).
     */
    fun plan(work: Work, wifiOnly: Boolean, nowMs: Long, notBeforeMs: Long = 0L): Wake? {
        if (work.pending == 0) return null
        val due = when {
            work.waitingForSpace -> nowMs + SPACE_RECHECK_MS
            work.serviceRunning -> nowMs + SAFETY_NET_MS
            work.runnable > 0 -> nowMs
            else -> maxOf(nowMs, work.retryDueAtMs.min())
        }
        return Wake(unmetered = wifiOnly, storageNotLow = work.waitingForSpace, notBeforeMs = maxOf(due, notBeforeMs))
    }

    /**
     * Whether the scheduled wake ([current], null when none) must be replaced by [wanted]. A
     * wake that comes earlier than needed is kept: waking early does no harm (the job sees what
     * is left and ends), while rescheduling on every change would be churn.
     */
    fun needsReschedule(current: Wake?, wanted: Wake?): Boolean = when {
        wanted == null -> current != null
        current == null -> true
        current.unmetered != wanted.unmetered || current.storageNotLow != wanted.storageNotLow -> true
        else -> wanted.notBeforeMs < current.notBeforeMs - TOLERANCE_MS
    }

    /** What the running job does next. */
    sealed interface Step {
        data object Continue : Step

        /**
         * End the job; the next wake is planned again, no earlier than [notBeforeDelayMs] from
         * now. [finishArtwork]: the audio is done, give the kept artwork a moment to finish first.
         */
        data class End(val why: String, val notBeforeDelayMs: Long = 0L, val finishArtwork: Boolean = false) : Step
    }

    /**
     * One look by the running job at [work]. It stays while downloads run (that is what keeps
     * the process alive) and ends when the service took over, when it would only wait (for space,
     * or a retry more than [KEEP_FOR_RETRY_MS] away), when nothing is left, or when downloads
     * could not run for [STALL_MS] although the system saw the network (Media3 also wants it
     * validated).
     *
     * @param stalledForMs how long downloads have been unable to run, 0 if they can.
     */
    fun step(work: Work, nowMs: Long, stalledForMs: Long): Step = when {
        work.serviceRunning -> Step.End("the download service took over")
        work.waitingForSpace -> Step.End("waiting for free space")
        work.pending == 0 -> Step.End("nothing left to download", finishArtwork = true)
        work.runnable == 0 && work.retryDueAtMs.min() - nowMs > KEEP_FOR_RETRY_MS -> Step.End("waiting to retry")
        stalledForMs >= STALL_MS -> Step.End("downloads cannot run on this network", notBeforeDelayMs = STALL_MS)
        else -> Step.Continue
    }

    const val SPACE_RECHECK_MS = 30 * 60_000L
    const val SAFETY_NET_MS = 15 * 60_000L
    const val KEEP_FOR_RETRY_MS = 60_000L
    const val STALL_MS = 2 * 60_000L
    const val TOLERANCE_MS = 60_000L
}
