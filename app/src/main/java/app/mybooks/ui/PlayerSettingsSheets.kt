@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.mutableStateOf
import app.mybooks.playback.SleepTarget
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mybooks.playback.MAX_SLEEP_CHAPTER_OPTIONS
import app.mybooks.playback.SLEEP_FADE_STOPS
import app.mybooks.playback.SleepChapterOption
import app.mybooks.playback.SleepState
import app.mybooks.data.ListeningSettings
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MinSpeed = 0.5f
private const val MaxSpeed = 2f
private val SpeedPresets = listOf(.85f, 1.25f, 1.5f, 2f)
private val SleepDurationChoices = listOf(5, 10, 15, 20, 25, 30, 40, 50, 60, 75, 90, 120, 150, 180)
private fun sleepDurationIndex(minutes: Int): Int = SleepDurationChoices.indices.minByOrNull {
    abs(SleepDurationChoices[it] - minutes)
} ?: 0

/** Preserve stored/custom shortcut values until the listener moves a grid control. */
internal fun boundedSpeed(value: Float): Float = if (value.isFinite()) value.coerceIn(MinSpeed, MaxSpeed) else 1f

internal fun quantizedSpeed(value: Float): Float = (boundedSpeed(value) * 20f).roundToInt() / 20f

/** Buttons add/subtract 0.05× without forcing an existing custom value onto the slider grid. */
internal fun adjustedSpeed(value: Float, delta: Float): Float = boundedSpeed(boundedSpeed(value) + delta)

@Composable
internal fun PlaybackSpeedSheet(speed: Float, sleepActive: Boolean, onSpeedChange: (Float) -> Unit, onOpenSleep: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var draft by remember(speed, sleepActive) { mutableFloatStateOf(boundedSpeed(speed)) }
    SettingsSheet("Playback speed", "Close playback speed", onDismiss) {
        Text("%.2f×".format(java.util.Locale.US, draft), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontFamily = FontFamily.Serif, fontSize = 40.sp, color = colors.onSurface)
        Slider(
            value = draft,
            onValueChange = { draft = quantizedSpeed(it) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Playback speed slider"; stateDescription = "%.2f×".format(java.util.Locale.US, draft)
                progressBarRangeInfo = ProgressBarRangeInfo(draft, MinSpeed..MaxSpeed, 29)
                if (!sleepActive) setProgress { value -> draft = quantizedSpeed(value); onSpeedChange(draft); true }
            },
            enabled = !sleepActive,
            valueRange = MinSpeed..MaxSpeed,
            steps = 0,
            onValueChangeFinished = { onSpeedChange(draft) },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.ui_0_5_e0a9e7), color = colors.onSurfaceVariant, fontSize = 12.sp)
            Text("2×", color = colors.onSurfaceVariant, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { onSpeedChange(adjustedSpeed(draft, -.05f)) }, enabled = !sleepActive && draft > MinSpeed, contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.semantics { contentDescription = "Decrease speed by 0.05" }) { Text("− 0.05") }
            TextButton(onClick = { onSpeedChange(1f) }, enabled = !sleepActive) { Text("Reset to 1×") }
            OutlinedButton(onClick = { onSpeedChange(adjustedSpeed(draft, .05f)) }, enabled = !sleepActive && draft < MaxSpeed, contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.semantics { contentDescription = "Increase speed by 0.05" }) { Text("+ 0.05") }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SpeedPresets.chunked(2).forEach { presets ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { preset ->
                        val selected = !sleepActive && abs(speed - preset) < .01f
                        OutlinedButton(
                            onClick = { onSpeedChange(preset) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = selected },
                            enabled = !sleepActive,
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) colors.secondaryContainer else colors.surface,
                                contentColor = if (selected) colors.onSecondaryContainer else colors.primary,
                            ),
                        ) { Text(speedLabel(preset)) }
                    }
                }
            }
        }
        if (sleepActive) {
            Text(stringResource(R.string.ui_the_sleep_timer_is_running_so_sleep_mode_cont_aab781), color = colors.onSurfaceVariant)
            TextButton(onClick = onOpenSleep) { Text(stringResource(R.string.ui_open_sleep_settings_a5ff4c)) }
        }
    }
}

internal fun formatSleepChapterEstimate(seconds: Long): String {
    val totalMinutes = ((seconds.coerceAtLeast(0L) + 59L) / 60L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours == 0L -> "$minutes min"
        minutes == 0L -> "$hours h"
        else -> "$hours h $minutes min"
    }
}

internal fun formatSleepTimeLeft(seconds: Long): String = "About ${formatSleepChapterEstimate(seconds)} left"

