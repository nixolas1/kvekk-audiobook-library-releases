package app.mybooks.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import app.mybooks.sources.SourceInfo
import app.mybooks.ui.sources.SourceCardPresentation

/** Presentation for existing declarative/legacy adapters; new native adapters supply their own. */
internal fun legacySourcePresentation(source: SourceInfo, kind: String?) = SourceCardPresentation(
    sourceIcon(source.id), sourceDescription(source), kind ?: "Source",
    status = when (source.id) {
        "audible" -> "Syncs your library and downloads"
        "audiobookbay" -> "Optional sign in"
        "no.deichman.libby" -> "Listen to your library loans"
        "goodreads" -> "Ratings and public shelves"
        "org.archive.librivox" -> "Browse & download"
        "org.archive.audiobooks" -> "Browse & download"
        "org.openlibrary.metadata", "audiobookdb" -> "Metadata only"
        else -> kind
    },
    sortRank = if (source.id == "audiobookdb") 2 else 1,
)

private fun sourceIcon(id: String): ImageVector = when (id) {
    "audible" -> Icons.Rounded.Headphones
    "audiobookbay" -> Icons.Rounded.TravelExplore
    "no.deichman.libby" -> Icons.Rounded.AccountBalance
    "goodreads" -> Icons.Rounded.AutoStories
    "org.archive.librivox" -> Icons.Rounded.RecordVoiceOver
    "org.archive.audiobooks" -> Icons.Rounded.LibraryMusic
    "org.openlibrary.metadata" -> Icons.Rounded.MenuBook
    "audiobookdb" -> Icons.Rounded.ManageSearch
    else -> Icons.Rounded.Extension
}

private fun sourceDescription(source: SourceInfo): String = when (source.id) {
    "audible" -> "Browse and download your Audible library."
    "audiobookbay" -> "Search audiobook torrents. Sign-in is optional."
    "no.deichman.libby" -> "Browse your library, borrow audiobooks and listen to your loans here."
    "goodreads" -> "Book metadata, ratings and public shelves."
    "org.archive.librivox" -> "Free public-domain recordings from LibriVox."
    "org.archive.audiobooks" -> "Audiobooks uploaded to the Internet Archive. Rights vary by upload."
    "org.openlibrary.metadata" -> "Book metadata and covers; no audio."
    "audiobookdb" -> "Audiobook metadata and covers; no audio."
    else -> source.description.trim()
}
