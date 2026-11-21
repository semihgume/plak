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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.max
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.plak.PlakApp
import app.plak.R
import app.plak.innertube.Song
import app.plak.playback.PlayerConnection
import app.plak.ui.theme.PlakTheme
import kotlinx.coroutines.launch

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
                val resources = LocalResources.current
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { /* Playback works either way; media notifications are exempt on most devices. */ }
                val askForNotificationsOnce = {
                    if (shouldAskForNotifications(context)) {
                        markNotificationsAsked(context)
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                // Hoisted screen state until a navigation library arrives with bottom navigation.
                // The player and its queue are layers over the search or settings screen.
                var showSettings by rememberSaveable { mutableStateOf(false) }
                var showPlayer by rememberSaveable { mutableStateOf(false) }
                var showQueue by rememberSaveable { mutableStateOf(false) }
                // Each handler is enabled only while its screen is the top one, so on the search
                // screen back stays the system's (predictive back-to-home).
                BackHandler(enabled = showSettings && !showPlayer) { showSettings = false }
                BackHandler(enabled = showPlayer && !showQueue) { showPlayer = false }
                BackHandler(enabled = showPlayer && showQueue) { showQueue = false }

                // Close the player when the queue ends. Only on a change from "has media": after a
                // rotation the state starts empty until the controller reconnects.
                var hadMedia by remember { mutableStateOf(false) }
                LaunchedEffect(playerState.hasMedia) {
                    if (hadMedia && !playerState.hasMedia) {
                        showPlayer = false
                        showQueue = false
                    }
                    hadMedia = playerState.hasMedia
                }

                // One snackbar for the whole app, so a message shows once whichever screen is on
                // top. Messages are launched outside the effect that triggers them: consuming the
                // error changes the effect's key, which would otherwise cancel the snackbar.
                val snackbar = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                val showMessage: (String) -> Unit = { text ->
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(text)
                    }
                }
                val error = playerState.error
                LaunchedEffect(error?.id) {
                    if (error != null) {
                        playerConnection.consumeError(error.id)
                        showMessage(resources.getString(R.string.playback_error, error.message))
                    }
                }
                val playNext: (Song) -> Unit = { song ->
                    askForNotificationsOnce()
                    playerConnection.playNext(song)
                    showMessage(resources.getString(R.string.playing_next, song.title))
                }
                val addToQueue: (Song) -> Unit = { song ->
                    askForNotificationsOnce()
                    playerConnection.addToQueue(song)
                    showMessage(resources.getString(R.string.added_to_queue, song.title))
                }

                val miniPlayerHost = remember {
                    MiniPlayerHost(onOpen = { showPlayer = true }, onNext = playerConnection::skipNext)
                }

                // Keeps the search screen's own state (list scroll) while settings is open.
                val screens = rememberSaveableStateHolder()

                CompositionLocalProvider(LocalMiniPlayerHost provides miniPlayerHost) {
                    Box(Modifier.fillMaxSize()) {
                        // Screens under the player are hidden from accessibility services.
                        Box(Modifier.fillMaxSize().then(if (showPlayer) Modifier.clearAndSetSemantics {} else Modifier)) {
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
                                            askForNotificationsOnce()
                                            playerConnection.play(song)
                                        },
                                        onPlayNext = playNext,
                                        onAddToQueue = addToQueue,
                                        onTogglePlayPause = playerConnection::togglePlayPause,
                                        onOpenSettings = { showSettings = true },
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = showPlayer,
                            enter = slideInVertically { it },
                            exit = slideOutVertically { it },
                        ) {
                            PlayerScreen(
                                state = playerState,
                                onCollapse = { showPlayer = false },
                                onOpenQueue = { showQueue = true },
                                onTogglePlayPause = playerConnection::togglePlayPause,
                                onSkipPrevious = playerConnection::skipPrevious,
                                onSkipNext = playerConnection::skipNext,
                                onSeek = playerConnection::seekTo,
                                onShuffleUpcoming = {
                                    playerConnection.shuffleUpcoming()
                                    showMessage(resources.getString(R.string.shuffled_upcoming))
                                },
                                onCycleRepeat = playerConnection::cycleRepeat,
                                modifier = if (showQueue) Modifier.clearAndSetSemantics {} else Modifier,
                            )
                        }

                        AnimatedVisibility(
                            visible = showPlayer && showQueue,
                            enter = slideInVertically { it },
                            exit = slideOutVertically { it },
                        ) {
                            QueueScreen(
                                state = playerState,
                                onBack = { showQueue = false },
                                onSkipTo = playerConnection::skipTo,
                                onRemove = playerConnection::removeAt,
                                onMove = playerConnection::move,
                            )
                        }

                        val snackbarPlacement = if (showPlayer && !showQueue) {
                            // The full player's controls are at the bottom: show it under the
                            // player's header instead of over them.
                            Modifier
                                .align(Alignment.TopCenter)
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .padding(top = PlayerHeaderHeight)
                        } else {
                            // Above the mini player when one is on screen, else above the
                            // navigation bar or the keyboard.
                            val density = LocalDensity.current
                            val miniPlayer = if (showPlayer) 0 else miniPlayerHost.heightPx
                            val bottom = max(
                                with(density) { miniPlayer.toDp() },
                                max(
                                    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                                    WindowInsets.ime.asPaddingValues().calculateBottomPadding(),
                                ),
                            )
                            Modifier.align(Alignment.BottomCenter).padding(bottom = bottom)
                        }
                        SnackbarHost(
                            snackbar,
                            Modifier
                                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                                .then(snackbarPlacement),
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
