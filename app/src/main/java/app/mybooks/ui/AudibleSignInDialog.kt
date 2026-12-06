package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.mybooks.sources.audible.AudibleMarkets
import app.mybooks.sources.audible.AudibleProfile

@Composable
internal fun AudibleSignInDialog(onDismiss: () -> Unit, onSignIn: (String, AudibleProfile) -> Unit) {
    var troubleshooting by rememberSaveable { mutableStateOf(false) }
    var alternate by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ui_sign_in_to_audible_3fabc0)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.ui_choose_the_store_where_you_bought_your_books__5bcbab))
                Spacer(Modifier.height(12.dp))
                AudibleMarkets.all.forEach { market ->
                    TextButton(
                        onClick = { onSignIn(market.id, if (alternate) AudibleProfile.IPHONE else AudibleProfile.DEFAULT_SIGN_IN) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(market.label) }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                TextButton(onClick = { troubleshooting = !troubleshooting }) {
                    Text(if (troubleshooting) "Hide sign-in help" else "Trouble signing in?")
                }
                if (troubleshooting) {
                    Text(stringResource(R.string.ui_the_usual_method_is_recommended_if_sign_in_fa_50e6b9),
                        style = MaterialTheme.typography.bodySmall)
                    Row(
                        Modifier.fillMaxWidth().toggleable(alternate, role = Role.Switch, onValueChange = { alternate = it }).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.ui_use_alternate_sign_in_7a96c3), Modifier.weight(1f))
                        Switch(checked = alternate, onCheckedChange = null)
                    }
                } else if (alternate) {
                    Text(stringResource(R.string.ui_alternate_sign_in_enabled_39fc77), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel_19766e)) } },
    )
}
