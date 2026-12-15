package app.mybooks.ui.sources

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import app.mybooks.data.Book
import coil.ComponentRegistry

/** Native UI extensions are compiled app code, never supplied by a marketplace manifest. */
internal interface NativeSourceUi {
    val sourceId: String
    val title: String
    @Composable fun card(): SourceCardPresentation
    @Composable fun Management(padding: PaddingValues, activeBookId: String?, onPlay: (Book) -> Unit, onDownload: (Book) -> Unit)
    @Composable fun BookStatus(book: Book) {}
    fun hasBookDownloadActions(book: Book): Boolean = false
    /** Menu rows only; dismiss the owning popup before navigation or opening a stable host dialog. */
    @Composable fun BookMenuItems(book: Book, onDownload: () -> Unit, onDismiss: () -> Unit) {}
    /** Promoted downloads for remote audio can sit directly below Stream, sharing this heading. */
    val streamHeading: String? get() = null
    @Composable fun CompactBookActions(book: Book, onDownload: () -> Unit) {}
    @Composable fun SearchFailure(query: String) {}
    fun hasCatalogActions(book: app.mybooks.sources.CatalogBook): Boolean = false
    @Composable fun rememberCanPromoteCatalogDownload(book: app.mybooks.sources.CatalogBook, targetBook: Book?): Boolean = false
    @Composable fun rememberCanPromoteBookDownload(book: Book): Boolean = false
    @Composable fun CatalogActions(book: app.mybooks.sources.CatalogBook) {}
    @Composable fun CatalogAcquisition(book: app.mybooks.sources.CatalogBook, targetBook: Book?) { CatalogActions(book) }
    fun artwork(components: ComponentRegistry.Builder) {}
}

internal data class SourceCardPresentation(
    val icon: ImageVector,
    val description: String,
    val kind: String,
    val status: String? = null,
    val managementLabel: String? = null,
    val sortRank: Int = 1,
)
