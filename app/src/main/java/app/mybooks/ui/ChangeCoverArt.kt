package app.mybooks.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.mybooks.data.LibraryDao
import app.mybooks.data.UserCoverStore
import app.mybooks.sources.*
import app.mybooks.sources.libro.LibroSource
import app.mybooks.sources.librarything.canonicalIsbn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** All three entry points edit the selected library ID, even if playback advances. */
@Composable
internal fun rememberChangeCoverArt(dao: LibraryDao, sources: SourceRegistry, onMessage: (String) -> Unit): (String) -> Unit {
    val context = LocalContext.current.applicationContext
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val message by rememberUpdatedState(onMessage)
    target?.let { id -> key(id) {
        val store = remember { UserCoverStore(context, dao) }
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var seed by remember { mutableStateOf<CatalogBook?>(null) }

        fun save(action: suspend () -> Unit) {
            if (saving) return
            saving = true
            error = null
            scope.launch {
                try {
                    action()
                    target = null
                    message("Cover art changed")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = "Couldn’t save this image. Choose another cover or try again."
                } finally {
                    saving = false
                }
            }
        }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) save { store.replace(id, uri) }
        }
        LaunchedEffect(id) {
            val book = dao.book(id)
            if (book == null) {
                message("This book is no longer in your library.")
                target = null
                return@LaunchedEffect
            }
            val base = book.discoveryBook()
            val isbn = if (book.sourceBookId != null && sources.discoveryEnabled(base.sourceId)) {
                if (base.sourceId == LibroSource.ID) canonicalIsbn(base.id)
                else try {
                    withTimeoutOrNull(3_000) { sources.detail(base).isbn }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } else null
            seed = base.copy(isbn = isbn)
        }
        CoverSearchSheet(seed, remember { sources.coverSearch() }, saving, error,
            onLocal = {
                try { launcher.launch(arrayOf("image/*")) }
                catch (_: android.content.ActivityNotFoundException) { error = "No image picker available." }
            },
            onApply = { candidate -> save { store.replaceFromCatalog(id, candidate.image) } },
            onDismiss = { if (!saving) target = null })
    } }
    return { id -> if (target == null) target = id }
}

/** One gesture recognizer ensures a completed long press never also toggles playback. */
internal fun androidx.compose.ui.Modifier.playerCoverActions(
    enabled: Boolean, onToggle: () -> Unit, onChangeCover: () -> Unit,
): androidx.compose.ui.Modifier = combinedClickable(
    enabled = enabled, onLongClickLabel = "Cover options",
    onLongClick = onChangeCover, onClick = onToggle,
)
