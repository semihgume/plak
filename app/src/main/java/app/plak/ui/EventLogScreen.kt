package app.plak.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.diagnostics.LogEntry
import app.plak.innertube.LogLevel
import java.text.DateFormat
import java.util.Date

/**
 * The event log on its own screen, newest first, so that settings stays short. The filter
 * narrows it to warnings and errors, which is what one usually looks for.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventLogScreen(entries: List<LogEntry>, onBack: () -> Unit, onClearLog: () -> Unit) {
    var problemsOnly by rememberSaveable { mutableStateOf(false) }
    val shown = remember(entries, problemsOnly) {
        (if (problemsOnly) entries.filter { it.level.isProblem } else entries).asReversed()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.event_log)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    TextButton(onClick = onClearLog, enabled = entries.isNotEmpty()) {
                        Text(stringResource(R.string.clear_log))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !problemsOnly,
                    onClick = { problemsOnly = false },
                    label = { Text(stringResource(R.string.log_filter_all)) },
                )
                FilterChip(
                    selected = problemsOnly,
                    onClick = { problemsOnly = true },
                    label = { Text(stringResource(R.string.log_filter_problems)) },
                )
            }
            if (shown.isEmpty()) {
                Text(
                    stringResource(if (entries.isEmpty()) R.string.event_log_empty else R.string.event_log_no_problems),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
            ) {
                items(shown, key = { it.id }) { LogRow(it) }
            }
        }
    }
}

private val LogLevel.isProblem: Boolean get() = this == LogLevel.WARN || this == LogLevel.ERROR

@Composable
private fun LogRow(entry: LogEntry) {
    val color = when (entry.level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.error
        LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
        LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
        LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        "${formatLogTime(entry.timeMs)} ${entry.level.letter} ${entry.tag}: ${entry.message}",
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = color,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

/** Local date and time as the device formats it; the copied report uses UTC instead. */
internal fun formatLogTime(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(ms))
