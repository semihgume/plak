package app.plak.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** What the player's sleep timer dialog does; see [app.plak.playback.PlayerConnection]. */
class SleepTimerActions(
    val start: (minutes: Int) -> Unit,
    val startAtEndOfSong: () -> Unit,
    val cancel: () -> Unit,
)

/**
 * Under the player's controls, and only while there is something to say: the sleep timer's time
 * left while it is set, and the playback speed while it is not normal. Each opens its dialog.
 * Both are set from the player's overflow menu; with neither active this takes no space.
 */
@Composable
fun PlayerActiveExtras(
    sleepTimer: SleepTimerState,
    speed: Float,
    onOpenSleepTimer: () -> Unit,
    onOpenSpeed: () -> Unit,
) {
    val timerActive = sleepTimer != SleepTimerState.Off
    val speedActive = !PlaybackSpeed.isNormal(speed)
    if (!timerActive && !speedActive) return
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (timerActive) SleepTimerChip(sleepTimer, onOpenSleepTimer)
        Spacer(Modifier.weight(1f))
        if (speedActive) SpeedChip(speed, onOpenSpeed)
    }
}

@Composable
private fun SleepTimerChip(state: SleepTimerState, onClick: () -> Unit) {
    val now = rememberTickingNow((state as? SleepTimerState.Until)?.deadlineMs)
    val label = when (state) {
        SleepTimerState.Off -> return
        // Rounded up, so it never shows 0:00 while still running.
        is SleepTimerState.Until -> formatPlaybackTime(state.remainingMs(now) + 999)
        SleepTimerState.EndOfSong -> stringResource(R.string.sleep_timer_end_of_song_short)
    }
    val tint = MaterialTheme.colorScheme.primary
    TextButton(onClick = onClick, modifier = Modifier.semantics { stateDescription = label }) {
        Icon(painterResource(R.drawable.ic_bedtime), contentDescription = stringResource(R.string.sleep_timer), tint = tint)
        Spacer(Modifier.width(8.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun SpeedChip(speed: Float, onClick: () -> Unit) {
    val separator = remember { DecimalFormatSymbols.getInstance().decimalSeparator }
    val tint = MaterialTheme.colorScheme.primary
    TextButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_speed), contentDescription = stringResource(R.string.playback_speed), tint = tint)
        Spacer(Modifier.width(8.dp))
        Text(
            PlaybackSpeed.label(speed, separator),
            color = tint,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** The current speed as the player's menu shows it next to "Playback speed", e.g. "1.5×". */
@Composable
fun playbackSpeedLabel(speed: Float): String {
    val separator = remember { DecimalFormatSymbols.getInstance().decimalSeparator }
    return PlaybackSpeed.label(speed, separator)
}

/** The sleep timer's choices; while a timer is set, also what is left of it and "Turn off timer". */
@Composable
fun SleepTimerDialog(state: SleepTimerState, actions: SleepTimerActions, onDismiss: () -> Unit) {
    val now = rememberTickingNow((state as? SleepTimerState.Until)?.deadlineMs)
    SleepTimerDialog(state, now, actions, onDismiss)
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

/** The playback speed choices, the current one checked. */
@Composable
fun SpeedDialog(speed: Float, onSetSpeed: (Float) -> Unit, onDismiss: () -> Unit) {
    val separator = remember { DecimalFormatSymbols.getInstance().decimalSeparator }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playback_speed)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (choice in PlaybackSpeed.CHOICES) {
                    val selected = PlaybackSpeed.matches(speed, choice)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.RadioButton) {
                                onSetSpeed(choice)
                                onDismiss()
                            }
                            .semantics { this.selected = selected }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                        else Spacer(Modifier.size(24.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(PlaybackSpeed.label(choice, separator), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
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
