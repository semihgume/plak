package app.plak.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.diagnostics.BuildInfo
import app.plak.diagnostics.DiagnosticsReport
import app.plak.diagnostics.EventLog
import app.plak.diagnostics.LogEntry
import app.plak.diagnostics.SelfTestRun
import app.plak.innertube.ClientProfile
import app.plak.innertube.InnerTube
import app.plak.innertube.SelfTest
import app.plak.settings.AudioQualitySettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SelfTestUiState(
    val running: Boolean = false,
    /** Results of the current run so far, or of the last finished run. */
    val results: List<SelfTest.Result> = emptyList(),
    val lastRun: SelfTestRun? = null,
)

class DiagnosticsViewModel(
    private val innerTube: InnerTube,
    private val log: EventLog,
    val buildInfo: BuildInfo,
    private val clock: () -> Long = System::currentTimeMillis,
    private val audioQuality: () -> AudioQualitySettings = { AudioQualitySettings.DEFAULT },
    private val isMetered: () -> Boolean = { false },
) : ViewModel() {
    val entries: StateFlow<List<LogEntry>> = log.entries
    val lastError: StateFlow<LogEntry?> = log.lastError

    private val _selfTest = MutableStateFlow(SelfTestUiState())
    val selfTest: StateFlow<SelfTestUiState> = _selfTest.asStateFlow()

    fun runSelfTest() {
        if (_selfTest.value.running) return
        _selfTest.update { it.copy(running = true, results = emptyList()) }
        viewModelScope.launch {
            try {
                // The quality playback would ask for now, so the test covers what is in use.
                val quality = audioQuality().wanted(isMetered())
                val results = innerTube.runSelfTest(quality) { result ->
                    _selfTest.update { it.copy(results = it.results + result) }
                }
                _selfTest.update { it.copy(results = results, lastRun = SelfTestRun(clock(), results)) }
            } finally {
                _selfTest.update { it.copy(running = false) }
            }
        }
    }

    fun clearLog() = log.clear()

    fun report(): String = DiagnosticsReport.format(
        info = buildInfo,
        lastError = lastError.value,
        selfTest = _selfTest.value.lastRun,
        entries = entries.value,
        nowMs = clock(),
        audioQuality = describeAudioQuality(audioQuality(), isMetered()),
    )

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                val container = app.container
                DiagnosticsViewModel(
                    container.innerTube, AppLog.events, readBuildInfo(app),
                    audioQuality = { container.settings.audioQuality.value },
                    isMetered = container.meteredNetwork::isMetered,
                )
            }
        }

        /** E.g. `Wi-Fi high, mobile data low; now low (mobile data)`. */
        fun describeAudioQuality(settings: AudioQualitySettings, metered: Boolean): String =
            "${settings.describe()}; now ${settings.wanted(metered).label} (${if (metered) "mobile data" else "Wi-Fi"})"

        fun readBuildInfo(context: Context): BuildInfo {
            val pm = context.packageManager
            val pkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return BuildInfo(
                appVersion = "${pkg.versionName} (${PackageInfoCompat.getLongVersionCode(pkg)})",
                buildType = if (debuggable) "debug" else "release",
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                playbackIdentities = ClientProfile.PLAYBACK.map { "${it.clientName} ${it.clientVersion}" },
            )
        }
    }
}
