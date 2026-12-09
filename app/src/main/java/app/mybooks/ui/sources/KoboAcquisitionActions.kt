package app.mybooks.ui.sources

import app.mybooks.sources.purchase.CommercePolicy
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import app.mybooks.ui.LocalCompactSourceCard
import app.mybooks.ui.LocalSourceCardPrice
import app.mybooks.ui.SourceCardFooter
import app.mybooks.sources.kobo.KoboSource
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.kobo.KoboLibraryRepository
import app.mybooks.sources.kobo.KoboBackupBook
import app.mybooks.sources.kobo.catalogBook
import app.mybooks.sources.kobo.matchingOwnedKoboEditions
import kotlinx.coroutines.CancellationException

/** Exact account recording IDs establish download access; the core queue owns transfer lifetime. */
@Composable
internal fun KoboAcquisitionActions(repository: KoboLibraryRepository, offer: CatalogBook, targetBook: Book?) {
    var connected by remember(offer.id) { mutableStateOf(false) }
    var owned by remember(offer.id) { mutableStateOf<List<KoboBackupBook>>(emptyList()) }
    var checking by remember(offer.id) { mutableStateOf(true) }
    var libraryUnavailable by remember(offer.id) { mutableStateOf(false) }
    var notice by remember(offer.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, offer.id, targetBook?.hasAudio) {
        if (targetBook?.hasAudio == true) { checking = false; return@LaunchedEffect }
        checking = true; libraryUnavailable = false
        try { connected = repository.isSignedIn(); owned = matchingOwnedKoboEditions(offer, repository.ownedBooks()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { libraryUnavailable = true; notice = "Could not check your Kobo library. Reconnect or sync from Sources → Kobo." }
        finally { checking = false }
    }
    val exactOwned = owned.firstOrNull { it.id == offer.id }
    val otherOwned = owned.filterNot { it.id == offer.id }
    val uri = LocalUriHandler.current
    if (LocalCompactSourceCard.current) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SourceCardFooter(LocalSourceCardPrice.current, when {
                targetBook?.hasAudio == true -> "Audio is on this device"
                checking -> "Checking library…"
                libraryUnavailable -> "Library unavailable"
                exactOwned != null -> "In your Kobo library"
                otherOwned.isNotEmpty() -> "Other owned editions"
                connected -> "Not in your library"
                else -> "Library not connected"
            }) {
                if (exactOwned != null && targetBook?.hasAudio != true) {
                    Box(Modifier.widthIn(max = 180.dp)) { KoboQueuedDownloadAction(repository, exactOwned.catalogBook(), targetBook, "Download", secondary = true) }
                } else {
                    TextButton(onClick = { runCatching { uri.openUri(KoboSource.LIBRARY_URL) }.onFailure { notice = "No browser could open your Kobo library." } }) {
                        Text("Check library", style = MaterialTheme.typography.labelMedium)
                    }
                    if (CommercePolicy.allowsPurchases && !checking && !libraryUnavailable && exactOwned == null && targetBook?.hasAudio != true) KoboSource.productUrl(offer.sourceUrl.orEmpty())?.let { url ->
                        FilledTonalButton(onClick = { runCatching { uri.openUri(url) }.onFailure { notice = "No browser could open this edition." } }) { Text("Buy") }
                    }
                }
            }
            if (otherOwned.isNotEmpty() && targetBook?.hasAudio != true) {
                if (exactOwned != null) Text("Other owned editions", style = MaterialTheme.typography.labelMedium)
                otherOwned.forEach { recording ->
                Text("${recording.title} · ${recording.author}", style = MaterialTheme.typography.bodySmall)
                KoboQueuedDownloadAction(repository, recording.catalogBook(), targetBook, "Download owned Kobo edition", secondary = true)
                }
            }
            notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            targetBook?.hasAudio == true -> Text("Audio is already on this device.", style = MaterialTheme.typography.bodySmall)
            checking -> Text("Checking your Kobo library…", style = MaterialTheme.typography.bodySmall)
            libraryUnavailable -> Text("Library unavailable", style = MaterialTheme.typography.bodySmall)
            owned.isNotEmpty() -> {
                Text(if (exactOwned != null) "Owned in your Kobo library" else "Other owned editions", style = MaterialTheme.typography.labelLarge)
                owned.forEach { recording ->
                    if (recording.id != offer.id || owned.size > 1) Text("${recording.title} · ${recording.author}", style = MaterialTheme.typography.bodySmall)
                    KoboQueuedDownloadAction(repository, recording.catalogBook(), targetBook,
                        if (recording.id == offer.id) "Download from Kobo" else "Download owned Kobo edition")
                }
                if (targetBook != null && targetBook.sourceId != offer.sourceId) Text("Audio will be added to this saved book. Its details and listening history stay unchanged.", style = MaterialTheme.typography.bodySmall)
            }
            connected -> Text("No matching owned edition was found in your Kobo library. Sync in Sources → Kobo or choose another recording.", style = MaterialTheme.typography.bodySmall)
            else -> Text("Connect Kobo in Sources to check your owned recordings. Store details alone do not establish access.", style = MaterialTheme.typography.bodySmall)
        }
        notice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
