package app.plak.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * The only activity with a UI. The UI itself is [AppRoot]; this owns the player connection and
 * permissions, and hands text shared to the app (forwarded by [ShareTargetActivity]) to the UI.
 */
class MainActivity : ComponentActivity() {
    private lateinit var playerConnection: PlayerConnection

    /** Shared texts not yet taken by the UI; each is taken once. */
    private val sharedTexts = Channel<String>(Channel.BUFFERED)
    private val sharedTextFlow = sharedTexts.receiveAsFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as PlakApp).container
        playerConnection = PlayerConnection(this, container.sleepTimer)
        // A new app language recreates the activity; requests to the service follow it.
        container.applyLocale(resources.configuration)
        val settings = container.settings
        // Only a fresh start carries a new share: after a rotation or a process restart the
        // intent is the old one, already handled.
        if (savedInstanceState == null) takeSharedText(intent)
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
                    sharedTexts = sharedTextFlow,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeSharedText(intent)
    }

    private fun takeSharedText(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        // Reopened from the recent apps: the task's first intent again, a share already handled.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        // Taken once: the activity's intent keeps no share to repeat.
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.action = Intent.ACTION_MAIN
        sharedTexts.trySend(text.orEmpty())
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
