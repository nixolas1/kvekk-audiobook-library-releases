package app.mybooks.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.data.InterestedRepository
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.catalogWorkKey
import kotlinx.coroutines.launch

/** Available on normal book details as well as the picker, independently of Like. */
@Composable internal fun InterestedBookAction(book: CatalogBook) {
    val context = LocalContext.current
    val repository = remember(context) { InterestedRepository.get(context) }
    val interested by repository.books.collectAsStateWithLifecycle()
    val selected = interested.any { catalogWorkKey(it) == catalogWorkKey(book) }
    val scope = rememberCoroutineScope()
    var error by remember(book) { mutableStateOf<String?>(null) }
    IconToggleButton(selected, onCheckedChange = { scope.launch {
        try { repository.toggle(book); error = null }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { error = "Could not save Interested. Try again." }
    } }) { Icon(if (selected) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
        if (selected) "Interested in ${book.title}. Remove interest" else "Interested in ${book.title}") }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}
