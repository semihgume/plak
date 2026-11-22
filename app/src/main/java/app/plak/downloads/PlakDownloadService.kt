@file:OptIn(UnstableApi::class)

package app.plak.downloads

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
 * No Media3 [Scheduler]: from Android 12 Media3 does not use one (a job may not start a
 * foreground service), and below that the service simply stays started while it waits for its
 * network. What is left when the process dies, the phone restarts or the network comes back while
 * Plak is in the background is finished by [DownloadWakeJob], which the engine keeps scheduled
 * while downloads are unfinished.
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
        // Media3 resumes the manager when the first service of a process is created; a hold for
        // free space must survive that.
        engine.onServiceStateChanged()
    }

    override fun onDestroy() {
        isRunning = false
        AppLog.i(TAG, "download service stopped")
        super.onDestroy()
        engine.onServiceStateChanged()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ limits dataSync services to 6 hours a day. Media3 stops the service; the
        // downloads go on while the process lives, and the wake job (planned again when the
        // service stops) carries them on when Plak is in the background.
        AppLog.w(TAG, "download service reached the system's time limit; stopping it")
        super.onTimeout(startId, fgsType)
    }

    private val engine: DownloadEngine get() = (application as PlakApp).container.downloadEngine

    override fun getDownloadManager(): DownloadManager = engine.manager

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        DownloadNotification.build(this, downloads, notMetRequirements, engine.waitingForSpace.value)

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

/**
 * The download notifications: the service's (and the wake job's, which shows the same while the
 * service cannot run) with what is left, overall progress, or what it waits for; and a one-off
 * notice when downloads stop for lack of free space.
 */
internal object DownloadNotification {
    /** The wake job's copy of the service's notification. */
    const val WAKE_ID = 2002

    /** "Not enough free space"; removed when downloads go on. */
    const val NO_SPACE_ID = 2003

    fun build(context: Context, downloads: List<Download>, notMetRequirements: Int, waitingForSpace: Boolean = false): Notification {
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
            left > 0 && waitingForSpace ->
                builder.setContentTitle(res.getString(R.string.download_notification_no_space)).setContentText(leftText)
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

    /** Tells once that [waiting] downloads wait for free space; the owner may swipe it away. */
    fun buildNoSpace(context: Context, waiting: Int): Notification {
        val res = context.resources
        return NotificationCompat.Builder(context, PlakDownloadService.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_auto_downloads)
            .setContentTitle(res.getString(R.string.download_notification_no_space))
            .setContentText(res.getQuantityString(R.plurals.download_notification_left, waiting, waiting))
            .setStyle(NotificationCompat.BigTextStyle().bigText(res.getString(R.string.download_notification_no_space_text)))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp(context))
            .build()
    }

    /**
     * Posts [notification] under [id] on the downloads channel (created here, as the service may
     * never have run in this process). Without the notification permission nothing is shown.
     */
    fun post(context: Context, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = NotificationManagerCompat.from(context)
        try {
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(PlakDownloadService.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.download_channel_name))
                    .build(),
            )
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            AppLog.w("downloads", "notification not shown: ${e.message}")
        }
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)

    private fun openApp(context: Context): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
