package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.goodreads.GoodreadsRelated
import app.mybooks.sources.goodreads.GoodreadsRelatedResult

/** Provider order is intentional: these are Goodreads recommendations, not local similarity scores. */
@Composable internal fun GoodreadsRelatedScreen(
    seed: CatalogBook,
    installed: Boolean,
    load: suspend (CatalogBook, Boolean) -> GoodreadsRelatedResult,
    onOpenBook: (CatalogBook) -> Unit,
) {
    var result by remember(seed) { mutableStateOf<GoodreadsRelatedResult?>(null) }
    var loading by remember(seed) { mutableStateOf(false) }
    var refresh by remember(seed) { mutableIntStateOf(0) }
    var linkFailed by remember(seed) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    LaunchedEffect(seed, installed, refresh) {
        if (!installed) { result = null; return@LaunchedEffect }
        loading = true
        try { result = load(seed, refresh > 0) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { result = GoodreadsRelatedResult(emptyList(), openUrl = GoodreadsRelated.openUrl(seed), warning = "Goodreads recommendations are unavailable. Try again later.") }
        finally { loading = false }
    }
    var covers by rememberSaveable { mutableStateOf(true) }
    val books = remember(result) { orderedRelatedWorks(result?.books.orEmpty()) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Readers also enjoyed", fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val date = result?.checkedAt?.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance().format(java.util.Date(it)) }
                    Text("Goodreads" + (date?.let { " · Checked $it" } ?: ""), Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (installed) IconButton(onClick = { refresh++ }, enabled = !loading) {
                        Icon(Icons.Rounded.Refresh, "Refresh Goodreads recommendations")
                    }
                }
                Text("Open a book to find audiobook sources.", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (books.isNotEmpty()) TextButton(onClick = { covers = !covers }) { Text(if (covers) "Show list" else "Show covers") }
                if (!installed) Text("Install the Goodreads source in Sources to see readers’ recommendations.")
                if (loading) { Text("Loading Goodreads recommendations…", color = Muted); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                result?.let { value ->
                    if (value.stale) Text("Showing saved recommendations. " + (value.warning ?: "Goodreads could not be refreshed."), color = Muted)
                    else value.warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!loading && value.books.isEmpty() && value.warning == null) Text("Goodreads has no recommendations for this book.", color = Muted)
                    // Goodreads may gate automated requests; the listener can still open the book there directly.
                    if (!loading && (value.warning != null || value.stale || value.books.isEmpty())) value.openUrl?.let { link ->
                        TextButton(onClick = { linkFailed = runCatching { uri.openUri(link) }.isFailure }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open on Goodreads")
                        }
                        if (linkFailed) Text("No browser could open Goodreads.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (covers) coverWall(books.map { CoverWallEntry(app.mybooks.sources.catalogWorkKey(it), it.title, it.author, it.coverUrl) }) { key ->
            books.firstOrNull { app.mybooks.sources.catalogWorkKey(it) == key }?.let(onOpenBook)
        } else itemsIndexed(books, key = { _, book -> app.mybooks.sources.catalogWorkKey(book) }) { _, book ->
            BookRow(book.title, book.author, book.coverUrl, "", "", onClick = { onOpenBook(book) }) {}
        }
    }
}
