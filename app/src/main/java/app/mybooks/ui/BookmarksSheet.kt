@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.Book
import app.mybooks.data.Bookmark
import app.mybooks.data.FrogReward
import app.mybooks.data.FrogRewards
import app.mybooks.playback.PlaybackConnection
import app.mybooks.playback.PlaybackState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

internal const val BOOKMARK_TITLE_MAX = 80
internal const val BOOKMARK_NOTE_MAX = 500

/** Bookmarks in listening order: file first, then position inside it; ties keep creation order. */
internal fun bookmarkOrder(bookmarks: List<Bookmark>): List<Bookmark> =
    bookmarks.sortedWith(compareBy<Bookmark> { it.trackIndex }.thenBy { it.positionMs }.thenBy { it.createdAt })

/** A blank name falls back to [fallback]; names and notes are trimmed and capped. */
internal fun cleanBookmarkTitle(input: String, fallback: String): String = input.trim().take(BOOKMARK_TITLE_MAX).ifBlank { fallback }
internal fun cleanBookmarkNote(input: String): String = input.trim().take(BOOKMARK_NOTE_MAX)

/** A new bookmark may only describe what is playing now, and only when that is [bookId]. */
internal fun canBookmarkCurrent(bookId: String, playingBookId: String?, trackIndex: Int): Boolean = playingBookId == bookId && trackIndex >= 0

/** Capture once at the tap. Repeated taps at the same spot reuse the saved bookmark. */
internal fun capturedBookmark(bookId: String, captured: PlaybackState, existing: List<Bookmark>, defaultTitle: String): Bookmark? {
    if (!canBookmarkCurrent(bookId, captured.bookId, captured.trackIndex)) return null
    return existing.firstOrNull { it.bookId == bookId && it.trackIndex == captured.trackIndex && it.positionMs == captured.positionMs }
        ?: Bookmark(bookId = bookId, title = defaultTitle, trackIndex = captured.trackIndex, positionMs = captured.positionMs)
}

/** Editing target: a new bookmark at the captured spot, or an existing one. */
internal data class BookmarkDraft(val existing: Bookmark?, val trackIndex: Int, val positionMs: Long)

/**
 * Bookmarks of [book]: add (at the current playback spot, only while this book is loaded), rename, annotate, delete
 * with confirmation, and tap to jump. Needs the coordinator's Room `Bookmark` DAO methods; stays offline and local.
 */
@Composable
internal fun BookmarksSheet(book: Book, playback: PlaybackConnection, onDismiss: () -> Unit) {
    val library = (LocalContext.current.applicationContext as AudiobookApp).library
    val dao = library.dao
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val bookmarks by remember(book.id) { library.identityBookmarks(book.id) }.collectAsStateWithLifecycle(emptyList())
    val state by playback.stable.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf<BookmarkDraft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var lastAdded by remember(book.id) { mutableStateOf<Bookmark?>(null) }
    val context = LocalContext.current
    var deleting by remember { mutableStateOf<Bookmark?>(null) }
    val canAdd = canBookmarkCurrent(book.id, state.bookId, state.trackIndex)
    val ordered = remember(bookmarks) { bookmarkOrder(bookmarks) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = colors.surface) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.bookmarks_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                IconButton(onClick = onDismiss, Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, stringResource(R.string.bookmarks_close)) }
            }
            error?.let { Text(it, color = colors.error) }
            if (canAdd) {
                // Capture the spot when tapped, not when the editor is saved, so typing a note does not move it.
                AddBookmarkButton(playback, enabled = !adding) { captured ->
                    if (!adding && canBookmarkCurrent(book.id, captured.bookId, captured.trackIndex)) {
                        val saved = capturedBookmark(book.id, captured, listOfNotNull(lastAdded) + bookmarks,
                            context.getString(R.string.bookmarks_default_title, clock(captured.positionMs))) ?: return@AddBookmarkButton
                        adding = true
                        error = null
                        // Start before a same-frame dismissal and finish this bounded Room write even if the sheet closes.
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                withContext(NonCancellable) {
                                    dao.saveBookmark(saved)
                                    FrogRewards(context).earn(FrogReward.FIRST_BOOKMARK)
                                }
                                lastAdded = saved
                            }
                            catch (e: Exception) { error = "Could not save this bookmark. Please try again." }
                            finally { adding = false }
                        }
                    }
                }
            } else {
                Text(if (state.bookId == null) stringResource(R.string.bookmarks_not_playing) else stringResource(R.string.bookmarks_other_book, book.title),
                    color = colors.onSurfaceVariant)
            }
            if (ordered.isEmpty()) {
                Text(stringResource(R.string.bookmarks_empty), color = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(ordered, key = { it.id }) { bookmark ->
                    BookmarkRow(bookmark, book,
                        onGo = { playback.seekTrack(bookmark.trackIndex, bookmark.positionMs); onDismiss() },
                        onEdit = { draft = BookmarkDraft(bookmark, bookmark.trackIndex, bookmark.positionMs) },
                        onDelete = { deleting = bookmark })
                    HorizontalDivider()
                }
            }
        }
    }

    draft?.let { current ->
        BookmarkEditor(current, defaultTitle = stringResource(R.string.bookmarks_default_title, clock(current.positionMs)), onDismiss = { draft = null },
            onSave = { title, note ->
                val saved = current.existing?.copy(title = title, note = note)
                    ?: Bookmark(bookId = book.id, title = title, note = note, trackIndex = current.trackIndex, positionMs = current.positionMs)
                draft = null
                scope.launch { try { dao.saveBookmark(saved); if (lastAdded?.id == saved.id) lastAdded = saved } catch (e: Exception) { error = "Could not save this bookmark. Please try again." } }
            })
    }
    deleting?.let { target ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.bookmarks_delete_confirm_title)) },
            text = { Text(stringResource(R.string.bookmarks_delete_confirm_body, target.title)) },
            confirmButton = { TextButton(onClick = { deleting = null; scope.launch { try { dao.deleteBookmark(target.id); if (lastAdded?.id == target.id) lastAdded = null } catch (e: Exception) { error = "Could not delete this bookmark. Please try again." } } }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.bookmarks_delete_action)) } },
            dismissButton = { TextButton(onClick = { deleting = null }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.bookmarks_cancel)) } })
    }
}

