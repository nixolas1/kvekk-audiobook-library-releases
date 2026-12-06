package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

/** A small opt-in for the picker, with no replacement rank editor. */
@Composable internal fun CommunityCatalogControls(loaded: Boolean, enabled: Boolean, loading: Boolean, error: String?,
    onEnabled: (Boolean) -> Unit, onLoad: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Rounded.Tune, "Recommendation sources") }
    if (open) AlertDialog(onDismissRequest = { if (!loading) open = false }, title = { Text("Recommendation sources") },
        text = { CommunityCatalogSettings(loaded, enabled, loading, error, onEnabled, onLoad) },
        confirmButton = { TextButton(onClick = { open = false }, enabled = !loading) { Text("Done") } })
}

@Composable internal fun CommunityCatalogSettings(loaded: Boolean, enabled: Boolean, loading: Boolean, error: String?,
    onEnabled: (Boolean) -> Unit, onLoad: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Community LitRPG", style = MaterialTheme.typography.titleSmall)
                Text(if (loaded) "Saved catalog · scores stay on this device" else "Optional catalog · about 5 MB", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (loaded) Switch(enabled, onCheckedChange = onEnabled, enabled = !loading,
                modifier = Modifier.semantics { contentDescription = "Use community LitRPG recommendations" })
        }
        Text("Combine your book likes with the Loot Table scorer. Earlier series rankings stay saved; no rank editor is needed.", style = MaterialTheme.typography.bodySmall)
        if (!loaded) OutlinedButton(onClick = onLoad, enabled = !loading) { Text(if (loading) "Loading catalog…" else "Load community catalog") }
        Text("The pinned snapshot is checked against its SHA-256 and cached for reuse. Community tags can be wrong. Actual audiobook recordings come from installed sources.", style = MaterialTheme.typography.bodySmall, color = Muted)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
