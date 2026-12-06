package app.mybooks.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One-time terms shown before an opt-in community source is used for discovery. */
@Composable internal fun SourceTermsDialog(sourceName: String, onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Before you turn on $sourceName") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$sourceName lists books shared by its community. Kvekk does not host, provide or check this content.",
                    style = MaterialTheme.typography.bodyMedium)
                Text("By turning it on, you confirm that you own, or otherwise have the legal right to, every book you get through this source. " +
                    "You take full responsibility for how you use it.", style = MaterialTheme.typography.bodyMedium)
                Text("The developer of Kvekk takes no responsibility for how this source is used or for any content obtained through it.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text("I agree") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