/** Own composable so only the button recomposes as the position ticks. */
@Composable
private fun AddBookmarkButton(playback: PlaybackConnection, enabled: Boolean, onAdd: (PlaybackState) -> Unit) {
    val position by playback.position.collectAsStateWithLifecycle()
    val here = clock(position)
    val description = stringResource(R.string.bookmarks_add_here_description, here)
    Button(onClick = { onAdd(playback.state.value) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = description }, enabled = enabled) {
        Icon(Icons.Rounded.Add, null, Modifier.padding(end = 8.dp))
        Text(stringResource(R.string.bookmarks_add_here, here))
    }
}

@Composable
private fun BookmarkRow(bookmark: Bookmark, book: Book, onGo: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val time = clock(bookmark.positionMs)
    val go = stringResource(R.string.bookmarks_go_to, bookmark.title, time)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = go, onClick = onGo),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(bookmark.title, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val where = if (book.tracks.size > 1) stringResource(R.string.bookmarks_file_position, bookmark.trackIndex + 1, time) else time
            Text(where, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (bookmark.note.isNotBlank()) Text(bookmark.note, color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onEdit, Modifier.size(48.dp)) { Icon(Icons.Rounded.Edit, stringResource(R.string.bookmarks_edit, bookmark.title)) }
        IconButton(onClick = onDelete, Modifier.size(48.dp)) { Icon(Icons.Rounded.Delete, stringResource(R.string.bookmarks_delete, bookmark.title)) }
    }
}

@Composable
internal fun BookmarkEditor(draft: BookmarkDraft, defaultTitle: String, onDismiss: () -> Unit, onSave: (title: String, note: String) -> Unit) {
    var title by rememberSaveable(draft.existing?.id) { mutableStateOf(draft.existing?.title.orEmpty()) }
    var note by rememberSaveable(draft.existing?.id) { mutableStateOf(draft.existing?.note.orEmpty()) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(if (draft.existing == null) R.string.bookmarks_new else R.string.bookmarks_edit_title)) },
        text = {
            // Resolve focus and keyboard inside the dialog window, once per opening.
            val nameFocus = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(Unit) {
                nameFocus.requestFocus()
                keyboard?.show()
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.bookmarks_position_at, clock(draft.positionMs)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(title, { title = it.take(BOOKMARK_TITLE_MAX) }, Modifier.fillMaxWidth().focusRequester(nameFocus), singleLine = true,
                    label = { Text(stringResource(R.string.bookmarks_name_label)) }, placeholder = { Text(defaultTitle) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                OutlinedTextField(note, { note = it.take(BOOKMARK_NOTE_MAX) }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 6,
                    label = { Text(stringResource(R.string.bookmarks_note_label)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(cleanBookmarkTitle(title, defaultTitle), cleanBookmarkNote(note)) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.bookmarks_save)) } },
        dismissButton = { TextButton(onClick = onDismiss, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.bookmarks_cancel)) } })
}
