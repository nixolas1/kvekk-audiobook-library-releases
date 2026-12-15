package app.mybooks.sources.audiobookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.data.Book
import app.mybooks.ui.AudiobookshelfConnectionScreen
import app.mybooks.ui.AudiobookshelfUploadMenuItem
import app.mybooks.ui.AudiobookshelfUploadStatus
import app.mybooks.ui.formatBytes
import app.mybooks.ui.sizeOf
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation
import coil.ComponentRegistry

/** Provider-owned UI and artwork policy; the shared shell only dispatches these extensions. */
internal class AudiobookshelfNativeUi(private val repository: AudiobookshelfRepository) : NativeSourceUi {
    override val sourceId = AudiobookshelfRepository.SOURCE_ID
    override val title = "Audiobookshelf"
    @Composable override fun card(): SourceCardPresentation {
        val state by repository.state.collectAsStateWithLifecycle()
        val connected = state.connection?.connected == true
        return SourceCardPresentation(Icons.Rounded.Storage, "Listen to books on your personal server.", "Personal server",
            if (connected) "Connected" else "Connect to sync", if (connected) "Manage" else "Connect", sortRank = 0)
    }
    @Composable override fun Management(padding: PaddingValues, activeBookId: String?, onPlay: (Book) -> Unit, onDownload: (Book) -> Unit) {
        AudiobookshelfConnectionScreen(repository, onPlay, onDownload, activeBookId, padding)
    }
    @Composable override fun BookStatus(book: Book) { AudiobookshelfUploadStatus(repository, book) }
    override fun hasBookDownloadActions(book: Book) = book.sourceId == sourceId && book.tracks.any { it.uri.startsWith("abs:") }
    @Composable override fun rememberCanPromoteBookDownload(book: Book): Boolean {
        if (!hasBookDownloadActions(book)) return false
        val state by repository.state.collectAsStateWithLifecycle()
        return state.connection?.connected == true
    }
    @Composable override fun BookMenuItems(book: Book, onDownload: () -> Unit, onDismiss: () -> Unit) {
        if (hasBookDownloadActions(book)) DropdownMenuItem(text = { Text("Download to phone") },
            leadingIcon = { Icon(Icons.Rounded.Download, null) }, onClick = { onDismiss(); onDownload() })
        AudiobookshelfUploadMenuItem(repository, book, onDismiss)
    }
    override val streamHeading = "In your Audiobookshelf"
    @Composable override fun CompactBookActions(book: Book, onDownload: () -> Unit) {
        if (!hasBookDownloadActions(book)) return
        val size = formatBytes(sizeOf(book))
        OutlinedButton(onClick = onDownload, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (size == null) "Download" else "Download · $size")
        }
    }
    override fun artwork(components: ComponentRegistry.Builder) {
        components.add(AudiobookshelfCoverFetcher.Factory(repository))
        components.add(AudiobookshelfCoverFetcher.ScopeKeyer(repository))
    }
}
