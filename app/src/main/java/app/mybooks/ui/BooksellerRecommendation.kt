package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.orderSources
import app.mybooks.sources.BooksellerRecommendation
import app.mybooks.sources.purchase.CommercePolicy
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceInfo

internal fun detailBooksellerRecommendation(book: CatalogBook, offers: List<CatalogBook>, order: List<String>): BooksellerRecommendation? =
    (listOf(book) + orderSources(offers, order) { it.sourceId }).asSequence().flatMap { offer ->
        offer.booksellerRecommendations.asSequence().filter { it.sourceId == offer.sourceId && it.recordingId == offer.id }
    }.firstOrNull { it.text.isNotBlank() && it.person.isNotBlank() && it.bookshop.isNotBlank() && it.sourceUrl.isNotBlank() }

@Composable internal fun BooksellerRecommendationSection(recommendation: BooksellerRecommendation, sources: List<SourceInfo>, safeUrl: String?) {
    val link = safeUrl?.takeIf { CommercePolicy.allowsEditionLink(recommendation.sourceId) && CommercePolicy.allowsNavigation(it) }
    var expanded by rememberSaveable(recommendation.sourceId, recommendation.recordingId, recommendation.person) { mutableStateOf(false) }
    var truncated by remember(recommendation) { mutableStateOf(false) }
    var error by remember(recommendation) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().testTag("bookseller-recommendation"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Bookseller recommendation", style = MaterialTheme.typography.labelLarge, color = Muted)
        Text(recommendation.text, style = MaterialTheme.typography.bodyLarge,
            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow })
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = link != null, onClickLabel = "Open recommendation on ${sourceLabel(sources, recommendation.sourceId)}") {
            error = runCatching { link?.let(uri::openUri) }.isFailure
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${recommendation.person}, ${recommendation.bookshop} · via ${sourceLabel(sources, recommendation.sourceId)}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
            if (link != null) Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
        if (truncated || expanded) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
            Text(if (expanded) "Show less" else "Read more")
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        if (error) Text("No browser could open this recommendation.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}
