package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.mybooks.data.orderSources
import app.mybooks.sources.AudioPreview
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceInfo

/** Each option remains tied to its own recording; choosing it never changes the header's facts. */
internal fun detailPreviewOffers(book: CatalogBook, offers: List<CatalogBook>, order: List<String>): List<CatalogBook> {
    val primary = (listOf(book) + offers).firstOrNull { it.sourceId == book.sourceId && it.id == book.id && it.preview != null }
    return (listOfNotNull(primary) + orderSources(offers, order) { it.sourceId })
        .filter { offer -> offer.preview?.let { it.sourceId == offer.sourceId && it.recordingId == offer.id } == true }
        .distinctBy { it.preview?.let(::previewRecordingKey) }
}

private fun previewRecordingKey(preview: AudioPreview) = "${preview.sourceId}:${preview.recordingId}:${preview.sourceUrl.orEmpty()}"

@Composable internal fun BookDetailPreview(book: CatalogBook, offers: List<CatalogBook>, sources: List<SourceInfo>, order: List<String>) {
    val choices = detailPreviewOffers(book, offers, order).filter { offer -> sources.any { detailSourceContains(it.id, offer.sourceId) } }
    if (choices.isEmpty()) return
    var selectedKey by remember(book.sourceId, book.id) { mutableStateOf<String?>(null) }
    val selected = choices.firstOrNull { previewRecordingKey(requireNotNull(it.preview)) == selectedKey } ?: choices.first()
    val preview = requireNotNull(selected.preview)
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("book-detail-preview"), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val sampleTitle = selected.title.ifBlank { book.title }
            val sampleAuthor = selected.author.ifBlank { book.author }
            val sampleCover = selected.coverUrl?.takeIf { it.isNotBlank() } ?: book.coverUrl
            BookPreviewAction(
                previewRecordingKey(preview),
                preview.url,
                sampleTitle,
                sampleAuthor,
                sampleCover,
                selected.copy(title = sampleTitle, author = sampleAuthor, coverUrl = sampleCover),
            )
            if (choices.size > 1) Box {
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.ArrowDropDown, "Choose sample recording") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    choices.forEach { offer ->
                        DropdownMenuItem(text = {
                            Column {
                                Text(sourceLabel(sources, offer.sourceId))
                                val recording = listOfNotNull(offer.narrator, formatLength(offer.durationMs).takeIf { offer.durationMs > 0 }).joinToString(" · ")
                                if (recording.isNotBlank()) Text(recording, style = MaterialTheme.typography.bodySmall)
                            }
                        }, onClick = { selectedKey = previewRecordingKey(requireNotNull(offer.preview)); menuOpen = false })
                    }
                }
            }
        }
    }
}
