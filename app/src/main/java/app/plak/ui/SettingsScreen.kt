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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.diagnostics.BuildInfo
import app.plak.diagnostics.LogEntry
import app.plak.downloads.StorageUse
import app.plak.innertube.AudioQuality
import app.plak.innertube.SelfTest
import app.plak.settings.AppLanguage
import app.plak.settings.AppSettings
import app.plak.settings.AudioQualitySettings
import kotlinx.coroutines.launch

/** What the Storage section shows. [use] is null until the first figures arrive. */
data class StorageSettingsState(
    val use: StorageUse?,
    val cacheLimitBytes: Long,
    val downloadOnWifiOnly: Boolean,
    val downloadLiked: Boolean,
)

/**
 * Settings: playback toggles, search history, storage (downloads and the cache), the library backup, then
 * Diagnostics (what the app is using, the last error, a self-test, "copy report" for bug reports
 * and a link to the event log, which has its own screen).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    info: BuildInfo,
    lastError: LogEntry?,
    selfTest: SelfTestUiState,
    /** Size of the event log and how many of its entries are errors, for the link's summary. */
    logCount: Int,
    logErrorCount: Int,
    backup: BackupUiState,
    /** The app's language; null where the phone cannot set one per app (before Android 13). */
    language: AppLanguage?,
    onLanguageChange: (AppLanguage) -> Unit,
    autoplay: Boolean,
    onAutoplayChange: (Boolean) -> Unit,
    normalizeLoudness: Boolean,
    onNormalizeLoudnessChange: (Boolean) -> Unit,
    skipSilence: Boolean,
    onSkipSilenceChange: (Boolean) -> Unit,
    /** The equalizer's row (see [EqualizerSettingsRow]), shown in the playback section. */
    equalizerRow: @Composable () -> Unit,
    audioQuality: AudioQualitySettings,
    onWifiAudioQualityChange: (AudioQuality) -> Unit,
    onMobileAudioQualityChange: (AudioQuality) -> Unit,
    keepSearchHistory: Boolean,
    /** Turning it off deletes the kept searches. */
    onKeepSearchHistoryChange: (Boolean) -> Unit,
    storage: StorageSettingsState,
    onCacheLimitChange: (Long) -> Unit,
    onClearCache: () -> Unit,
    onDownloadOnWifiOnlyChange: (Boolean) -> Unit,
    /** Turning it off is confirmed first when [likedDownloadsExist] says something would be deleted. */
    onDownloadLikedChange: (Boolean) -> Unit,
    /** Read when the switch is turned off, not during composition. */
    likedDownloadsExist: () -> Boolean,
    onBack: () -> Unit,
    onRunSelfTest: () -> Unit,
    /** Copies the report; returns true when the app should confirm it (the system does on Android 13+). */
    onCopyReport: () -> Boolean,
    onOpenEventLog: () -> Unit,
    /** Open the system's save dialog for a backup file. */
    onExportBackup: () -> Unit,
    /** Open the system's file picker for a backup to restore. */
    onRestoreBackup: () -> Unit,
    onDismissBackupResult: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedText = stringResource(R.string.report_copied)
    BackupResultDialog(backup, onDismissBackupResult)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = { BackButton(onBack) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (language != null) {
                item { SectionHeader(stringResource(R.string.settings_general), divider = false) }
                item { LanguageRow(language, onLanguageChange) }
            }
            item { SectionHeader(stringResource(R.string.settings_playback), divider = language != null) }
            item {
                SwitchRow(
                    title = stringResource(R.string.autoplay),
                    summary = stringResource(R.string.autoplay_summary),
                    checked = autoplay,
                    onCheckedChange = onAutoplayChange,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.normalize_loudness),
                    summary = stringResource(R.string.normalize_loudness_summary),
                    checked = normalizeLoudness,
                    onCheckedChange = onNormalizeLoudnessChange,
                )
            }
            item {
                SwitchRow(
                    title = stringResource(R.string.skip_silence),
                    summary = stringResource(R.string.skip_silence_summary),
                    checked = skipSilence,
                    onCheckedChange = onSkipSilenceChange,
                )
            }
            item { equalizerRow() }
            audioQualityItems(audioQuality, onWifiAudioQualityChange, onMobileAudioQualityChange)

            item { SectionHeader(stringResource(R.string.settings_search)) }
            item {
                SwitchRow(
                    title = stringResource(R.string.keep_search_history),
                    summary = stringResource(R.string.keep_search_history_summary),
                    checked = keepSearchHistory,
                    onCheckedChange = onKeepSearchHistoryChange,
                )
            }

            storageSection(
                storage, onCacheLimitChange, onClearCache, onDownloadOnWifiOnlyChange, onDownloadLikedChange, likedDownloadsExist,
            )

            item { SectionHeader(stringResource(R.string.settings_library)) }
            item {
                Text(
                    stringResource(R.string.backup_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val busy = backup == BackupUiState.Exporting || backup == BackupUiState.Importing
                    Button(onClick = onExportBackup, enabled = !busy) {
                        Text(stringResource(if (backup == BackupUiState.Exporting) R.string.backup_exporting else R.string.backup_export))
                    }
                    OutlinedButton(onClick = onRestoreBackup, enabled = !busy) {
                        Text(stringResource(if (backup == BackupUiState.Importing) R.string.backup_restoring else R.string.backup_restore))
                    }
                    if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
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
                    lastError?.let { "${formatLogTime(it.timeMs)} · ${it.tag}: ${it.message}" }
                        ?: stringResource(R.string.diag_no_error),
                    valueColor = if (lastError != null) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
            }

            item { SectionHeader(stringResource(R.string.selftest)) }
            selfTestSection(selfTest, onRunSelfTest)

            item { SectionHeader(stringResource(R.string.report_and_log)) }
            item {
                Button(
                    onClick = { if (onCopyReport()) scope.launch { snackbarHostState.showSnackbar(copiedText) } },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) { Text(stringResource(R.string.copy_report)) }
            }
            item {
                LinkRow(
                    title = stringResource(R.string.event_log),
                    summary = eventLogSummary(logCount, logErrorCount),
                    onClick = onOpenEventLog,
                )
            }
        }
    }
}

