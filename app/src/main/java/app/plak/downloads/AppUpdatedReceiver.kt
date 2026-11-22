package app.plak.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.plak.diagnostics.AppLog

/**
 * Runs once after Plak is updated. Its only job is to start the process: the app's
 * [DownloadEngine] then resumes unfinished downloads and makes sure their wake
 * ([DownloadWakeJob]) is scheduled, in case the update dropped it.
 */
class AppUpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        AppLog.i("downloads", "Plak was updated; unfinished downloads go on")
    }
}