internal fun effectiveSleepChapterOptions(state: SleepState): List<SleepChapterOption> {
    if (state.upcomingChapters.isNotEmpty()) return state.upcomingChapters
    val end = state.chapterEndPositionMs?.takeIf { it > 0L } ?: return emptyList()
    val remaining = state.chapterRemainingSeconds?.takeIf { it > 0L } ?: return emptyList()
    return listOf(SleepChapterOption(1, end, remaining, remaining, null))
}

@Composable
internal fun SleepSheet(
    state: SleepState,
    defaultMinutes: Int,
    onStart: (Int) -> Unit,
    onSnooze: () -> Unit,
    onCancel: () -> Unit,
    onSleepModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    sleepSpeed: Float = .85f,
    sleepPitch: Float = .95f,
    onOpenSleepEq: () -> Unit = {},
    onChapterEnd: (Long) -> Boolean = { false },
    onReturnToStart: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val remaining = state.remainingSeconds
    val chapterOptions = effectiveSleepChapterOptions(state)
    var minutes by rememberSaveable(defaultMinutes) {
        mutableIntStateOf((state.target as? SleepTarget.Minutes)?.minutes ?: defaultMinutes.coerceIn(5, 180))
    }
    var chapterSelected by rememberSaveable { mutableStateOf(state.target is SleepTarget.ChapterEnd) }
    val initialCount = (state.target as? SleepTarget.ChapterEnd)?.let { target ->
        chapterOptions.firstOrNull { it.endPositionMs == target.positionMs }?.chaptersAhead
    } ?: 1
    var selectedChapters by rememberSaveable { mutableIntStateOf(initialCount) }
    val count = selectedChapters.coerceIn(1, chapterOptions.size.coerceAtLeast(1))
    val selectedOption = chapterOptions.getOrNull(count - 1)
    val nextOption = chapterOptions.getOrNull(count)
    // The refreshed chapter can arrive in the same frame as a rejected tap.
    var chapterRejected by remember { mutableStateOf(false) }
    SettingsSheet("Sleep", "Close sleep settings", onDismiss) {
        if (remaining != null || state.expired) {
            Surface(color = colors.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (remaining != null) {
                        val runningLabel = when (val activeTarget = state.target) {
                            is SleepTarget.ChapterEnd -> {
                                val runningAhead = chapterOptions.firstOrNull { it.endPositionMs == activeTarget.positionMs }?.chaptersAhead
                                if (runningAhead != null && runningAhead > 1) "Stops after $runningAhead chapters"
                                else "Stops at end of chapter"
                            }
                            else -> "Stops in"
                        }
                        Text(runningLabel, color = colors.onSurfaceVariant)
                        Text(clock(remaining * 1000), style = MaterialTheme.typography.headlineLarge,
                            color = colors.onSurface, fontFamily = FontFamily.Serif)
                    } else {
                        Text(stringResource(R.string.ui_sleep_timer_finished_620f42),
                            style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onSnooze, Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.ui_snooze_521029))
                        }
                        TextButton(onClick = onCancel, Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.ui_cancel_timer_357d38))
                        }
                    }
                }
            }
        }
        state.lastSession?.takeIf { onReturnToStart != null }?.let { session ->
            TextButton(onClick = { onReturnToStart?.invoke(); onDismiss() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Back to where the timer started · ${clock(session.startMs)}")
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Duration", "End of chapter").forEachIndexed { index, label ->
                SegmentedButton(selected = chapterSelected == (index == 1),
                    onClick = { chapterSelected = index == 1; chapterRejected = false },
                    shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
            }
        }
        if (chapterSelected) {
            if (selectedOption != null) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        formatSleepTimeLeft(selectedOption.remainingSeconds),
                        Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Serif,
                    )
                    selectedOption.title?.let { chapterTitle ->
                        Text(
                            "After $chapterTitle",
                            Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (chapterOptions.size > 1) {
                    val stepperButtonColors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = if (colors.isDark) colors.secondaryContainer else colors.surface,
                        contentColor = if (colors.isDark) colors.onSecondaryContainer else colors.onSurface,
                    )
                    Surface(
                        color = colors.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                        border = if (colors.background == Color.Black) BorderStroke(1.dp, colors.outlineVariant) else null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalIconButton(
                                onClick = {
                                    selectedChapters = (count - 1).coerceAtLeast(1)
                                    chapterRejected = false
                                },
                                enabled = count > 1,
                                colors = stepperButtonColors,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = "Fewer chapters")
                            }
                            Column(
                                Modifier.weight(1f).padding(horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    if (count == 1) "Current chapter" else "$count chapters",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurface,
                                )
                                val subtitle = when {
                                    nextOption?.chapterDurationSeconds != null ->
                                        "Next chapter · ~${formatSleepChapterEstimate(nextOption.chapterDurationSeconds)}"
                                    count == MAX_SLEEP_CHAPTER_OPTIONS ->
                                        "Max $MAX_SLEEP_CHAPTER_OPTIONS chapters"
                                    else -> "Last chapter in book"
                                }
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            FilledTonalIconButton(
                                onClick = {
                                    selectedChapters = (count + 1).coerceAtMost(chapterOptions.size)
                                    chapterRejected = false
                                },
                                enabled = count < chapterOptions.size,
                                colors = stepperButtonColors,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "Add another chapter")
                            }
                        }
                    }
                }
                if (chapterRejected) Text("Chapter end changed. Try again or choose duration.", color = colors.error)
            } else {
                Text("Chapter end unavailable", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium)
            }
            if (selectedOption == null || chapterRejected) TextButton(
                onClick = { chapterSelected = false; chapterRejected = false },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Choose duration") }
        } else {
            Text("$minutes min", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Serif)
            Slider(value = sleepDurationIndex(minutes).toFloat(), onValueChange = {
                minutes = SleepDurationChoices[it.roundToInt().coerceIn(0, SleepDurationChoices.lastIndex)]
            }, valueRange = 0f..SleepDurationChoices.lastIndex.toFloat(), steps = SleepDurationChoices.size - 2,
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = "Sleep timer duration"; stateDescription = "$minutes minutes"
                })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.ui_5_min_53bc57), color = colors.onSurfaceVariant)
                Text(stringResource(R.string.ui_3_hours_508fe4), color = colors.onSurfaceVariant)
            }
        }
        Button(onClick = {
            if (chapterSelected) {
                if (selectedOption != null && onChapterEnd(selectedOption.endPositionMs)) onDismiss()
                else chapterRejected = true
            } else { onStart(minutes); onDismiss() }
        }, enabled = !chapterSelected || selectedOption != null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(
                when {
                    chapterSelected -> if (count == 1) "Stop at end of chapter" else "Stop after $count chapters"
                    remaining != null -> "Update to $minutes min"
                    else -> "Start $minutes min timer"
                },
            )
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(stringResource(R.string.sleep_mode_eq_title), color = colors.onSurface)
                Text(stringResource(R.string.sleep_mode_eq_values, sleepSpeed, sleepPitch), color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
            IconButton(onClick = onOpenSleepEq) { Icon(Icons.Rounded.Settings, stringResource(R.string.sleep_mode_eq_edit)) }
            Switch(checked = state.sleepMode, onCheckedChange = onSleepModeChange, modifier = Modifier.semantics { contentDescription = "Enable Sleep mode EQ" })
        }
    }
}

