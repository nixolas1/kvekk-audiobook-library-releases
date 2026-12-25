package app.mybooks.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.mybooks.data.*
import app.mybooks.sources.*
import kotlinx.coroutines.flow.first

internal data class SeriesOverview(
    val numbered: List<CatalogGroup>, val extras: List<CatalogGroup>,
    val next: CatalogGroup?, val playable: Book?, val saved: List<Book>,
)

/** Group only confident works before ordering: conflicting titles at one position stay visible. */
internal fun seriesOverview(target: DiscoveryTarget, candidates: List<CatalogBook>, saved: List<Book>): SeriesOverview {
    val members = saved.filter { matchesDiscoveryTarget(it.discoveryBook(), target) }
    val references = (candidates + members.map { it.discoveryBook() }).filter { matchesDiscoveryTarget(it, target) }
    val included = (references + candidates.filter { candidate ->
        candidate.sourceId == "audiobookbay" && references.any { verifiedAbbReference(candidate, it) }
    }).distinctBy { it.sourceId to it.id }
    val works = seriesWorkClusters(
        included, target.name,
    ).map { editions ->
        val named = editions.filter { isNamedSeriesWork(it, target.name) }
        val best = groupSeriesEditions(named.ifEmpty { editions }).first().preferred
        val positioned = editions.firstOrNull { SearchRanking.seriesPosition(it.series) != null }
        // The row carries the work's position even when the best-looking offer lacks it.
        val preferred = if (SearchRanking.seriesPosition(best.series) == null && positioned != null) best.copy(series = positioned.series) else best
        val position = SearchRanking.seriesPosition(preferred.series)
        val key = "${catalogWorkKey(preferred)}|series-position:${position ?: "unknown:${preferred.sourceId}:${preferred.id}"}"
        CatalogGroup(key, preferred, editions)
    }
    val reading = seriesReadingList(works, members)
    val resume = members.filter { it.hasAudio && !it.finished && (it.positionMs > 0 || it.trackIndex > 0) }
        .maxByOrNull { it.lastPlayedAt }
    val localNext = reading.next?.let { next ->
        val keys = next.offers.map(::catalogWorkKey).toSet()
        members.firstOrNull { it.hasAudio && catalogWorkKey(it.discoveryBook()) in keys }
    }
    return SeriesOverview(reading.numbered, reading.extras, reading.next, resume ?: localNext, members)
}

