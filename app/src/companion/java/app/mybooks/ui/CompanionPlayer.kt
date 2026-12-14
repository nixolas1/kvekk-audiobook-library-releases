package app.mybooks.ui

import androidx.compose.runtime.Composable
import app.mybooks.AudiobookApp
import app.mybooks.data.Book

import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable internal fun CompanionPlayerMenuItem(onClick: () -> Unit) {
    DropdownMenuItem(text = { Text("Companion book") }, leadingIcon = { Icon(Icons.Rounded.AutoStories, null) },
        modifier = Modifier.heightIn(min = 48.dp), onClick = onClick)
}
@Composable internal fun CompanionPlayerViewer(app: AudiobookApp, book: Book, chapters: List<String>, chapter: String, chapterIndex: Int, onDismiss: () -> Unit) {
    CompanionViewer(app.companion, book, chapters, chapter, chapterIndex, onDismiss)
}
