package app.mybooks.ui

import app.mybooks.sources.purchase.CommercePolicy
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.Book
import app.mybooks.data.shouldOfferBookSupport
import app.mybooks.sources.*
import app.mybooks.sources.purchase.*
import kotlinx.coroutines.CancellationException

internal typealias PurchaseOffersLoader = suspend (CatalogBook, List<CatalogBook>, Boolean) -> PurchaseOffers
internal val LocalPurchaseOffersLoader = staticCompositionLocalOf<PurchaseOffersLoader?> { null }

/** Persistent and reversible: completion, actual acquisition and saved taste jointly control this insight. */
@Composable internal fun EnjoyedBookInsight(app: AudiobookApp, book: CatalogBook, local: Book?, taste: List<Taste>, exactOffers: List<CatalogBook>, modifier: Modifier = Modifier) {
    if (!CommercePolicy.allowsPurchases) return
    val liked = local != null && taste.any { it.verdict == "liked" && catalogWorkKey(it.book) == catalogWorkKey(local.discoveryBook()) }
    if (local == null || !shouldOfferBookSupport(local) || !liked) return
    val loader = LocalPurchaseOffersLoader.current
    var offers by remember(local.id, catalogWorkKey(book)) { mutableStateOf<PurchaseOffers?>(null) }
    var loading by remember(local.id) { mutableStateOf(true) }
    var retry by remember(local.id) { mutableIntStateOf(0) }
    var lastForcedRetry by remember(local.id) { mutableIntStateOf(0) }
    var expanded by remember(local.id) { mutableStateOf(false) }
    var nativeDetails by remember(local.id) { mutableStateOf<CatalogBook?>(null) }
    var browserError by remember(local.id) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    LaunchedEffect(book, exactOffers, retry) {
        loading = true
        val force = retry > lastForcedRetry
        if (force) lastForcedRetry = retry
        try { offers = loader?.invoke(book, exactOffers, force) ?: app.purchaseOffers.load(book, exactOffers, force = force) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { offers = PurchaseOffers(emptyList(), emptyList(), warning = "Purchase links could not be checked.") }
        finally { loading = false }
    }
    val native = remember(book, exactOffers) { PurchaseOfferResolver.matchedNativeOffers(book, exactOffers) }
    val nativeNames = native.map { it.sourceId.lowercase() }.toSet()
    val merchants = offers?.merchants.orEmpty().filter { PurchaseOfferResolver.safeMerchantUrl(it) != null }.filterNot { merchant -> nativeNames.any { merchant.label.lowercase().contains(it) } }
    val rowCount = native.size + merchants.size
    val visibleLimit = if (expanded) rowCount else 4
    Box(modifier.fillMaxWidth().testTag("book-support-insight")) {
        Surface(Modifier.fillMaxWidth().padding(top = 13.dp), shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.book_support_insight_pretitle), style = MaterialTheme.typography.labelMedium, color = Muted)
                Text(stringResource(R.string.book_support_insight_heading), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (loading && offers == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                native.take(visibleLimit).forEach { offer ->
                    InsightShopRow(if (offer.sourceId == "downpour") "Downpour" else "Kobo", stringResource(R.string.book_support_edition_options), audiobook = true, native = true) {
                        nativeDetails = offer
                    }
                }
                merchants.take((visibleLimit - native.size).coerceAtLeast(0)).forEach { merchant ->
                    InsightShopRow(merchant.label, stringResource(if (merchant.format == PurchaseFormat.AUDIOBOOK) R.string.book_support_audiobook_options else R.string.book_support_check_format),
                        audiobook = merchant.format == PurchaseFormat.AUDIOBOOK, native = false) {
                        browserError = runCatching { PurchaseOfferResolver.safeMerchantUrl(merchant)?.let(uri::openUri) }.isFailure
                    }
                }
                if (rowCount > 4) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                    Text(stringResource(if (expanded) R.string.book_support_fewer_shops else R.string.book_support_more_shops))
                }
                if (!loading && (rowCount == 0 || offers?.warning != null || offers?.stale == true)) {
                    Text(stringResource(if (rowCount == 0) R.string.book_support_no_purchase_links else R.string.book_support_stale_links), style = MaterialTheme.typography.bodySmall, color = Muted)
                    TextButton(onClick = { retry++ }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text(stringResource(R.string.book_support_retry)) }
                }
                if (browserError) Text(stringResource(R.string.book_support_browser_error), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        Surface(Modifier.align(Alignment.TopStart).padding(start = 16.dp).testTag("book-support-heart-badge"), color = Paper, shape = CircleShape) {
            Icon(Icons.Rounded.Favorite, null, Modifier.padding(4.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
    nativeDetails?.let { offer ->
        AlertDialog(onDismissRequest = { nativeDetails = null }, title = { Text(if (offer.sourceId == "downpour") "Downpour" else "Kobo") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(offer.title, style = MaterialTheme.typography.titleSmall)
                app.nativeSourceUi[offer.sourceId]?.CatalogActions(offer)
            } },
            confirmButton = { TextButton(onClick = { nativeDetails = null }) { Text(stringResource(R.string.book_support_close)) } })
    }
}

@Composable private fun InsightShopRow(label: String, detail: String, audiobook: Boolean, native: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(if (audiobook) Icons.Rounded.Headphones else Icons.Rounded.ShoppingBag, null, Modifier.size(20.dp), tint = Muted)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Icon(if (native) Icons.Rounded.ChevronRight else Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp), tint = Muted)
    }
}
