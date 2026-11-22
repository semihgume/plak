package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.playback.EqualizerAvailability
import app.plak.playback.EqualizerCapabilities
import app.plak.playback.EqualizerSettings
import app.plak.playback.formatBandFrequency
import app.plak.playback.formatBandLevel
import java.text.DecimalFormatSymbols
import kotlin.math.roundToInt

/**
 * The equalizer's row in settings. Says when the phone has no equalizer instead of opening a
 * screen that could not work; while that is being found out it says so, briefly.
 */
@Composable
fun EqualizerSettingsRow(availability: EqualizerAvailability, settings: EqualizerSettings, onOpen: () -> Unit) {
    val summary = when (availability) {
        EqualizerAvailability.Unknown -> stringResource(R.string.equalizer_checking)
        EqualizerAvailability.Unavailable -> stringResource(R.string.equalizer_unavailable)
        is EqualizerAvailability.Available ->
            if (settings.enabled) {
                val caps = availability.capabilities
                stringResource(R.string.equalizer_on_with, presetLabel(settings.fittedTo(caps), caps))
            } else {
                stringResource(R.string.equalizer_off)
            }
    }
    val enabled = availability is EqualizerAvailability.Available
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            stringResource(R.string.equalizer),
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The equalizer: on/off, the phone's presets, one slider per band and a reset. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(
    availability: EqualizerAvailability,
    settings: EqualizerSettings,
    onEnabledChange: (Boolean) -> Unit,
    onSelectPreset: (Int) -> Unit,
    onBandLevelChange: (band: Int, level: Int) -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit,
) {
    val caps = (availability as? EqualizerAvailability.Available)?.capabilities
    val shown = caps?.let { settings.fittedTo(it) } ?: settings
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.equalizer)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    TextButton(
                        onClick = onReset,
                        enabled = caps != null && (!shown.isFlat || shown.presetIndex != EqualizerSettings.NO_PRESET),
                    ) { Text(stringResource(R.string.equalizer_reset)) }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (availability) {
                EqualizerAvailability.Unknown ->
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                EqualizerAvailability.Unavailable -> Text(
                    stringResource(R.string.equalizer_unavailable),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(16.dp),
                )
                is EqualizerAvailability.Available ->
                    EqualizerControls(availability.capabilities, shown, onEnabledChange, onSelectPreset, onBandLevelChange)
            }
        }
    }
}

@Composable
private fun EqualizerControls(
    caps: EqualizerCapabilities,
    settings: EqualizerSettings,
    onEnabledChange: (Boolean) -> Unit,
    onSelectPreset: (Int) -> Unit,
    onBandLevelChange: (band: Int, level: Int) -> Unit,
) {
    val separator = remember { DecimalFormatSymbols.getInstance().decimalSeparator }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = settings.enabled, role = Role.Switch, onValueChange = onEnabledChange)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(stringResource(R.string.equalizer_use), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.equalizer_use_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = settings.enabled, onCheckedChange = null)
        }
        if (caps.presets.isNotEmpty()) PresetRow(caps, settings, onSelectPreset)
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Text(
            stringResource(R.string.equalizer_bands),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        )
        for (band in 0 until caps.bandCount) {
            val frequency = formatBandFrequency(caps.centerFrequenciesHz[band], separator)
            val level = settings.level(band)
            val levelText = formatBandLevel(level, separator)
            val description = stringResource(R.string.equalizer_band, frequency)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(frequency, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(64.dp))
                Slider(
                    value = level.toFloat(),
                    onValueChange = { onBandLevelChange(band, it.roundToInt()) },
                    valueRange = caps.minLevel.toFloat()..caps.maxLevel.toFloat(),
                    enabled = settings.enabled,
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = description
                        stateDescription = levelText
                    },
                )
                Text(
                    levelText,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(64.dp).padding(start = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun PresetRow(caps: EqualizerCapabilities, settings: EqualizerSettings, onSelectPreset: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = settings.enabled, role = Role.DropdownList) { expanded = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(stringResource(R.string.equalizer_preset), style = MaterialTheme.typography.bodyLarge)
            Text(
                presetLabel(settings, caps),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            caps.presets.forEachIndexed { index, preset ->
                DropdownMenuItem(
                    text = { Text(preset.name) },
                    onClick = {
                        expanded = false
                        onSelectPreset(index)
                    },
                )
            }
        }
    }
}

/** The chosen preset's name, else "Flat" or "Custom". */
@Composable
private fun presetLabel(settings: EqualizerSettings, caps: EqualizerCapabilities): String =
    caps.presets.getOrNull(settings.presetIndex)?.name
        ?: stringResource(if (settings.isFlat) R.string.equalizer_flat else R.string.equalizer_custom)
