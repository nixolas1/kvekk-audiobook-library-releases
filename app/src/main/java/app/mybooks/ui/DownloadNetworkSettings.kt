package app.mybooks.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.R
import app.mybooks.downloads.DownloadNetworkMode
import app.mybooks.downloads.DownloadNetworkPolicy

/** Metered-download preference for the Downloads settings section. Changes apply immediately. */
@Composable fun DownloadNetworkSettings(modifier: Modifier = Modifier) {
    val policy = DownloadNetworkPolicy.get(LocalContext.current)
    val mode by policy.mode.collectAsStateWithLifecycle()
    var blocked by remember(policy) { mutableStateOf(policy.isBlocked()) }
    DisposableEffect(policy) {
        blocked = policy.isBlocked()
        val remove = policy.addListener { blocked = policy.isBlocked() }
        onDispose(remove)
    }
    val unmeteredOnly = mode == DownloadNetworkMode.UNMETERED_ONLY
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ToggleRow(
            stringResource(R.string.download_network_title), stringResource(R.string.download_network_summary), unmeteredOnly,
        ) { policy.setMode(if (it) DownloadNetworkMode.UNMETERED_ONLY else DownloadNetworkMode.ANY) }
        Text(
            stringResource(if (unmeteredOnly) R.string.download_network_on_note else R.string.download_network_off_note),
            color = Muted, fontSize = 12.sp, lineHeight = 18.sp,
        )
        if (unmeteredOnly && blocked) Text(stringResource(R.string.download_network_blocked_now), fontSize = 12.sp, lineHeight = 18.sp)
    }
}
