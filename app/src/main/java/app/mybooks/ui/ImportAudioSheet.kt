package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mybooks.data.FolderImportPreview

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportAudioSheet(onFolder: () -> Unit, onFiles: () -> Unit, onDismiss: () -> Unit, onRootFolder: (() -> Unit)? = null) {
    SheetSystemBars()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Import audio", style = MaterialTheme.typography.headlineSmall)
            Text("Choose a book folder to keep its audio files and cover together.")
            Button(onClick = onFolder, modifier = Modifier.fillMaxWidth()) { Text("Choose book folder") }
            OutlinedButton(onClick = onFiles, modifier = Modifier.fillMaxWidth()) { Text("Choose individual files") }
            onRootFolder?.let { OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Scan audiobook folder") } }
        }
    }
}

@Composable
fun FolderImportReview(preview: FolderImportPreview, onImport: (String, String) -> Unit, onDismiss: () -> Unit) {
    var title by remember(preview) { mutableStateOf(preview.book.title) }
    var author by remember(preview) { mutableStateOf(preview.book.author.takeUnless { it == "Unknown author" }.orEmpty()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Import book folder") }, text = {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            preview.book.coverUrl?.let { Cover(title, it, Modifier.size(72.dp)) }
            Text("${preview.book.tracks.size} audio file${if (preview.book.tracks.size == 1) "" else "s"}${if (preview.book.coverUrl != null) " • Cover found" else ""}")
            OutlinedTextField(title, { title = it }, label = { Text("Book title") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(author, { author = it }, label = { Text("Author") }, modifier = Modifier.fillMaxWidth())
            if (author.isBlank()) Text("The folder provider may hide the parent folder. You can enter the author here.", style = MaterialTheme.typography.bodySmall)
            Text("Audio stays in its original folder.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = { onImport(title, author) }, enabled = title.isNotBlank()) { Text("Import book") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
