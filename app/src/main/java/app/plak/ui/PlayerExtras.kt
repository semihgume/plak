package app.plak.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.playback.PlaybackSpeed
import app.plak.playback.SleepTimer
import app.plak.playback.SleepTimerState
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.delay

/** What the player's sleep timer button does; see [app.plak.playback.PlayerConnection]. */
class SleepTimerActions(
    val start: (minutes: Int) -> Unit,
    val startAtEndOfSong: () -> Unit,
    val cancel: () -> Unit,
)

/**
 * The row under the player's controls: the sleep timer (its time left while set) and the playback
 * speed (highlighted while not normal).
 */
@Composable
fun PlayerExtrasRow(
    enabled: Boolean,
    sleepTimer: SleepTimerState,
    sleepTimerActions: SleepTimerActions,
    speed: Float,
    onSetSpeed: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SleepTimerButton(enabled, sleepTimer, sleepTimerActions)
        Spacer(Modifier.weight(1f))
        SpeedButton(enabled, speed, onSetSpeed)
    }
}

@Composable
private fun SleepTimerButton(enabled: Boolean, state: SleepTimerState, actions: SleepTimerActions) {
    var dialog by rememberSaveable { mutableStateOf(false) }
    val now = rememberTickingNow((state as? SleepTimerState.Until)?.deadlineMs)
    val active = state != SleepTimerState.Off
    val label = when (state) {
        SleepTimerState.Off -> stringResource(R.string.sleep_timer)
        // Rounded up, so it never shows 0:00 while still running.
        is SleepTimerState.Until -> formatPlaybackTime(state.remainingMs(now) + 999)
        SleepTimerState.EndOfSong -> stringResource(R.string.sleep_timer_end_of_song_short)
    }
    val description = stringResource(R.string.sleep_timer)
    TextButton(
        onClick = { dialog = true },
        enabled = enabled || active,
        modifier = Modifier.semantics { if (active) stateDescription = label },
    ) {
        val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        Icon(painterResource(R.drawable.ic_bedtime), contentDescription = if (active) description else null, tint = tint)
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            color = tint,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        )
    }
    if (dialog) SleepTimerDialog(state, now, actions, onDismiss = { dialog = false })
}

@Composable
private fun SleepTimerDialog(state: SleepTimerState, now: Long, actions: SleepTimerActions, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_timer)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (state) {
                    SleepTimerState.Off -> Unit
                    is SleepTimerState.Until -> TimerStatus(
                        stringResource(R.string.sleep_timer_pauses_in, formatPlaybackTime(state.remainingMs(now) + 999)),
                    )
                    SleepTimerState.EndOfSong -> TimerStatus(stringResource(R.string.sleep_timer_pauses_at_end))
                }
                for (minutes in SleepTimer.MINUTE_CHOICES) {
                    ChoiceRow(pluralStringResource(R.plurals.sleep_timer_minutes, minutes, minutes)) {
                        actions.start(minutes)
                        onDismiss()
                    }
                }
                ChoiceRow(stringResource(R.string.sleep_timer_end_of_song)) {
                    actions.startAtEndOfSong()
                    onDismiss()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
        dismissButton = if (state != SleepTimerState.Off) {
            {
                TextButton(onClick = {
                    actions.cancel()
                    onDismiss()
                }) { Text(stringResource(R.string.sleep_timer_turn_off)) }
            }
        } else null,
    )
}

@Composable
private fun TimerStatus(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun ChoiceRow(text: String, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp),
    )
}

@Composable
private fun SpeedButton(enabled: Boolean, speed: Float, onSetSpeed: (Float) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val separator = remember { DecimalFormatSymbols.getInstance().decimalSeparator }
    val normal = PlaybackSpeed.isNormal(speed)
    val title = stringResource(R.string.playback_speed)
    Box {
        TextButton(onClick = { expanded = true }, enabled = enabled) {
            val tint = if (normal) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
            Icon(painterResource(R.drawable.ic_speed), contentDescription = title, tint = if (enabled) tint else Color.Unspecified)
            Spacer(Modifier.width(8.dp))
            Text(
                PlaybackSpeed.label(speed, separator),
                color = if (enabled) tint else Color.Unspecified,
                fontWeight = if (normal) null else FontWeight.Bold,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (choice in PlaybackSpeed.CHOICES) {
                val selected = PlaybackSpeed.matches(speed, choice)
                DropdownMenuItem(
                    text = { Text(PlaybackSpeed.label(choice, separator)) },
                    onClick = {
                        expanded = false
                        onSetSpeed(choice)
                    },
                    leadingIcon = {
                        if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                        else Spacer(Modifier.size(24.dp))
                    },
                    modifier = Modifier.semantics { this.selected = selected },
                )
            }
        }
    }
}

/**
 * The monotonic clock, re-read while counting down to [deadline] (null: not counting) each time
 * the whole seconds left change.
 */
@Composable
private fun rememberTickingNow(deadline: Long?): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(deadline) {
        now = SystemClock.elapsedRealtime()
        while (deadline != null && now < deadline) {
            val toNextSecond = (deadline - now) % 1_000L
            delay((if (toNextSecond == 0L) 1_000L else toNextSecond) + 5L)
            now = SystemClock.elapsedRealtime()
        }
    }
    return now
}