/** Shared destination for Library, Explore, Following and book details. Opening never mutates read state. */
@Composable internal fun SeriesDetailScreen(
    target: DiscoveryTarget, candidates: List<CatalogBook>, saved: List<Book>, loading: Boolean,
    followed: Boolean, onFollow: () -> Unit, onRead: (CatalogBook) -> Unit,
    onPlay: (Book) -> Unit, onOpenBook: (CatalogGroup) -> Unit, modifier: Modifier = Modifier,
    showTitle: Boolean = true,
    subscribed: Boolean = false, onSubscriptionChange: ((Boolean) -> Unit)? = null,
) {
    val overview = remember(target, candidates, saved) { seriesOverview(target, candidates, saved) }
    val finishedKeys = remember(overview) { finishedDiscoveryWorkKeys(overview.saved) }
    val known = remember(overview) { overview.numbered + overview.extras }
    val covers = remember(known) {
        val books = known.map { it.book }
        books.filter { !it.coverUrl.isNullOrBlank() }.take(5).ifEmpty { books.take(3) }
    }
    // The series visit owns the entrance, even while the lazy header is offscreen.
    val spread = remember(target) { Animatable(0f) }
    val hasMultipleCovers by rememberUpdatedState(covers.size > 1)
    LaunchedEffect(spread) {
        snapshotFlow { hasMultipleCovers }.first { it }
        spread.animateTo(1f, tween(560, easing = FastOutSlowInEasing))
    }
    var expanded by rememberSaveable(target.name, target.author) { mutableStateOf(emptyList<String>()) }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        item("summary") {
            val completed = finishedKeys
            val finished = known.count { it.finishedIn(completed) }
            Column(Modifier.padding(vertical = 12.dp)) {
                SeriesCoverBouquet(covers) { spread.value }
                if (known.isNotEmpty()) Spacer(Modifier.height(19.dp))
                Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (showTitle) {
                            Text(target.name, fontFamily = FontFamily.Serif, fontSize = 28.sp, lineHeight = 36.sp,
                                color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(4.dp))
                        }
                        target.author?.let {
                            Text("by $it", style = MaterialTheme.typography.bodyLarge, color = Muted, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("$finished of ${known.size} known books finished", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                    if (known.isNotEmpty()) LinearProgressIndicator(progress = { finished.toFloat() / known.size }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onFollow) {
                            Icon(if (followed) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                                contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(if (followed) "Unfollow series" else "Follow series")
                        }
                        onSubscriptionChange?.let { onChange ->
                            IconButton(
                                onClick = { onChange(!subscribed) },
                                modifier = Modifier.size(48.dp).semantics {
                                    selected = subscribed
                                    stateDescription = if (subscribed) "Subscribed" else "Not subscribed"
                                },
                            ) {
                                Icon(if (subscribed) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone,
                                    contentDescription = if (subscribed) "Unsubscribe from series notifications" else "Subscribe to series notifications",
                                    tint = if (subscribed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Series options") }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                known.firstOrNull()?.let { first -> DropdownMenuItem(text = { Text("Mark books read…") }, onClick = { menu = false; onRead(first.book) }) }
                            }
                        }
                    }
                    val playable = overview.playable
                    val next = overview.next
                    if (playable != null || next != null) Surface(
                        onClick = { if (playable != null) onPlay(playable) else onOpenBook(next!!) },
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val selected = playable?.discoveryBook() ?: next!!.book
                            NaturalCover(selected.title, selected.coverUrl, Modifier.width(72.dp), maxHeight = 100.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(if (playable != null && (playable.positionMs > 0 || playable.trackIndex > 0)) "Continue listening" else "Next unread", style = MaterialTheme.typography.labelLarge, color = Muted)
                                Text(selected.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleMedium)
                                Button(onClick = { if (playable != null) onPlay(playable) else onOpenBook(next!!) }) {
                                    Text(if (playable != null) { if (playable.positionMs > 0 || playable.trackIndex > 0) "Resume" else "Play" } else "Find audio")
                                }
                            }
                        }
                    }
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        fun androidx.compose.foundation.lazy.LazyListScope.section(label: String, groups: List<CatalogGroup>) {
            if (groups.isNotEmpty()) item(label) {
                Text(label, Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif)
            }
            items(groups, key = { "$label:${it.key}" }) { group ->
                Column {
                    val isRead = group.finishedIn(finishedKeys)
                    val rowTitle = seriesWorkDisplayTitle(group.offers, target.name)
                    SeriesEditionRow(group.book, { onOpenBook(group) }, isRead = isRead, editionCount = group.offers.size, expanded = group.key in expanded,
                        onToggleEditions = { expanded = if (group.key in expanded) expanded - group.key else expanded + group.key },
                        displayTitle = rowTitle)
                    if (group.key in expanded) group.offers.filter { it.sourceId != group.book.sourceId || it.id != group.book.id || rowTitle != group.book.title }.forEach { SeriesEditionRow(it, onOpenBook, isRead = isRead) }
                    HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                }
            }
        }
        section("Main sequence", overview.numbered)
        section("Extras and other positions", overview.extras)
        if (overview.numbered.isEmpty() && overview.extras.isEmpty()) item("empty") {
            Text(if (loading) "Checking known books…" else "No known books yet. Saved members remain available offline.", Modifier.padding(24.dp), color = Muted)
        }
        item("catalog-coverage") {
            Column(Modifier.padding(horizontal = 24.dp).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (overview.next == null && overview.playable == null && !loading &&
                    (overview.numbered.isNotEmpty() || overview.extras.isNotEmpty())) {
                    Text("Choose a known book above; the next unread position is not confirmed.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                var coverage by rememberSaveable(target.name, target.author) { mutableStateOf(false) }
                TextButton(onClick = { coverage = !coverage }) { Text(if (coverage) "Hide catalog coverage" else "About known books") }
                if (coverage) Text("Catalogs may be incomplete. Decimal, missing and conflicting positions are kept for review; they cannot confirm the next book.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

/** Decorative reading-order fan; the center cover remains above the side covers. */
@Composable private fun SeriesCoverBouquet(covers: List<CatalogBook>, spread: () -> Float) {
    if (covers.isEmpty()) return
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.fillMaxWidth().height(147.dp).clearAndSetSemantics { testTag = "series-cover-bouquet" }, contentAlignment = Alignment.Center) {
        covers.forEachIndexed { index, book ->
            val slot = index - (covers.size - 1) / 2f
            Box(Modifier.size(113.dp).zIndex(-abs(slot)).graphicsLayer {
                val position = slot * spread()
                translationX = position * 39.dp.toPx()
                translationY = abs(position) * 9.dp.toPx()
                rotationZ = position * 11f
                scaleX = 1f - .08f * abs(position)
                scaleY = scaleX
                transformOrigin = TransformOrigin(.5f, .9f)
                clip = false
            }.shadow(10.dp, shape, clip = false).clip(shape)) {
                Cover(book.title, book.coverUrl, Modifier.fillMaxSize())
            }
        }
    }
}
