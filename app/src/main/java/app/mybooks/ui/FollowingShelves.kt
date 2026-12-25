package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.data.DiscoveryResult
import app.mybooks.sources.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal enum class FollowingSort(val label: String) { Recent("Recent releases"), Alphabetical("Alphabetical") }
internal data class FollowingAuthor(val target: DiscoveryTarget, val recordings: List<CatalogGroup>) {
    fun newestReleased(today: LocalDate): LocalDate? = recordings.mapNotNull { recordingDay(it.book) }.filter { !it.isAfter(today) }.maxOrNull()
}
internal class FollowingCatalogState {
    var results by mutableStateOf(emptyMap<String, DiscoveryResult>())
    var authors by mutableStateOf(emptyList<FollowingAuthor>())
    var loading by mutableStateOf(false)
    var settled by mutableStateOf(emptySet<String>())
    var loadedScope: List<String>? = null
}

/** Bibliographic publication dates cannot order audiobook recordings. */
internal fun recordingDay(book: CatalogBook): LocalDate? = if (isMetadataOnly(book.sourceId) || book.sourceId == "library") null
    else book.releaseDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** Released newest first, then nearest scheduled recordings, then unknown dates. */
private fun recordingOrder(today: LocalDate): Comparator<CatalogBook> =
    compareBy<CatalogBook> { recordingDay(it)?.let { day -> if (day.isAfter(today)) 1 else 0 } ?: 2 }
        .thenBy { recordingDay(it)?.let { day -> if (day.isAfter(today)) day.toEpochDay() else -day.toEpochDay() } ?: Long.MAX_VALUE }

/** Keep source facts on their selected recording; unknown dates follow dated recordings. */
internal fun followingAuthors(follows: List<DiscoveryTarget>, results: Map<String, DiscoveryResult>, sort: FollowingSort, today: LocalDate = LocalDate.now()): List<FollowingAuthor> {
    val authors = follows.filter { it.kind == "author" }.map { target ->
        val matched = results[target.key]?.books.orEmpty().filter { matchesDiscoveryTarget(it, target) }
        val groups = groupCatalog(matched).map { group ->
            val recording = group.offers.sortedWith(recordingOrder(today).thenBy { it.sourceId }.thenBy { it.id }).first()
            group.copy(book = group.displayOffer(recording))
        }.sortedWith(Comparator<CatalogGroup> { a, b -> recordingOrder(today).compare(a.book, b.book) }.thenBy { discoveryName(it.book.title) })
        FollowingAuthor(target, groups)
    }
    return when (sort) {
        FollowingSort.Alphabetical -> authors.sortedBy { discoveryName(it.target.name) }
        FollowingSort.Recent -> authors.sortedWith(compareByDescending<FollowingAuthor> { it.newestReleased(today) }.thenBy { discoveryName(it.target.name) })
    }
}

