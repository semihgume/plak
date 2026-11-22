package app.plak.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.plak.PlakApp
import app.plak.playback.PlayerConnection
import app.plak.ui.theme.PlakTheme

/** The only activity. The UI itself is [AppRoot]; this owns the player connection and permissions. */
class MainActivity : ComponentActivity() {
    private lateinit var playerConnection: PlayerConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as PlakApp).container
        playerConnection = PlayerConnection(this, container.sleepTimer)
        // A new app language recreates the activity; requests to the service follow it.
        container.applyLocale(resources.configuration)
        val settings = container.settings
        setContent {
            PlakTheme {
                val context = LocalContext.current
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { /* Playback works either way; media notifications are exempt on most devices. */ }
                AppRoot(
                    playerConnection = playerConnection,
                    settings = settings,
                    askForNotificationsOnce = {
                        if (shouldAskForNotifications(context)) {
                            markNotificationsAsked(context)
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    copyReport = { report -> copyReport(context, report) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        playerConnection.connect()
    }

    override fun onStop() {
        playerConnection.disconnect()
        super.onStop()
    }

    private companion object {
        const val PREFS = "ui"
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"

        /** True only on API 33+, without the permission, and if we never asked before. */
        fun shouldAskForNotifications(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED &&
                !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ASKED_NOTIFICATIONS, false)

        fun markNotificationsAsked(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_ASKED_NOTIFICATIONS, true) }

        /** Puts [report] on the clipboard; true when the app should confirm it (Android 13+ shows its own). */
        fun copyReport(context: Context, report: String): Boolean {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
            clipboard.setPrimaryClip(ClipData.newPlainText("Plak diagnostics", report))
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        }
    }
}
