package app.mybooks.updates

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.mybooks.BuildConfig
import app.mybooks.R
import kotlinx.coroutines.launch

/** Manual GitHub updater for direct-distribution builds. */
@Composable internal fun UpdateSection(open: (String) -> Unit) {
    val install = rememberUpdateInstallAction(open)
    val scope = rememberCoroutineScope()
    val checker = remember { UpdateChecker() }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateResult?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = !checking) {
            scope.launch {
                checking = true
                result = null
                try { result = checker.check(BuildConfig.VERSION_CODE) } finally { checking = false }
            }
        }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Rounded.Refresh, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (checking) R.string.update_checking else R.string.update_check), style = MaterialTheme.typography.bodyLarge)
                Text("From GitHub; Android asks before installing", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val available = result as? UpdateResult.Available
        val message = when {
            checking -> null
            available != null -> stringResource(R.string.update_available, available.manifest.versionName)
            result == UpdateResult.Current -> stringResource(R.string.update_current)
            result == UpdateResult.NotPublished -> stringResource(R.string.update_none_published)
            result == UpdateResult.NetworkError -> stringResource(R.string.update_network_error)
            result == UpdateResult.RateLimited -> stringResource(R.string.update_rate_limited)
            result == UpdateResult.InvalidRelease -> stringResource(R.string.update_invalid)
            result == UpdateResult.ServiceError -> stringResource(R.string.update_service_error)
            else -> null
        }
        if (message != null) Text(message, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (available != null) FilledTonalButton(onClick = { install(available.manifest) }) {
            Text(updateActionLabel(available.manifest))
        }
        UpdateInstallProgress()
        HorizontalDivider()
    }
}

/** Quiet automatic notice. Manual checking remains available in About & Help. */
@Composable internal fun ProfileUpdateNotice(enabled: Boolean, open: (String) -> Unit) {
    var manifest by remember { mutableStateOf<UpdateManifest?>(null) }
    var notes by remember { mutableStateOf("") }
    LaunchedEffect(enabled) {
        manifest = null
        notes = ""
        if (enabled) {
            val available = UpdateChecker().check(BuildConfig.VERSION_CODE) as? UpdateResult.Available
            manifest = available?.manifest
            available?.manifest?.let { notes = UpdateTransport.releaseNotes(it) }
        }
    }
    if (enabled) manifest?.let { ProfileUpdateCard(it, notes, open) }
}

@Composable internal fun ProfileUpdateCard(release: UpdateManifest, notes: String, open: (String) -> Unit) {
    val install = rememberUpdateInstallAction(open)
    var expanded by remember(release.versionCode) { mutableStateOf(false) }
    val readableNotes = remember(notes) { plainReleaseNotes(notes) }
    androidx.compose.material3.OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("profile-update-card")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Update available", style = MaterialTheme.typography.titleSmall)
                    Text("Version ${release.versionName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalButton(onClick = { install(release) }, modifier = Modifier.testTag("profile-update-action")) { Text(updateActionLabel(release)) }
            }
            UpdateInstallProgress()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (readableNotes.isNotBlank()) Text(readableNotes, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).testTag("profile-update-notes"),
                    maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                else Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    if (readableNotes.isBlank()) open(release.releaseUrl) else expanded = !expanded
                }, modifier = Modifier.size(48.dp).testTag("profile-update-disclosure")) {
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "Collapse release notes" else "Release notes")
                }
            }
        }
    }
}

@Composable private fun rememberUpdateInstallAction(open: (String) -> Unit): (UpdateManifest) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val view = androidx.compose.ui.platform.LocalView.current
    val uncovered by rememberUpdatedState(LocalUpdateScreenUncovered.current)
    val prompt = remember(owner, view) {
        FocusedUpdatePrompt {
            uncovered && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && view.hasWindowFocus()
        }
    }
    DisposableEffect(owner, prompt) {
        UpdateInstaller.initialize(context)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) UpdateInstaller.resume(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            prompt.dispose()
            owner.lifecycle.removeObserver(observer)
        }
    }
    return { release ->
        if (release.artifacts.isEmpty()) open(release.apkUrl) else UpdateInstaller.start(context, release, prompt.newRequest())
    }
}

@Composable private fun UpdateInstallProgress() {
    val state by UpdateInstaller.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    if (state.message.isNotBlank()) Text(state.message, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (state.confirmation) FilledTonalButton(onClick = { UpdateInstaller.continueInstallation(context) }) { Text("Continue installation") }
    if (state.busy) {
        state.progress?.let { androidx.compose.material3.LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        TextButton(onClick = { UpdateInstaller.cancel(context) }) { Text("Cancel update") }
    }
}

private fun updateActionLabel(release: UpdateManifest): String {
    val asset = release.artifact(android.os.Build.SUPPORTED_ABIS.toList()) ?: return "Update"
    return "Update · ${String.format(java.util.Locale.getDefault(), "%.1f MB", asset.size / 1_000_000.0)}"
}
