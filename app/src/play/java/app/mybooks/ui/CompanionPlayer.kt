package app.mybooks.ui

import androidx.compose.runtime.Composable
import app.mybooks.AudiobookApp
import app.mybooks.data.Book

@Composable internal fun CompanionPlayerMenuItem(onClick: () -> Unit) = Unit
@Composable internal fun CompanionPlayerViewer(app: AudiobookApp, book: Book, chapters: List<String>, chapter: String, chapterIndex: Int, onDismiss: () -> Unit) = Unit
