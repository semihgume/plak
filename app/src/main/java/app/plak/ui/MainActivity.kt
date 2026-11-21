package app.plak.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.plak.PlakApp
import app.plak.playback.PlayerConnection
import app.plak.ui.theme.PlakTheme

class MainActivity : ComponentActivity() {
    private lateinit var playerConnection: PlayerConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        playerConnection = PlayerConnection(this)
        setContent {
            PlakTheme {
                val viewModel: SearchViewModel = viewModel(factory = SearchViewModel.Factory)
                val query by viewModel.query.collectAsStateWithLifecycle()
                val searchState by viewModel.state.collectAsStateWithLifecycle()
                val playerState by playerConnection.state.collectAsStateWithLifecycle()
                val context = LocalContext.current
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { /* Playback works either way; media notifications are exempt on most devices. */ }

                // Hoisted screen state until a navigation library arrives with bottom navigation.
                var showSettings by rememberSaveable { mutableStateOf(false) }
                // Only enabled on the settings screen, so back on the search screen stays the
                // system's (predictive back-to-home).
                BackHandler(enabled = showSettings) { showSettings = false }

                // Keeps the search screen's own state (list scroll) while settings is open.
                val screens = rememberSaveableStateHolder()

                if (showSettings) {
                    val diagnostics: DiagnosticsViewModel = viewModel(factory = DiagnosticsViewModel.Factory)
                    val entries by diagnostics.entries.collectAsStateWithLifecycle()
                    val lastError by diagnostics.lastError.collectAsStateWithLifecycle()
                    val selfTest by diagnostics.selfTest.collectAsStateWithLifecycle()
                    val settings = (application as PlakApp).container.settings
                    val normalizeLoudness by settings.normalizeLoudness.collectAsStateWithLifecycle()
                    SettingsScreen(
                        info = diagnostics.buildInfo,
                        lastError = lastError,
                        selfTest = selfTest,
                        entries = entries,
                        player = playerState,
                        normalizeLoudness = normalizeLoudness,
                        onNormalizeLoudnessChange = settings::setNormalizeLoudness,
                        onBack = { showSettings = false },
                        onRunSelfTest = diagnostics::runSelfTest,
                        onCopyReport = { copyReport(context, diagnostics.report()) },
                        onClearLog = diagnostics::clearLog,
                        onTogglePlayPause = playerConnection::togglePlayPause,
                    )
                } else {
                    screens.SaveableStateProvider("search") {
                        SearchScreen(
                            query = query,
                            state = searchState,
                            player = playerState,
                            onQueryChange = viewModel::onQueryChange,
                            onSearch = viewModel::search,
                            onRetry = viewModel::retry,
                            onSongClick = { song ->
                                if (shouldAskForNotifications(context)) {
                                    markNotificationsAsked(context)
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                playerConnection.play(song)
                            },
                            onTogglePlayPause = playerConnection::togglePlayPause,
                            onErrorShown = playerConnection::consumeError,
                            onOpenSettings = { showSettings = true },
                        )
                    }
                }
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
