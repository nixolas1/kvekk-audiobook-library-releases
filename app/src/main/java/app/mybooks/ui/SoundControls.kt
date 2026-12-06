@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.saveable.rememberSaveable
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mybooks.playback.SoundBands
import app.mybooks.playback.SoundControls
import app.mybooks.playback.SoundSettings
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val toneBands = SoundBands.all.map { it.label }

@Composable internal fun EqualizerSheet(settings: SoundSettings, controls: SoundControls, sleepMode: Boolean, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var expandedBands by rememberSaveable { mutableStateOf(false) }
    var helpTopic by rememberSaveable { mutableStateOf<String?>(null) }
    val perOutput by controls.perOutput.collectAsStateWithLifecycle()
    val output by controls.output.collectAsStateWithLifecycle()
    val canEditEqualizer = !perOutput || output != null
    val context = LocalContext.current
    fun hasBluetoothPermission() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    var bluetoothAllowed by remember { mutableStateOf(hasBluetoothPermission()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        bluetoothAllowed = granted
        controls.refreshOutput()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controls) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                bluetoothAllowed = hasBluetoothPermission()
                controls.refreshOutput()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_equalizer_71255f), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = controls::reset, enabled = canEditEqualizer) { Text(stringResource(R.string.ui_reset_daee76)) }
                Switch(settings.enabled, controls::setEnabled, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Enable equalizer" }, enabled = canEditEqualizer)
            }
            if (perOutput) {
                val currentOutput = output
                if (currentOutput == null) {
                    Text("Play audio to identify the output", Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                } else {
                    Text("Equalizer for ${currentOutput.name}", Modifier.padding(top = 4.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    if (currentOutput.shared) Text(if (Build.VERSION.SDK_INT >= 31 && bluetoothAllowed && currentOutput.key == "shared:bluetooth")
                        "Android has not identified this Bluetooth device. Reconnect it to refresh its identity; until then Bluetooth outputs share this profile."
                        else "Android cannot identify individual devices on this output. They share this equalizer profile.",
                        Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            val visibleBands = if (expandedBands) toneBands.indices.toList() else listOf(0, 4)
            visibleBands.forEach { index ->
                val label = toneBands[index]
                val value = settings.gainsDb.getOrElse(index) { 0f }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.width(76.dp), fontSize = 13.sp, color = colors.onSurface)
                    Slider(value, { controls.setBand(index, halfStep(it)) }, Modifier.weight(1f).semantics {
                        contentDescription = "$label level"; stateDescription = "${signed(value)} dB"
                    }, valueRange = -12f..12f, steps = 47, enabled = canEditEqualizer)
                    Text("${signed(value)} dB", Modifier.width(54.dp).padding(start = 8.dp), fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
            }
            TextButton(onClick = { expandedBands = !expandedBands }, modifier = Modifier.align(Alignment.End)) {
                Text(if (expandedBands) "Fewer bands" else "More bands")
                Icon(if (expandedBands) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            SoundSlider("Pitch", "${signed(settings.pitchSemitones)} semitones", settings.pitchSemitones, -4f..4f, 15,
                { controls.setPitch(halfStep(it)) }, "Lower", "Higher", enabled = canEditEqualizer, onHelp = { helpTopic = "Pitch" })
            Spacer(Modifier.height(16.dp))
            val balanceLabel = when {
                abs(settings.balance) < .01f -> "Centered"
                settings.balance < 0 -> "Left ${(abs(settings.balance) * 100).roundToInt()}%"
                else -> "Right ${(settings.balance * 100).roundToInt()}%"
            }
            SoundSlider("Balance", balanceLabel, settings.balance, -1f..1f, 39,
                { controls.setBalance((it * 20).roundToInt() / 20f) }, "Left", "Right", enabled = canEditEqualizer)
            Spacer(Modifier.height(16.dp))
            SoundSlider("Loudness", if (settings.loudnessLevel == 0) "Off" else "Level ${settings.loudnessLevel}",
                settings.loudnessLevel.toFloat(), 0f..5f, 4, { controls.setLoudness(it.roundToInt()) }, "Off", "5",
                onHelp = { helpTopic = "Loudness" })
            if (settings.loudnessLevel > 0) Text(
                "Applies to audio played by this phone, including headphones.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text("Remember EQ, balance and pitch per output", Modifier.weight(1f, fill = false), fontWeight = FontWeight.Medium)
                    SoundHelpButton("Remember EQ, balance and pitch per output") { helpTopic = "Output memory" }
                }
                Switch(perOutput, controls::setPerOutput, Modifier.heightIn(min = 48.dp).semantics {
                    contentDescription = "Remember EQ, balance and pitch per output"
                })
            }
            if (perOutput && !bluetoothAllowed && Build.VERSION.SDK_INT >= 31) {
                Text("Allow Nearby devices to remember individual Bluetooth devices. Other outputs work without it.",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                TextButton(onClick = { permission.launch(Manifest.permission.BLUETOOTH_CONNECT) }, Modifier.heightIn(min = 48.dp)) {
                    Text("Allow Bluetooth device profiles")
                }
            }
        }
    }
    helpTopic?.let { topic ->
        val explanation = when (topic) {
            "Pitch" -> "Pitch follows output memory when enabled. Sleep mode also applies its own pitch setting while its timer runs." +
                if (sleepMode) " Sleep mode is on." else ""
            "Loudness" -> "Boosts quiet audio on the speaker, Bluetooth, wired headphones and USB audio. One level applies across outputs. Peaks are limited; system volume stays unchanged. Remote playback such as casting uses the receiving device’s audio controls."
            else -> "Saves EQ, balance and pitch for each output and restores them when the output changes. Loudness is saved separately as one level for all audio played by this phone."
        }
        AlertDialog(
            onDismissRequest = { helpTopic = null },
            title = { Text(if (topic == "Output memory") "Remember EQ, balance and pitch per output" else topic) },
            text = { Text(explanation) },
            confirmButton = { TextButton(onClick = { helpTopic = null }) { Text("Got it") } },
        )
    }
}

@Composable private fun SoundHelpButton(label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
        Icon(Icons.Rounded.HelpOutline, contentDescription = "About $label", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun SoundSlider(label: String, valueLabel: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int,
    onChange: (Float) -> Unit, low: String, high: String, enabled: Boolean = true, onHelp: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontWeight = FontWeight.Medium)
            onHelp?.let { SoundHelpButton(label, it) }
        }
        Text(valueLabel, color = colors.onSurfaceVariant, fontSize = 13.sp)
    }
    Slider(value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = label; stateDescription = valueLabel }, valueRange = range, steps = steps, enabled = enabled)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(low, fontSize = 12.sp, color = colors.onSurfaceVariant)
        Text(high, fontSize = 12.sp, color = colors.onSurfaceVariant)
    }
}

private fun halfStep(value: Float) = (value * 2).roundToInt() / 2f
private fun signed(value: Float): String = if (abs(value) < .01f) "0" else String.format(Locale.ROOT, "%+.1f", value)
