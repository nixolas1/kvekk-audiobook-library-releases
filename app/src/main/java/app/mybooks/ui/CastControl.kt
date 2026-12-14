package app.mybooks.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.SwapHoriz
import app.mybooks.playback.LocalAudioOutputState
import app.mybooks.playback.PlaybackConnection
import app.mybooks.playback.EqualizerOutput
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.mybooks.playback.openAudioOutputChooser
import app.mybooks.playback.openBluetoothSettings
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.DistributionChannel
import app.mybooks.playback.CastDevice
import app.mybooks.playback.CastSupport
import app.mybooks.playback.CastUiState

/** Offers available receivers or explains why the current book cannot be cast. */
@Composable internal fun CastButton(cast: CastSupport, connection: PlaybackConnection? = null, blockedMessage: String? = null, onBlocked: (String) -> Unit = {}, output: EqualizerOutput? = null) {
    val state by cast.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    LifecycleStartEffect(cast, blockedMessage) {
        val stop = cast.startDiscovery()
        onStopOrDispose { stop() }
    }
    CastAction(state, blockedMessage, onBlocked, onOpen = { open = true }, output = output)
    if (open) CastSheet(cast, state, blockedMessage, output, connection, onDismiss = { open = false })
}

/** The output picker also serves Bluetooth, independently of this book's Cast compatibility. */
@Suppress("UNUSED_PARAMETER")
@Composable internal fun CastAction(
    state: CastUiState,
    blockedMessage: String?,
    onBlocked: (String) -> Unit,
    onOpen: () -> Unit,
    output: EqualizerOutput? = null,
) {
    IconButton(onClick = onOpen, Modifier.testTag("player-cast")) {
        Icon(outputIcon(output, state.connectedTo != null), "Choose audio output",
            tint = if (state.connectedTo != null) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun CastSheet(cast: CastSupport, state: CastUiState, blockedMessage: String?, output: EqualizerOutput?, connection: PlaybackConnection?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val volume by cast.volume.collectAsStateWithLifecycle()
    var outputError by remember { mutableStateOf<String?>(null) }
    var settingsFallback by remember { mutableStateOf(Build.VERSION.SDK_INT < 34) }
    LifecycleStartEffect(cast, blockedMessage) {
        val stop = cast.startDiscovery(active = blockedMessage == null)
        onStopOrDispose { stop() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Audio output", style = MaterialTheme.typography.titleLarge)
            if (state.connectedTo != null || connection == null) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(outputIcon(output, state.connectedTo != null), null)
                    Text("Playing on · ${state.connectedTo ?: output?.name ?: "Audio output"}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    if (state.connectedTo != null || output != null) Icon(Icons.Rounded.Check, "Active output", tint = MaterialTheme.colorScheme.primary)
                }
            }
            connection?.let { playback ->
                val local by playback.localOutputs.collectAsStateWithLifecycle()
                LaunchedEffect(playback) { playback.refreshLocalOutputs() }
                LocalOutputRows(local, casting = state.connectedTo != null) { id ->
                    if (state.connectedTo != null) cast.disconnect()
                    playback.refreshLocalOutputs(id) { accepted ->
                        outputError = if (accepted) null else "Android could not select this output. Try the system output picker."
                    }
                }
            }
            Surface(onClick = {
                outputError = null
                if (settingsFallback) {
                    if (!openBluetoothSettings(context)) outputError = "Bluetooth settings could not be opened."
                } else if (!openAudioOutputChooser(context)) {
                    settingsFallback = true
                    outputError = "The system output picker is unavailable. Open Bluetooth settings to connect a device."
                }
            }, color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.SwapHoriz, null)
                    Text(if (settingsFallback) "Bluetooth settings" else "System output picker", Modifier.weight(1f))
                    Icon(Icons.Rounded.ChevronRight, null)
                }
            }
            outputError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (DistributionChannel.supportsCast) {
                HorizontalDivider()
                Text("Cast", style = MaterialTheme.typography.titleMedium)
                val connected = state.connectedTo
                when {
                    connected != null -> {
                        state.devices.forEach { device -> DeviceRow(device) { cast.connect(device.id) } }
                        volume?.let { current ->
                            Text("Volume", style = MaterialTheme.typography.labelLarge)
                            Slider(value = current.level.toFloat(), onValueChange = { cast.setVolume(it.toInt()) },
                                valueRange = 0f..current.maximum.toFloat())
                        }
                        OutlinedButton(onClick = { cast.disconnect(); onDismiss() }, Modifier.fillMaxWidth()) { Text("Stop casting") }
                    }
                    blockedMessage != null -> Text(blockedMessage, style = MaterialTheme.typography.bodyMedium)
                    !state.supported -> Text("Casting is unavailable on this device.", style = MaterialTheme.typography.bodyMedium)
                    state.connecting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Connecting…", style = MaterialTheme.typography.bodyLarge)
                    }
                    state.devices.isEmpty() -> Text("No Cast receivers found. Check that your receiver is on the same Wi-Fi.",
                        style = MaterialTheme.typography.bodyMedium)
                    else -> {
                        state.devices.forEach { device -> DeviceRow(device) { cast.connect(device.id) } }
                        Text("Downloaded books stream from this phone, so keep it on the same Wi-Fi while casting.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable internal fun LocalOutputRows(local: LocalAudioOutputState, casting: Boolean, onSelect: (Int) -> Unit) {
    Text("On this phone", style = MaterialTheme.typography.titleMedium)
    local.devices.forEach { device ->
        Surface(onClick = { onSelect(device.id) }, modifier = Modifier.testTag("local-output-${device.id}"),
            color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (device.name == "Phone speaker") Icons.Rounded.Speaker else Icons.Rounded.Headphones, null)
                Column(Modifier.weight(1f)) {
                    Text(device.name)
                    if (!casting && local.actual == device.id) Text("Active output", style = MaterialTheme.typography.bodySmall)
                    else if (local.preferred == device.id) Text("Requested · Android chooses the active route", style = MaterialTheme.typography.bodySmall)
                }
                if (!casting && local.actual == device.id) Icon(Icons.Rounded.Check, null)
            }
        }
    }
    if (local.preferred != null) TextButton(onClick = { onSelect(-1) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Use Android default") }
}

@Composable private fun DeviceRow(device: CastDevice, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(Icons.Rounded.Cast, null)
        Column(Modifier.weight(1f)) {
            Text(device.name, style = MaterialTheme.typography.bodyLarge)
            device.description?.takeIf { it.isNotBlank() && it != device.name }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun outputIcon(output: EqualizerOutput?, casting: Boolean) = when {
    casting -> Icons.Rounded.CastConnected
    output?.key?.let { it.startsWith("bluetooth:") || it == "shared:bluetooth" || it == "shared:wired" || it.startsWith("shared:usb:") } == true -> Icons.Rounded.Headphones
    else -> Icons.Rounded.Speaker
}
