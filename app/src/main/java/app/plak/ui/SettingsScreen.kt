package app.plak.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.diagnostics.BuildInfo
import app.plak.diagnostics.LogEntry
import app.plak.innertube.LogLevel
import app.plak.innertube.SelfTest
import app.plak.playback.PlayerUiState
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Settings: playback toggles, then Diagnostics (what the app is using, the last error, a
 * self-test and the event log, with "copy report" for bug reports).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    info: BuildInfo,
    lastError: LogEntry?,
    selfTest: SelfTestUiState,
    entries: List<LogEntry>,
    player: PlayerUiState,
    normalizeLoudness: Boolean,
    onNormalizeLoudnessChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onRunSelfTest: () -> Unit,
    /** Copies the report; returns true when the app should confirm it (the system does on Android 13+). */
    onCopyReport: () -> Boolean,
    onClearLog: () -> Unit,
    onTogglePlayPause: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedText = stringResource(R.string.report_copied)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (player.hasMedia) MiniPlayer(player, onTogglePlayPause)
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item { SectionHeader(stringResource(R.string.settings_playback), divider = false) }
            item {
                SwitchRow(
                    title = stringResource(R.string.normalize_loudness),
                    summary = stringResource(R.string.normalize_loudness_summary),
                    checked = normalizeLoudness,
                    onCheckedChange = onNormalizeLoudnessChange,
                )
            }

            item { SectionHeader(stringResource(R.string.diagnostics)) }
            item {
                Text(
                    stringResource(R.string.diagnostics_privacy),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            item {
                InfoRow(
                    stringResource(R.string.diag_app_version),
                    stringResource(R.string.diag_app_version_value, info.appVersion, info.buildType),
                )
            }
            item {
                InfoRow(
                    stringResource(R.string.diag_android),
                    stringResource(R.string.diag_android_value, info.androidRelease, info.sdkInt),
                )
            }
            item { InfoRow(stringResource(R.string.diag_device), "${info.manufacturer} ${info.model}") }
            item { InfoRow(stringResource(R.string.diag_identities), info.playbackIdentities.joinToString(", ")) }
            item {
                InfoRow(
                    stringResource(R.string.diag_last_error),
                    lastError?.let { "${formatTime(it.timeMs)} · ${it.tag}: ${it.message}" }
                        ?: stringResource(R.string.diag_no_error),
                    valueColor = if (lastError != null) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
            }

            item { SectionHeader(stringResource(R.string.selftest)) }
            selfTestSection(selfTest, onRunSelfTest)

            item { SectionHeader(stringResource(R.string.event_log)) }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = {
                        if (onCopyReport()) scope.launch { snackbarHostState.showSnackbar(copiedText) }
                    }) { Text(stringResource(R.string.copy_report)) }
                    OutlinedButton(onClick = onClearLog) { Text(stringResource(R.string.clear_log)) }
                }
            }
            if (entries.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.event_log_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            items(entries.asReversed(), key = { it.id }) { LogRow(it) }
        }
    }
}

private fun LazyListScope.selfTestSection(state: SelfTestUiState, onRun: () -> Unit) {
    item {
        Text(
            stringResource(R.string.selftest_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    item {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onRun, enabled = !state.running) {
                Text(stringResource(if (state.running) R.string.selftest_running else R.string.selftest_run))
            }
            if (state.running) {
                Box(Modifier.width(12.dp))
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
    }
    if (state.running || state.results.isNotEmpty()) {
        items(SelfTest.Step.entries, key = { "selftest-${it.name}" }) { step ->
            SelfTestRow(step, state.results.firstOrNull { it.step == step }, state.running)
        }
    }
}

@Composable
private fun SelfTestRow(step: SelfTest.Step, result: SelfTest.Result?, running: Boolean) {
    val name = stringResource(
        when (step) {
            SelfTest.Step.VISITOR_DATA -> R.string.selftest_step_visitor
            SelfTest.Step.SEARCH -> R.string.selftest_step_search
            SelfTest.Step.RESOLVE -> R.string.selftest_step_resolve
            SelfTest.Step.RANGE_START -> R.string.selftest_step_range_start
            SelfTest.Step.RANGE_END -> R.string.selftest_step_range_end
        },
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            when {
                result != null -> {
                    val (label, color) = when (result.outcome) {
                        SelfTest.Outcome.PASSED -> stringResource(R.string.selftest_passed) to MaterialTheme.colorScheme.primary
                        SelfTest.Outcome.FAILED -> stringResource(R.string.selftest_failed) to MaterialTheme.colorScheme.error
                        SelfTest.Outcome.SKIPPED -> stringResource(R.string.selftest_skipped) to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        stringResource(R.string.selftest_duration, result.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Box(Modifier.width(8.dp))
                    Text(label, style = MaterialTheme.typography.labelLarge, color = color)
                }
                running -> Text("…", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (result != null) {
            Text(
                result.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // The row handles the toggle, so the switch itself is display-only.
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SectionHeader(text: String, divider: Boolean = true) {
    Column {
        if (divider) HorizontalDivider(Modifier.padding(top = 8.dp))
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor)
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val color = when (entry.level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.error
        LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
        LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
        LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        "${formatTime(entry.timeMs)} ${entry.level.letter} ${entry.tag}: ${entry.message}",
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = color,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

/** Local date and time as the device formats it; the copied report uses UTC instead. */
private fun formatTime(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(ms))