/** The outcome of a restore, or why a backup or restore failed. */
@Composable
private fun BackupResultDialog(state: BackupUiState, onDismiss: () -> Unit) {
    val (title, body) = when (state) {
        is BackupUiState.Imported -> {
            val items = importSummaryItems(state.result)
            stringResource(R.string.backup_restored_title) to if (items.isEmpty()) {
                stringResource(R.string.backup_restored_nothing)
            } else {
                items.map { (item, count) -> importSummaryLine(item, count) }.joinToString("\n")
            }
        }
        is BackupUiState.Failed -> {
            val title = stringResource(if (state.export) R.string.backup_export_failed else R.string.backup_restore_failed)
            val reason = when {
                state.invalidFile -> stringResource(R.string.backup_invalid_file)
                state.export -> stringResource(R.string.backup_write_error)
                else -> stringResource(R.string.backup_read_error)
            }
            title to if (state.detail.isBlank()) reason else "$reason\n\n${state.detail}"
        }
        else -> return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

@Composable
private fun importSummaryLine(item: ImportSummaryItem, count: Int): String = pluralStringResource(
    when (item) {
        ImportSummaryItem.LIKED_ADDED -> R.plurals.restore_liked_added
        ImportSummaryItem.PLAYLISTS_ADDED -> R.plurals.restore_playlists_added
        ImportSummaryItem.PLAYLISTS_SKIPPED -> R.plurals.restore_playlists_skipped
        ImportSummaryItem.ALBUMS_ADDED -> R.plurals.restore_albums_added
        ImportSummaryItem.ARTISTS_ADDED -> R.plurals.restore_artists_added
        ImportSummaryItem.PLAYS_ADDED -> R.plurals.restore_plays_added
        ImportSummaryItem.SONGS_ADDED -> R.plurals.restore_songs_added
        ImportSummaryItem.SONGS_UPDATED -> R.plurals.restore_songs_updated
    },
    count,
    count,
)

private fun LazyListScope.storageSection(
    state: StorageSettingsState,
    onCacheLimitChange: (Long) -> Unit,
    onClearCache: () -> Unit,
    onDownloadOnWifiOnlyChange: (Boolean) -> Unit,
    onDownloadLikedChange: (Boolean) -> Unit,
    likedDownloadsExist: () -> Boolean,
) {
    item { SectionHeader(stringResource(R.string.settings_storage)) }
    item {
        SwitchRow(
            title = stringResource(R.string.download_wifi_only),
            summary = stringResource(R.string.download_wifi_only_summary),
            checked = state.downloadOnWifiOnly,
            onCheckedChange = onDownloadOnWifiOnlyChange,
        )
    }
    item {
        var confirming by rememberSaveable { mutableStateOf(false) }
        if (confirming) {
            ConfirmDialog(
                title = stringResource(R.string.remove_downloads_title),
                text = stringResource(R.string.remove_liked_downloads_text),
                confirmLabel = stringResource(R.string.remove),
                onConfirm = {
                    confirming = false
                    onDownloadLikedChange(false)
                },
                onDismiss = { confirming = false },
            )
        }
        SwitchRow(
            title = stringResource(R.string.download_liked),
            summary = stringResource(R.string.download_liked_summary),
            checked = state.downloadLiked,
            onCheckedChange = { on -> if (!on && likedDownloadsExist()) confirming = true else onDownloadLikedChange(on) },
        )
    }
    item {
        InfoRow(
            stringResource(R.string.storage_downloads),
            state.use?.let { formatSize(it.downloadBytes) } ?: "…",
        )
    }
    item {
        InfoRow(
            stringResource(R.string.storage_cache),
            state.use?.let {
                stringResource(R.string.storage_cache_value, formatSize(it.cacheBytes), formatSize(state.cacheLimitBytes))
            } ?: "…",
        )
    }
    item {
        var choosing by rememberSaveable { mutableStateOf(false) }
        if (choosing) {
            CacheLimitDialog(
                current = state.cacheLimitBytes,
                onChoose = {
                    choosing = false
                    onCacheLimitChange(it)
                },
                onDismiss = { choosing = false },
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { choosing = true }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(stringResource(R.string.cache_limit), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.cache_limit_summary, formatSize(state.cacheLimitBytes)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    item {
        var confirming by rememberSaveable { mutableStateOf(false) }
        if (confirming) {
            ConfirmDialog(
                title = stringResource(R.string.clear_cache_title),
                text = stringResource(R.string.clear_cache_text),
                confirmLabel = stringResource(R.string.clear),
                onConfirm = {
                    confirming = false
                    onClearCache()
                },
                onDismiss = { confirming = false },
            )
        }
        OutlinedButton(
            onClick = { confirming = true },
            enabled = state.use == null || state.use.cacheBytes > 0,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        ) { Text(stringResource(R.string.clear_cache)) }
    }
}

@Composable
private fun AppLanguage.label(): String = when (this) {
    AppLanguage.SYSTEM -> stringResource(R.string.language_system)
    AppLanguage.TURKISH -> stringResource(R.string.language_turkish)
    AppLanguage.ENGLISH -> stringResource(R.string.language_english)
}

@Composable
private fun LanguageRow(current: AppLanguage, onChange: (AppLanguage) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.language)) },
            text = {
                Column(Modifier.selectableGroup()) {
                    AppLanguage.entries.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = option == current, role = Role.RadioButton) {
                                    choosing = false
                                    if (option != current) onChange(option)
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == current, onClick = null)
                            Text(
                                option.label(),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    LinkRow(title = stringResource(R.string.language), summary = current.label(), onClick = { choosing = true })
}

/** The cache limit as a choice among [AppSettings.CACHE_LIMIT_CHOICES_BYTES]. */
@Composable
private fun CacheLimitDialog(current: Long, onChoose: (Long) -> Unit, onDismiss: () -> Unit) {
    val options = remember(current) { cacheLimitOptions(current, AppSettings.CACHE_LIMIT_CHOICES_BYTES) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cache_limit)) },
        text = {
            Column(Modifier.selectableGroup()) {
                options.forEach { bytes ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = bytes == current, role = Role.RadioButton) { onChoose(bytes) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = bytes == current, onClick = null)
                        Text(
                            formatSize(bytes),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 16.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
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

/** A row that opens another screen. */
@Composable
private fun LinkRow(title: String, summary: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun eventLogSummary(count: Int, errorCount: Int): String = when {
    count == 0 -> stringResource(R.string.event_log_empty)
    errorCount == 0 -> pluralStringResource(R.plurals.event_log_count, count, count)
    else -> stringResource(
        R.string.event_log_summary,
        pluralStringResource(R.plurals.event_log_count, count, count),
        pluralStringResource(R.plurals.event_log_errors, errorCount, errorCount),
    )
}
