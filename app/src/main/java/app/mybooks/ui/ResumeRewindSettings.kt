@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.playback.ResumeRewind
import app.mybooks.playback.ResumeRewindPreference
import app.mybooks.playback.ResumeRewindProfile
import app.mybooks.playback.SeekPreference

internal fun formatRewindDuration(seconds: Int): String = when {
    seconds <= 0 -> "Off"
    seconds == ResumeRewind.MAX_REWIND_SECONDS -> "1 min"
    else -> "$seconds s"
}

internal fun formatRewindShort(seconds: Int): String =
    if (seconds == ResumeRewind.MAX_REWIND_SECONDS) "1 min" else "$seconds s"

internal fun formatPauseSpan(minutes: Int): String = when {
    minutes < 60 -> "$minutes min"
    minutes % 60 == 0 -> "${minutes / 60} h"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

internal fun formatRewindPreview(profile: ResumeRewindProfile): String =
    if (profile.maxSeconds <= 0) "No automatic rewind while maximum is off."
    else "After " + profile.previewStops().joinToString(" · ") { (minutes, seconds) ->
        "${formatPauseSpan(minutes)} → ${formatRewindShort(seconds)}"
    }

@Composable
internal fun ResumeRewindSettings(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val preference = remember(context) { ResumeRewindPreference.get(context) }
    val profile by preference.profileState.collectAsStateWithLifecycle()
    val maxSeconds = profile.maxSeconds.coerceIn(0, ResumeRewind.MAX_REWIND_SECONDS)
    val maxPauseMinutes = ResumeRewind.snapMaxPauseMinutes(profile.maxPauseMinutes)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ToggleRow("Rewind on resume", "Longer pauses rewind farther. Seeking while paused keeps your chosen position.", profile.enabled) {
            preference.profile = profile.copy(enabled = it)
        }
        if (profile.enabled) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Maximum rewind", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(
                        formatRewindDuration(maxSeconds),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = maxSeconds.toFloat(),
                    onValueChange = { preference.profile = profile.copy(maxSeconds = it.roundToInt()) },
                    valueRange = 0f..ResumeRewind.MAX_REWIND_SECONDS.toFloat(),
                    steps = 59,
                    track = { SliderDefaults.Track(it, drawTick = { _, _ -> }, drawStopIndicator = null, thumbTrackGapSize = 2.dp) },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = "Maximum automatic rewind"
                        stateDescription = formatRewindDuration(maxSeconds)
                    },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Off", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("1 min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Reach maximum after", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(
                        formatPauseSpan(maxPauseMinutes),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = maxPauseMinutes.toFloat(),
                    onValueChange = {
                        preference.profile = profile.copy(maxPauseMinutes = ResumeRewind.snapMaxPauseMinutes(it.roundToInt()))
                    },
                    valueRange = ResumeRewind.MIN_PAUSE_MINUTES.toFloat()..ResumeRewind.MAX_PAUSE_MINUTES.toFloat(),
                    steps = 46,
                    track = { SliderDefaults.Track(it, drawTick = { _, _ -> }, drawStopIndicator = null, thumbTrackGapSize = 2.dp) },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = "Pause duration for maximum automatic rewind"
                        stateDescription = formatPauseSpan(maxPauseMinutes)
                    },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("15 min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("12 h", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                formatRewindPreview(profile),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SeekIntervalSettings() {
    val context = LocalContext.current
    val preference = remember(context) { SeekPreference.get(context) }
    val intervals by preference.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth()) {
        NumberChoice("Skip back", "Manual rewind", Icons.Rounded.Replay, intervals.backSeconds, SeekPreference.OPTIONS, { "Back $it s" }) {
            preference.update(intervals.copy(backSeconds = it))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NumberChoice("Skip forward", "Manual forward", Icons.AutoMirrored.Rounded.ArrowForward, intervals.forwardSeconds, SeekPreference.OPTIONS, { "Forward $it s" }) {
            preference.update(intervals.copy(forwardSeconds = it))
        }
    }
}

@Composable
private fun NumberChoice(title: String, description: String, icon: ImageVector, value: Int, options: List<Int>, label: (Int) -> String,
    onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { open = true }
        .semantics { contentDescription = "$description: ${label(value)}" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text("$value s", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Icon(Icons.Rounded.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(title) },
        text = {
            Column {
                options.forEach { choice ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { open = false; onChoose(choice) },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = choice == value, onClick = null)
                        Text(label(choice), Modifier.padding(start = 12.dp))
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel") } })
}
