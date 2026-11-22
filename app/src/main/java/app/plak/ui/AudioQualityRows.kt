package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.AudioQuality
import app.plak.settings.AudioQualitySettings

/** The audio quality rows of the Playback section: one choice per kind of network, and a hint. */
fun LazyListScope.audioQualityItems(
    settings: AudioQualitySettings,
    onWifiChange: (AudioQuality) -> Unit,
    onMobileChange: (AudioQuality) -> Unit,
) {
    item { AudioQualityRow(R.string.audio_quality_wifi, settings.wifi, onWifiChange) }
    item { AudioQualityRow(R.string.audio_quality_mobile, settings.mobile, onMobileChange) }
    item {
        Text(
            stringResource(R.string.audio_quality_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun AudioQuality.title(): String =
    stringResource(if (this == AudioQuality.HIGH) R.string.audio_quality_high else R.string.audio_quality_low)

@Composable
private fun AudioQuality.summary(): String =
    stringResource(if (this == AudioQuality.HIGH) R.string.audio_quality_high_summary else R.string.audio_quality_low_summary)

/** A row showing the chosen quality; tapping it offers the choices in a dialog. */
@Composable
private fun AudioQualityRow(titleRes: Int, current: AudioQuality, onChange: (AudioQuality) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(titleRes)
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(title) },
            text = {
                Column(Modifier.selectableGroup()) {
                    AudioQuality.entries.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = option == current, role = Role.RadioButton) {
                                    choosing = false
                                    if (option != current) onChange(option)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == current, onClick = null)
                            Column(Modifier.padding(start = 16.dp)) {
                                Text(option.title(), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    option.summary(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { choosing = true }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            current.title(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
