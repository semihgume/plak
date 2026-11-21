@file:OptIn(UnstableApi::class)

package app.plak.downloads

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import app.plak.PlakApp
import app.plak.R
import app.plak.diagnostics.AppLog

/**
 * Keeps the process alive (as a `dataSync` foreground service) while songs download or are
 * deleted, with a quiet progress notification. The work itself is [DownloadEngine]'s
 * [DownloadManager]; Media3's [DownloadService] starts and stops this service around it.
 *
 * No [Scheduler]: from Android 12 Media3 does not use one (a job may not start a foreground
 * service), and below that the service simply stays started while it waits for its network.
 * After a process death the engine resumes everything at the next app start.
 */
class PlakDownloadService : DownloadService(
    NOTIFICATION_ID,
    UPDATE_INTERVAL_MS,
    CHANNEL_ID,
    R.string.download_channel_name,
    /* channelDescriptionResourceId = */ 0,
) {
    override fun onCreate() {
        super.onCreate()
        isRunning = true
        AppLog.i(TAG, "download service started")
    }

    override fun onDestroy() {
        isRunning = false
        AppLog.i(TAG, "download service stopped")
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ limits dataSync services to 6 hours a day. Media3 stops the service; the
        // downloads go on while the process lives and resume at the next start otherwise.
        AppLog.w(TAG, "download service reached the system's time limit; stopping it")
        super.onTimeout(startId, fgsType)
    }

    override fun getDownloadManager(): DownloadManager = (application as PlakApp).container.downloadEngine.manager

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        DownloadNotification.build(this, downloads, notMetRequirements)

    companion object {
        /** True while an instance exists. Main thread. */
        @Volatile
        var isRunning = false
            private set

        const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 2001
        private const val UPDATE_INTERVAL_MS = 2_000L
        private const val TAG = "downloads"
    }
}

/** The download service's notification: what is left, overall progress, or what it waits for. */
internal object DownloadNotification {
    fun build(context: Context, downloads: List<Download>, notMetRequirements: Int): Notification {
        val res = context.resources
        val active = downloads.filter { it.state == Download.STATE_DOWNLOADING }
        val waiting = downloads.count {
            it.state == Download.STATE_QUEUED || it.state == Download.STATE_RESTARTING || it.state == Download.STATE_STOPPED
        }
        val left = active.size + waiting
        val builder = NotificationCompat.Builder(context, PlakDownloadService.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_auto_downloads)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp(context))
        val leftText = res.getQuantityString(R.plurals.download_notification_left, left, left)
        when {
            left > 0 && active.isEmpty() && notMetRequirements != 0 -> {
                val wifi = notMetRequirements and Requirements.NETWORK_UNMETERED != 0
                builder.setContentTitle(
                    res.getString(if (wifi) R.string.download_notification_waiting_wifi else R.string.download_notification_waiting_network),
                ).setContentText(leftText)
            }
            left > 0 -> {
                val known = active.map { it.percentDownloaded }.filter { it >= 0f }
                builder.setContentTitle(res.getString(R.string.download_notification_downloading)).setContentText(leftText)
                if (known.isEmpty()) {
                    builder.setProgress(100, 0, true)
                } else {
                    builder.setProgress(100, known.average().toInt().coerceIn(0, 100), false)
                }
            }
            downloads.any { it.state == Download.STATE_REMOVING } ->
                builder.setContentTitle(res.getString(R.string.download_notification_removing))
            else -> builder.setContentTitle(res.getString(R.string.download_notification_downloading))
        }
        return builder.build()
    }

    private fun openApp(context: Context): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