/** Bound both cache work and active provider queries; never enqueue one query per followed author. */
internal suspend fun loadFollowingCatalogs(targets: List<DiscoveryTarget>,
    cached: suspend (List<DiscoveryTarget>) -> Map<String, DiscoveryResult>,
    load: suspend (DiscoveryTarget, Boolean, (DiscoveryResult) -> Unit) -> DiscoveryResult,
    force: Boolean = false, update: (String, DiscoveryResult, Boolean) -> Unit) = coroutineScope {
    val updates = Any()
    fun emit(key: String, result: DiscoveryResult, settled: Boolean) = synchronized(updates) { update(key, result, settled) }
    targets.chunked(2).forEach { batch ->
        val cache = try { cached(batch) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { emptyMap() }
        cache.forEach { (key, value) -> emit(key, value, false) }
        batch.map { target -> async {
            val result = try { load(target, force) { emit(target.key, it, false) } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { (cache[target.key] ?: DiscoveryResult(emptyList())).copy(warning = "Could not check this catalog. Try again.") }
            emit(target.key, result, true)
        } }.awaitAll()
    }
}

/** A single recovery action for visible shelves that retained books despite provider failures. */
internal fun followingCatalogNotice(follows: List<DiscoveryTarget>, authors: List<FollowingAuthor>, results: Map<String, DiscoveryResult>): Boolean =
    authors.any { author -> author.recordings.isNotEmpty() && results[author.target.key]?.warning != null &&
        follows.any { it.key == author.target.key } }

internal fun LazyListScope.followingShelves(follows: List<DiscoveryTarget>, state: FollowingCatalogState, sort: FollowingSort,
    onSort: (FollowingSort) -> Unit, onBrowse: (DiscoveryTarget) -> Unit, onOpen: (CatalogGroup) -> Unit,
    onRetry: () -> Unit, onExplore: () -> Unit, subscribedFollows: Set<String> = emptySet(),
    onSubscriptionChange: (DiscoveryTarget, Boolean) -> Unit = { _, _ -> }) {
    item("following-sort") {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Authors you follow", Modifier.weight(1f), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
            var menu by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { menu = true }) { Text(sort.label); Icon(Icons.Rounded.ExpandMore, null) }
                DropdownMenu(menu, { menu = false }) {
                    FollowingSort.entries.forEach { option -> DropdownMenuItem({ Text(option.label) }, { onSort(option); menu = false }) }
                }
            }
        }
        if (state.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp))
            Text("Checking followed catalogs…", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (!state.loading && followingCatalogNotice(follows, state.authors, state.results)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Some catalogs didn't respond, so shelves may be incomplete.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
    if (follows.isEmpty()) item("following-empty") {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Start with an author you enjoy", fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
            Text("Follow authors, narrators or series from book details.", color = Muted)
            OutlinedButton(onClick = onExplore) { Text("Explore books") }
        }
    }
    items(state.authors.filter { author -> follows.any { it.key == author.target.key } }, key = { it.target.key }, contentType = { "following-author" }) { author ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Browse ${author.target.name}") { onBrowse(author.target) }
                .padding(start = 24.dp, end = 24.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(author.target.name, Modifier.weight(1f), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
                val subscribed = author.target.key in subscribedFollows
                IconButton(onClick = { onSubscriptionChange(author.target, !subscribed) }, modifier = Modifier.size(48.dp)
                    .semantics {
                        selected = subscribed
                        contentDescription = if (subscribed) "Unsubscribe from ${author.target.name} notifications" else "Subscribe to ${author.target.name} notifications"
                        stateDescription = if (subscribed) "Subscribed" else "Not subscribed"
                    }) {
                    Icon(if (subscribed) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone, null,
                        tint = if (subscribed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null)
            }
            val warning = state.results[author.target.key]?.warning
            if (author.recordings.isEmpty()) Text(when {
                author.target.key !in state.settled -> "Checking this author's catalog…"
                warning != null -> "This catalog could not be checked."
                else -> "No matching books returned by your sources."
            }, Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
            if (author.recordings.isEmpty() && warning != null) TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Try catalogs again") }
            if (author.recordings.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(author.recordings, key = { it.key }) { group ->
                    Column(Modifier.width(140.dp).clickable(role = Role.Button, onClickLabel = "Open ${group.book.title}") { onOpen(group) }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NaturalCover(group.book.title, group.book.coverUrl, Modifier.fillMaxWidth(), maxHeight = 180.dp)
                        Text(group.book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(recordingDay(group.book)?.let { day ->
                            "${if (day.isAfter(LocalDate.now())) "Releases" else "Released"} ${day.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}"
                        } ?: "Recording date not listed", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    val others = follows.filter { it.kind != "author" }
    if (others.isNotEmpty()) item("following-other-heading") { Text("Series and narrators", Modifier.padding(start = 24.dp, top = 20.dp), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge) }
    items(others, key = { it.key }, contentType = { "following-other" }) { target ->
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Browse ${target.name}") { onBrowse(target) }
            .padding(horizontal = 24.dp).heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(target.name, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleMedium); Text(target.kind.replaceFirstChar { it.uppercase() }, color = Muted, style = MaterialTheme.typography.bodySmall) }
            if (target.kind == "series") {
                val subscribed = target.key in subscribedFollows
                IconButton(onClick = { onSubscriptionChange(target, !subscribed) }, modifier = Modifier.size(48.dp)
                    .semantics {
                        selected = subscribed
                        contentDescription = if (subscribed) "Unsubscribe from ${target.name} notifications" else "Subscribe to ${target.name} notifications"
                        stateDescription = if (subscribed) "Subscribed" else "Not subscribed"
                    }) {
                    Icon(if (subscribed) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone, null,
                        tint = if (subscribed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null)
        }
    }
}
