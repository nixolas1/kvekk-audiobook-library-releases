@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mybooks.data.ListeningSettings
import app.mybooks.data.PlayerTime
import app.mybooks.playback.SleepTarget

internal fun playerTimeText(kind: PlayerTime, chapterElapsed: Long, chapterDuration: Long?, book: BookClock,
    speed: Float, adjustRemaining: Boolean): String {
    fun remaining(value: Long?): Long? = value?.coerceAtLeast(0)?.let {
        if (adjustRemaining && speed.isFinite() && speed > 0) (it / speed.toDouble()).toLong() else it
    }
    return when (kind) {
        PlayerTime.CHAPTER_ELAPSED -> clock(chapterElapsed.coerceAtLeast(0))
        PlayerTime.CHAPTER_DURATION -> chapterDuration?.let(::clock) ?: "--:--"
        PlayerTime.CHAPTER_REMAINING -> remaining(chapterDuration?.minus(chapterElapsed))?.let { "−${clock(it)}" } ?: "--:--"
        PlayerTime.BOOK_ELAPSED -> book.elapsedMs?.let(::clock) ?: "--:--"
        PlayerTime.BOOK_DURATION -> book.totalMs?.let(::clock) ?: "--:--"
        PlayerTime.BOOK_REMAINING -> remaining(book.totalMs?.let { total -> book.elapsedMs?.let { total - it } })
            ?.let { "${formatLength(it) ?: "under 1 min"} left" } ?: "--:--"
        PlayerTime.HIDDEN -> ""
    }
}

@Composable internal fun PlayerTimesSheet(settings: ListeningSettings, onChange: (ListeningSettings) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.ui_time_display_8f65a3), style = MaterialTheme.typography.titleLarge)
            TimeChoice("Left", settings.leftTime) { onChange(settings.copy(leftTime = it)) }
            TimeChoice("Middle", settings.middleTime) { onChange(settings.copy(middleTime = it)) }
            TimeChoice("Right", settings.rightTime) { onChange(settings.copy(rightTime = it)) }
            ToggleRow("Use listening time", "Adjust remaining time for playback speed.", settings.remainingAtPlaybackSpeed) {
                onChange(settings.copy(remainingAtPlaybackSpeed = it))
            }
            TextButton(onClick = { onChange(settings.copy(leftTime = PlayerTime.CHAPTER_ELAPSED, middleTime = PlayerTime.BOOK_REMAINING,
                rightTime = PlayerTime.CHAPTER_DURATION, remainingAtPlaybackSpeed = false)) }) { Text(stringResource(R.string.ui_restore_defaults_602f8e)) }
        }
    }
}

@Composable private fun TimeChoice(label: String, value: PlayerTime, onChange: (PlayerTime) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, { expanded = it }) {
        OutlinedTextField(value.label, {}, readOnly = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
        ExposedDropdownMenu(expanded, { expanded = false }) {
            PlayerTime.entries.forEach { option -> DropdownMenuItem(text = { Text(option.label) }, onClick = { onChange(option); expanded = false }) }
        }
    }
}

/**
 * Full-book position where a running sleep timer is expected to pause, assuming playback continues at [speed].
 * Chapter targets already carry the book position; minute timers count wall-clock time, which covers [speed] media time per second.
 */
internal fun sleepStopPositionMs(target: SleepTarget?, remainingSeconds: Long?, bookElapsedMs: Long?, speed: Float): Long? {
    if (remainingSeconds == null) return null
    return when (target) {
        is SleepTarget.ChapterEnd -> target.positionMs
        is SleepTarget.Minutes -> if (bookElapsedMs != null && speed.isFinite() && speed > 0f)
            bookElapsedMs + (remainingSeconds.coerceAtLeast(0) * 1000.0 * speed).toLong() else null
        null -> null
    }
}

/** Listening time, in media milliseconds, over which the track fades back in after the projected stop. */
internal fun sleepRecoveryMs(speed: Float): Long =
    if (speed.isFinite() && speed > 0f) (SLEEP_RECOVERY_SECONDS * 1000.0 * speed).toLong() else 0L

internal const val SLEEP_RECOVERY_SECONDS = 60

/**
 * Fade span as fractions of the visible timeline. [to] above 1 means the stop lies beyond it; no stop dot is drawn then.
 * [recoverTo] is where opacity is back to normal after the stop (it may run past the timeline end, which clips it).
 */
internal data class SleepStopMark(val from: Float, val to: Float, val recoverTo: Float = to) {
    val stopVisible: Boolean get() = to <= 1f
}

internal fun sleepStopMark(stopMs: Long?, viewStartMs: Long?, elapsedInViewMs: Long, viewTotalMs: Long, recoveryMs: Long = 0): SleepStopMark? {
    if (stopMs == null || viewStartMs == null || viewTotalMs <= 0) return null
    val from = (elapsedInViewMs.toFloat() / viewTotalMs).coerceIn(0f, 1f)
    val to = (stopMs - viewStartMs).toFloat() / viewTotalMs
    val recoverTo = to + recoveryMs.coerceAtLeast(0).toFloat() / viewTotalMs
    return if (to > from && to > 0f) SleepStopMark(from, to, recoverTo) else null
}
