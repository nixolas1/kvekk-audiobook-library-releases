package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun TorBoxSignIn(onDismiss: () -> Unit, onSignIn: suspend (String) -> Unit) {
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) { key = ""; onDismiss() } },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.ui_connect_torbox_8df1d9)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ui_copy_your_api_key_from_settings_on_torbox_app_4de190))
                OutlinedTextField(key, { key = it }, label = { Text(stringResource(R.string.ui_api_key_16f0ee)) }, singleLine = true, enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Text(stringResource(R.string.ui_when_enabled_new_torrent_downloads_are_sent_t_f299b5), style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = !busy && key.isNotBlank(), onClick = {
            scope.launch {
                busy = true; error = null
                val submitted = key.trim(); key = ""
                try { onSignIn(submitted); onDismiss() }
                catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "TorBox could not connect. Try again." }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.ui_connect_1a2303)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = { key = ""; onDismiss() }) { Text(stringResource(R.string.ui_cancel_19766e)) } },
    )
}
