package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.mybooks.data.*
import app.mybooks.sources.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeriesReadSelectionSheet(
    seed: CatalogBook,
    known: List<CatalogBook>,
    load: suspend (DiscoveryTarget, Boolean, (DiscoveryResult) -> Unit) -> DiscoveryResult,
    save: suspend (CatalogBook, List<CatalogBook>) -> Unit,
    onDiscovered: (List<CatalogBook>) -> Unit = {},
    onDismiss: () -> Unit,
) {
    var arrivals by remember(seed) { mutableStateOf(emptyList<CatalogBook>()) }
    var unchecked by remember(seed) { mutableStateOf(emptySet<String>()) }
    var loading by remember(seed) { mutableStateOf(true) }
    var saving by remember(seed) { mutableStateOf(false) }
    var warning by remember(seed) { mutableStateOf<String?>(null) }
    var saveError by remember(seed) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val books = remember(seed, known, arrivals) { seriesReadBooks(seed, known + arrivals + seed) }
    LaunchedEffect(arrivals) { if (arrivals.isNotEmpty()) onDiscovered(arrivals) }
    LaunchedEffect(seed) {
        try {
            val result = load(DiscoveryTarget("series", discoverySeries(seed.series).orEmpty(), seed.author), false) { partial ->
                arrivals = arrivals + partial.books
            }
            arrivals = arrivals + result.books
            warning = result.warning
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { warning = "Could not check the catalogs. You can save the known books below." }
        finally { loading = false }
    }
    ModalBottomSheet(onDismissRequest = { if (!saving) onDismiss() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Mark books read", style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif)
            Text(discoverySeries(seed.series).orEmpty(), style = MaterialTheme.typography.titleMedium)
            Text("Uncheck any books you have not finished. Only checked books will be marked read.", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Checking for more books…", style = MaterialTheme.typography.bodySmall)
            }
            Text("Catalogs may be incomplete. Showing known books only.", style = MaterialTheme.typography.bodySmall, color = Muted)
            warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 440.dp)) {
                items(books, key = ::seriesReadKey) { book ->
                    val key = seriesReadKey(book)
                    val checked = key !in unchecked
                    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = !saving, role = Role.Checkbox) {
                        unchecked = if (it) unchecked - key else unchecked + key
                    }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null, enabled = !saving)
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(book.title, style = MaterialTheme.typography.bodyLarge)
                            Text(book.series.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                }
            }
            saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") }
                Button(enabled = !saving && !loading && books.any { seriesReadKey(it) !in unchecked }, onClick = {
                    saving = true
                    val checked = books.filter { seriesReadKey(it) !in unchecked }
                    scope.launch {
                        try { save(seed, checked); onDismiss() }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { saveError = "Books could not be marked read. Try again." }
                        finally { saving = false }
                    }
                }) { Text(if (saving) "Saving…" else "Save") }
            }
        }
    }
}

/** Undo restores read flags and removes untouched books the action added. Playback is never overwritten. */
@Composable internal fun SeriesReadUndoNotice(undo: SeriesReadUndo?, onUndo: () -> Unit, onDismiss: () -> Unit, message: String = "Books marked read") {
    LaunchedEffect(undo) {
        if (undo != null) { kotlinx.coroutines.delay(3_000); onDismiss() }
    }
    if (undo != null) Snackbar(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        action = { TextButton(onClick = onUndo, colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)) { Text("Undo") } },
        dismissAction = { TextButton(onClick = onDismiss, colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)) { Text("Done") } },
    ) { Text(message) }
}