@Composable
private fun SettingsSheet(title: String, closeDescription: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)), onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                IconButton(onClick = onDismiss, Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, closeDescription) }
            }
            content()
        }
    }
}

@Composable
internal fun PlayerPreferencesSheet(settings: ListeningSettings, onUpdate: (ListeningSettings) -> Unit,
    onTimeDisplay: () -> Unit, onDismiss: () -> Unit, onRenewOfflineAccess: (() -> Unit)? = null, renewingOfflineAccess: Boolean = false) {
    SettingsSheet("Player settings", "Close player settings", onDismiss) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.player_display_section), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { heading() })
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onTimeDisplay),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.ui_time_display_8f65a3), style = MaterialTheme.typography.bodyLarge)
                    Text("${settings.leftTime.label} · ${settings.middleTime.label} · ${settings.rightTime.label}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        if (onRenewOfflineAccess != null) {
            TextButton(onClick = onRenewOfflineAccess, enabled = !renewingOfflineAccess, modifier = Modifier.fillMaxWidth()) {
                Text(if (renewingOfflineAccess) "Renewing offline access…" else "Renew offline access")
            }
        }
        PlaybackPreferences(settings, onUpdate)
    }
}

/** Shared with Profile so the player's settings always use the same saved preferences. */
@Composable
internal fun PlaybackPreferences(settings: ListeningSettings, onUpdate: (ListeningSettings) -> Unit) {
    PreferenceSection("Skip buttons", "Jump intervals for player and media controls.") {
        SeekIntervalSettings()
    }
    ResumeRewindSettings(Modifier.padding(top = 8.dp))
    HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    PreferenceSection(stringResource(R.string.player_timer_section), stringResource(R.string.player_timer_help)) {
        Text(stringResource(R.string.player_timer_minutes, settings.sleepMinutes), style = MaterialTheme.typography.titleSmall)
        Slider(sleepDurationIndex(settings.sleepMinutes).toFloat(),
            { onUpdate(settings.copy(sleepMinutes = SleepDurationChoices[it.roundToInt().coerceIn(0, SleepDurationChoices.lastIndex)])) },
            valueRange = 0f..SleepDurationChoices.lastIndex.toFloat(), steps = SleepDurationChoices.size - 2,
            modifier = Modifier.semantics { contentDescription = "Default sleep timer duration"; stateDescription = "${settings.sleepMinutes} minutes" })
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val fadeIndex = SLEEP_FADE_STOPS.indexOfFirst { it >= settings.sleepFadeSeconds }.let { if (it < 0) SLEEP_FADE_STOPS.lastIndex else it }
        val fadeLabel = settings.sleepFadeSeconds.let { if (it == 0) "off" else if (it < 60) "$it seconds" else "${it / 60} min" }
        Text(stringResource(R.string.player_fade_duration, fadeLabel), style = MaterialTheme.typography.titleSmall)
        Slider(fadeIndex.toFloat(), { onUpdate(settings.copy(sleepFadeSeconds = SLEEP_FADE_STOPS[it.roundToInt().coerceIn(0, SLEEP_FADE_STOPS.lastIndex)])) },
            valueRange = 0f..SLEEP_FADE_STOPS.lastIndex.toFloat(), steps = SLEEP_FADE_STOPS.size - 2,
            modifier = Modifier.semantics { contentDescription = "Sleep fade out duration"; stateDescription = "Fade out $fadeLabel" })
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ToggleRow(stringResource(R.string.player_snooze_title), stringResource(R.string.player_snooze_help), settings.shakeSnooze) { onUpdate(settings.copy(shakeSnooze = it)) }
        ToggleRow("Snooze ding", "Play a short sound when the sleep timer is snoozed.", settings.sleepSnoozeSound) {
            onUpdate(settings.copy(sleepSnoozeSound = it))
        }
    }
    PreferenceSection(stringResource(R.string.player_automatic_section)) {
        ToggleRow(stringResource(R.string.player_automatic_title), stringResource(R.string.player_automatic_help), settings.autoSleep) { onUpdate(settings.copy(autoSleep = it)) }
        if (settings.autoSleep) {
            ToggleRow("Only while charging", "Enable Sleep mode and start its timer when listening while charging after the start hour. Existing manual timers stay unchanged.", settings.autoSleepOnlyWhileCharging) { onUpdate(settings.copy(autoSleepOnlyWhileCharging = it)) }
            ToggleRow(stringResource(R.string.nighttime_black_title), stringResource(R.string.nighttime_black_help), settings.nighttimeBlackTheme) {
                onUpdate(settings.copy(nighttimeBlackTheme = it))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(stringResource(R.string.player_night_hours, settings.sleepHour), style = MaterialTheme.typography.titleSmall)
            Slider(value = settings.sleepHour.coerceIn(18, 23).toFloat(), onValueChange = { onUpdate(settings.copy(sleepHour = it.roundToInt())) }, valueRange = 18f..23f, steps = 4,
                modifier = Modifier.semantics { contentDescription = "Automatic timer start hour" })
        }
    }
    PreferenceSection(stringResource(R.string.sleep_mode_eq_title), stringResource(R.string.sleep_mode_eq_help)) {
        SleepModeEqControls(settings, onUpdate)
    }
}

@Composable
internal fun SleepModeEqSheet(settings: ListeningSettings, onUpdate: (ListeningSettings) -> Unit, onDismiss: () -> Unit) {
    SettingsSheet(stringResource(R.string.sleep_mode_eq_title), "Close Sleep mode EQ", onDismiss) {
        Text(stringResource(R.string.sleep_mode_eq_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
        SleepModeEqControls(settings, onUpdate)
    }
}

@Composable
private fun SleepModeEqControls(settings: ListeningSettings, onUpdate: (ListeningSettings) -> Unit) {
    Text(stringResource(R.string.player_sleep_speed, settings.sleepSpeed), style = MaterialTheme.typography.titleSmall)
    Slider(settings.sleepSpeed.coerceIn(.65f, 1f), { onUpdate(settings.copy(sleepSpeed = it)) }, valueRange = .65f..1f,
        modifier = Modifier.semantics { contentDescription = "Sleep mode speed" })
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(stringResource(R.string.player_sleep_pitch, settings.sleepPitch), style = MaterialTheme.typography.titleSmall)
    Slider(settings.sleepPitch.coerceIn(.85f, 1f), { onUpdate(settings.copy(sleepPitch = it)) }, valueRange = .85f..1f,
        modifier = Modifier.semantics { contentDescription = "Sleep mode pitch" })
}

@Composable
private fun PreferenceSection(title: String, description: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        if (description != null) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}
