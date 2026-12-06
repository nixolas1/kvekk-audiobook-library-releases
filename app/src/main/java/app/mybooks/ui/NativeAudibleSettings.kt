package app.mybooks.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.downloads.audible.NativeAudiblePreference

@Composable internal fun NativeAudibleSettings(modifier: Modifier = Modifier) {
    val preference = NativeAudiblePreference.get(LocalContext.current)
    val enabled by preference.state.collectAsStateWithLifecycle()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ToggleRow("Prefer HQ downloads", "Protected audio stays in Kvekk. M4B can be exported and cast.", enabled, preference::setEnabled)
        Text("You can choose either format per book.", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
