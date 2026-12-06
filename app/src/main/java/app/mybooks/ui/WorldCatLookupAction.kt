package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mybooks.R
import app.mybooks.data.worldCatLookupUrl
import app.mybooks.sources.CatalogBook

/** A compact external catalog lookup inside the other-sources disclosure, never an acquisition offer. */
@Composable internal fun WorldCatLookupAction(book: CatalogBook) {
    val uri = LocalUriHandler.current
    var failed by remember(book) { mutableStateOf(false) }
    val recordingIsbn = book.isbn.takeIf { isLibbySourceId(book.sourceId) || book.sourceId in setOf("hoopla", "downpour", "kobo", "librofm", "audible", "audible.owned") }
    Column(Modifier.fillMaxWidth().testTag("worldcat-library-lookup"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { failed = runCatching { uri.openUri(worldCatLookupUrl(book, recordingIsbn)) }.isFailure },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
            Icon(Icons.Rounded.Public, null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.worldcat_library_lookup))
                Text(stringResource(R.string.worldcat_library_lookup_note), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
        }
        if (failed) Text(stringResource(R.string.book_support_browser_error), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}
