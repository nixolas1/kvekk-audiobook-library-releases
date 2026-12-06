package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mybooks.sources.libby.LibbyRecoveryStatus

/** Native preparation surface. Counts describe verified parts, never attempts or animation time. */
@Composable internal fun LibbyPreparationContent(title: String, status: LibbyRecoveryStatus, onRetry: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Preparing your audiobook", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val preparing = status as? LibbyRecoveryStatus.Preparing
                    val progress = preparing?.totalParts?.takeIf { it > 0 }?.let { total ->
                        preparing.completedParts?.toFloat()?.div(total)?.coerceIn(0f, 1f)
                    }
                    AudioPreparationScene(BookWorkStage.PREPARING, progress)
                    Text(status.message, style = MaterialTheme.typography.bodyMedium)
                    if (status is LibbyRecoveryStatus.Preparing) {
                        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (status is LibbyRecoveryStatus.Failure) Button(onClick = onRetry) { Text("Try again") }
                }
            }
            if (status is LibbyRecoveryStatus.Preparing) {
                Spacer(Modifier.height(16.dp))
                Text("Kvekk is handling this. You can cancel at any time.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}
