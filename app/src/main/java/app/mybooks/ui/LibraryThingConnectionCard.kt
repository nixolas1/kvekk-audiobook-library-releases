package app.mybooks.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import kotlinx.coroutines.launch

/** Optional recommendation connection; it never acts as an audiobook acquisition source. */
@Composable internal fun LibraryThingConnectionCard() {
    val app = LocalContext.current.applicationContext as AudiobookApp
    val connection = app.libraryThing
    val state by connection.state.collectAsStateWithLifecycle()
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Manage LibraryThing recommendations") { open = true }.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.LibraryBooks, null, Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("LibraryThing", style = MaterialTheme.typography.titleMedium)
                Text(when { !state.configured -> "Book recommendations · add personal key"; state.enabled -> "Recommendations on"; else -> "Recommendations off" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, null)
        }
    }
    if (open) LibraryThingConnectionDialog(onDismiss = { open = false })
}

@Composable internal fun LibraryThingConnectionDialog(onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as AudiobookApp
    val connection = app.libraryThing
    val state by connection.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(!state.configured) }
    // The draft is intentionally absent from saved instance state and is cleared before persistence.
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    fun change(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { block(); error = null }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { error = "LibraryThing settings could not be saved. Try again." }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) { draft = ""; onDismiss() } },
        properties = DialogProperties(securePolicy = if (editing || !state.configured) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
        title = { Text("LibraryThing") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Recommendations based on books you like.", style = MaterialTheme.typography.bodyMedium)
                if (editing || !state.configured) {
                    OutlinedTextField(draft, { draft = it }, modifier = Modifier.fillMaxWidth().testTag("librarything-key"),
                        label = { Text("Personal API key") }, singleLine = true, enabled = !busy,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                    TextButton(enabled = !busy, onClick = {
                        try { uriHandler.openUri("https://www.librarything.com/developer/tokens") }
                        catch (_: Exception) { error = "Could not open LibraryThing. Try again." }
                    }) { Text("Get a personal API key") }
                    TextButton(enabled = !busy && draft.isNotBlank(), onClick = {
                        val submitted = draft.trim(); draft = ""; keyboard?.hide()
                        change { connection.saveKey(submitted); editing = false }
                    }) { Text("Save key") }
                } else {
                    Text("Personal key added", style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Use LibraryThing recommendations", Modifier.weight(1f))
                        Switch(state.enabled, enabled = !busy, onCheckedChange = { enabled -> change { connection.setEnabled(enabled) } },
                            modifier = Modifier.semantics { contentDescription = "Use LibraryThing recommendations" })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !busy, onClick = { draft = ""; editing = true }) { Text("Replace key") }
                        TextButton(enabled = !busy, onClick = { draft = ""; change { connection.disconnect(); editing = true } }) { Text("Forget key") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }, confirmButton = { TextButton(enabled = !busy, onClick = { draft = ""; onDismiss() }) { Text("Done") } })
}
