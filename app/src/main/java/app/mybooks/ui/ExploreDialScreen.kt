@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.sources.*

/** Plain snapshot classes keep publication's state equality check O(1) on the UI thread. */
private class RankedExploreBooks(
    val picks: List<PersonalPick> = emptyList(), val workKeys: List<String> = emptyList(), val request: Any? = null,
)
/** Library and rating keys, keyed off the UI thread so hiding a marked or rated pick does not wait for a re-rank. */
private class ExploreExclusions(
    val savedCatalog: List<CatalogBook> = emptyList(), val excluded: Set<String> = emptySet(),
    val finished: Set<String> = emptySet(), val ready: Boolean = false,
    val ownership: RecommendationOwnership = RecommendationOwnership(emptyList()),
)

internal class ExploreDialUiState {
    val pendingSaves = mutableStateMapOf<String, Pair<CatalogBook, Long>>()
    val dismissals = mutableStateMapOf<String, Boolean>()
    val privateFeedback = mutableStateMapOf<String, Taste>()
    var distance by mutableStateOf<ExploreDistance?>(null)
    var freshGenre by mutableStateOf<String?>(null)
    var limit by mutableIntStateOf(6)
    val sessions = mutableMapOf<String, ExploreDialSession>()
    val catalogPools = mutableStateMapOf<String, List<CatalogBook>>()
    val trustedPools = mutableStateMapOf<String, Boolean>()
    val topicPools = mutableMapOf<String, List<BrowseTopic>>()
    val recommendationScroll = LazyListState()
}

/** Match public provider taxonomy; labels are not translated into opaque category IDs. */
internal fun dialCategoryTopics(topics: List<BrowseTopic>, genre: String): List<BrowseTopic> {
    val aliases = when (topicKey(genre)) {
        "literary", "literary fiction" -> setOf("literary fiction", "literature fiction", "literature and fiction", "literature", "literary", "litteratur", "skjonnlitteratur", "belletristik", "literatur fiktion")
        "nonfiction", "non fiction" -> setOf("nonfiction", "non fiction", "non fiction literature", "sakprosa", "faglitteratur", "sachbuch", "sachbucher")
        "fantasy" -> setOf("fantasy", "fantasy fiction", "science fiction fantasy", "science fiction and fantasy")
        "science fiction" -> setOf("science fiction", "science fiction fantasy", "science fiction and fantasy", "scifi", "sci fi")
        else -> setOf(topicKey(genre))
    }
    return topics.filter { topicKey(it.label) in aliases }.sortedBy {
        val label = topicKey(it.label)
        if (topicKey(genre) in setOf("literary", "literary fiction")) when (label) {
            "literary fiction" -> 0
            "literary" -> 1
            "literature fiction", "literature and fiction" -> 2
            else -> 3
        } else if (label == topicKey(genre)) 0 else 1
    }
}

/** Six covers first; the full catalog browser remains one disclosure away. */
@Composable internal fun ExploreDialScreen(
    app: AudiobookApp, sources: List<SourceInfo>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>,
    candidates: List<CatalogBook>, loading: Boolean, uiState: ExploreDialUiState,
    loadTopics: suspend () -> BrowseTopicsBatch = app.sources::browseTopics,
    loadTopicCatalog: suspend (List<BrowseTopic>, String?, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = app.sources::browseTopicRefs,
    loadCatalog: suspend (String, String?, Boolean, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = { term, source, browse, update ->
        if (browse) app.sources.browseAll(term, source, update) else app.sources.searchAll(term, source, update)
    },
    onRate: () -> Unit, onBrowse: () -> Unit, onOpen: (CatalogGroup) -> Unit,
    detailed: Boolean = false, onSave: ((CatalogBook) -> Unit)? = null,
    additionalExcluded: Set<String> = emptySet(),
    onBrowseTarget: ((DiscoveryTarget) -> Unit)? = null,
    privateMode: Boolean = false,
) {
    val languageFilter by remember(app) { LanguagePreferences.get(app) }.filter.collectAsStateWithLifecycle()
    val interests = remember(app) { InterestedRepository.get(app) }
    val storedInterested by interests.books.collectAsStateWithLifecycle()
    val interested = if (privateMode) emptyList() else storedInterested
    val archive = remember(app) { RecommendationArchive.get(app) }
    val archived by archive.keys.collectAsStateWithLifecycle()
    val pendingSaved = uiState.pendingSaves
    val ownershipLibrary by app.library.books.collectAsStateWithLifecycle(saved)
    val pendingSaveSnapshot = pendingSaved.toMap()
    LaunchedEffect(pendingSaveSnapshot) {
        val now = android.os.SystemClock.elapsedRealtime()
        val nextExpiry = pendingSaveSnapshot.values.minOfOrNull { it.second + 3_000 } ?: return@LaunchedEffect
        kotlinx.coroutines.delay((nextExpiry - now).coerceAtLeast(0))
        val expiredAt = android.os.SystemClock.elapsedRealtime()
        pendingSaveSnapshot.filterValues { it.second + 3_000 <= expiredAt }.keys.forEach { pendingSaved.remove(it) }
    }
    val locallyHidden = uiState.dismissals
    val sessionTaste = if (privateMode) taste.filterNot { catalogWorkKey(it.book) in uiState.privateFeedback } + uiState.privateFeedback.values else taste
    var actionBook by remember { mutableStateOf<CatalogBook?>(null) }
    val actionScope = rememberCoroutineScope()
    var interestError by remember { mutableStateOf<String?>(null) }
    var seriesReadSeed by remember { mutableStateOf<CatalogBook?>(null) }
    var seriesReadUndo by remember { mutableStateOf<SeriesReadUndo?>(null) }
    var singleBookReadUndo by remember { mutableStateOf(false) }
    var community by remember { mutableStateOf<app.mybooks.recommendations.SeriesPicks?>(null) }
    val communityRanks by app.seriesPicks.ranks.collectAsStateWithLifecycle()
    LaunchedEffect(app, privateMode) { if (!privateMode) community = app.seriesPicks.load(false) }
    var litRpg by remember { mutableStateOf<LitRpgPickContext?>(null) }
    LaunchedEffect(community, communityRanks, saved) {
        litRpg = withContext(Dispatchers.Default) { community?.let { index ->
            LitRpgPickContext(index, communityRanks, saved.filter(PersonalDiscovery::hasListened).mapNotNull { index.match(it)?.id }.toSet())
        } }
    }
    fun dismissRecommendation(book: CatalogBook, dislike: Boolean) {
        val key = catalogWorkKey(book)
        locallyHidden[key] = true
        if (privateMode && dislike) uiState.privateFeedback[key] = Taste(book, "disliked")
        if (!privateMode) actionScope.launch {
            try {
                if (dislike) app.discovery.preferLess(book) else archive.archive(book)
                interestError = null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { locallyHidden.remove(key); interestError = "Your preference could not be saved. Try again." }
        }
    }
    val prefs = remember(app) { app.getSharedPreferences("explore-dial", 0) }
    val likedTaste = remember(taste) { taste.any { it.verdict == "liked" } }
    val initialSignals = likedTaste || saved.isNotEmpty() || follows.isNotEmpty()
    val distance = if (privateMode) uiState.distance ?: ExploreDistance.Close else if (!initialSignals && interested.isEmpty()) ExploreDistance.Close else uiState.distance ?: runCatching { ExploreDistance.valueOf(prefs.getString("position", null) ?: if (initialSignals) "StepOut" else "Close") }.getOrDefault(ExploreDistance.Close)
    val freshGenre = uiState.freshGenre
    val limit = uiState.limit
    val sourceScope = remember(sources) { sources.map { it.id }.sorted().joinToString("|") }
    val session = uiState.sessions.getOrPut("$sourceScope:$distance:$freshGenre") { ExploreDialSession() }
    val rated = remember(taste) { taste.count { it.verdict == "liked" || it.verdict == "disliked" } }
    val hasSignals = likedTaste || saved.isNotEmpty() || interested.isNotEmpty() || follows.isNotEmpty()
    val categoryKey = "$sourceScope:$freshGenre"
    var categoryBooks by remember(freshGenre, sourceScope) { mutableStateOf(uiState.catalogPools[categoryKey].orEmpty()) }
    var categoryTrusted by remember(freshGenre, sourceScope) { mutableStateOf(uiState.trustedPools[categoryKey] == true) }
    var categoryLoading by remember(freshGenre, sourceScope) { mutableStateOf(false) }
    var categoryError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(freshGenre, sources) {
        val genre = freshGenre ?: return@LaunchedEffect
        if (categoryBooks.isNotEmpty()) return@LaunchedEffect
        categoryLoading = true; categoryError = null
        try {
            val taxonomy = uiState.topicPools[sourceScope] ?: loadTopics().topics.also { uiState.topicPools[sourceScope] = it }
            val topics = dialCategoryTopics(taxonomy, genre)
            val searchGenre = if (genre == "Literary") "literary fiction" else genre
            val batch = if (topics.isNotEmpty()) loadTopicCatalog(topics, null) { partial ->
                if (partial.books.isNotEmpty()) {
                    categoryTrusted = true; categoryBooks = partial.books
                    uiState.catalogPools[categoryKey] = partial.books; uiState.trustedPools[categoryKey] = true
                }
            } else loadCatalog(searchGenre, null, false) {}
            categoryTrusted = topics.isNotEmpty() && batch.books.isNotEmpty()
            categoryBooks = if (batch.books.isNotEmpty()) batch.books else loadCatalog(genre, null, false) {}.books
            uiState.catalogPools[categoryKey] = categoryBooks
            uiState.trustedPools[categoryKey] = categoryTrusted
            categoryError = if (batch.failures.isNotEmpty()) "Some catalogs could not be checked." else null
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { categoryError = "Could not check this category. Try another category or browse the catalogs." }
        finally { categoryLoading = false }
    }
    var starterCatalog by remember(sourceScope) { mutableStateOf(emptyList<CatalogBook>()) }
    var starterLoading by remember { mutableStateOf(false) }
    LaunchedEffect(sources) {
        starterLoading = true
        try {
            val covered = withContext(Dispatchers.Default) {
                candidates.size >= 18 && candidates.asSequence().flatMap { it.tags.asSequence() }
                    .map(::topicKey).distinct().take(3).count() >= 3
            }
            if (covered) return@LaunchedEffect
            val topics = uiState.topicPools[sourceScope] ?: loadTopics().topics.also { uiState.topicPools[sourceScope] = it }
            // Fetch each lane independently; a listener’s familiar default topic cannot hide the detour pool.
            coroutineScope {
                val gate = Semaphore(2)
                listOf("Literary fiction", "Fantasy", "Science fiction", "Mystery", "Romance", "History").map { genre -> async {
                    gate.withPermit {
                        try {
                            withTimeoutOrNull(30_000) {
                                val refs = dialCategoryTopics(topics, genre).take(4)
                                val batch = if (refs.isNotEmpty()) loadTopicCatalog(refs, null) { partial ->
                                    starterCatalog = (starterCatalog + partial.books).distinctBy { it.sourceId to it.id }
                                } else loadCatalog(genre, null, false) { partial ->
                                    starterCatalog = (starterCatalog + partial.books).distinctBy { it.sourceId to it.id }
                                }
                                val books = if (batch.books.isNotEmpty()) batch.books else loadCatalog(genre, null, false) {}.books
                                starterCatalog = (starterCatalog + books).distinctBy { it.sourceId to it.id }
                                val laneKey = "$sourceScope:${if (genre == "Literary fiction") "Literary" else genre}"
                                if (books.isNotEmpty()) {
                                    uiState.catalogPools[laneKey] = books
                                    uiState.trustedPools[laneKey] = refs.isNotEmpty() && batch.books.isNotEmpty()
                                }
                                books
                            }.orEmpty()
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    }
                } }.awaitAll().flatten().distinctBy { it.sourceId to it.id }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { categoryError = "Some catalogs could not be checked. Browse still shows available books." }
        finally { starterLoading = false }
    }
    val enabledIds = remember(sources) { sources.map { it.id }.toSet() }
    // Capture immutable pool lists on the UI thread; flatten, filter and normalize on the worker.
    val sharedPools = uiState.catalogPools.filterKeys { it.startsWith("$sourceScope:") }.values.toList()
    val rankingRequest = remember(distance, freshGenre, sourceScope, categoryBooks, candidates, starterCatalog,
        sharedPools, additionalExcluded, languageFilter, saved, follows, sessionTaste, interested, litRpg, categoryTrusted) { Any() }
    val exclusions by produceState(ExploreExclusions(), saved, ownershipLibrary, sessionTaste, additionalExcluded, archived, privateMode) {
        value = withContext(Dispatchers.Default) {
            val savedCatalog = saved.map { it.discoveryBook() }
            val savedKeys = savedCatalog.map(::catalogWorkKey)
            ExploreExclusions(savedCatalog,
                additionalExcluded + (if (privateMode) emptySet() else archived) + sessionTaste.filter { it.verdict != "liked" }
                    .map { catalogWorkKey(it.book) } + savedKeys,
                saved.indices.filter { saved[it].finished }.map { savedKeys[it] }.toSet(), ready = true, ownership = RecommendationOwnership(ownershipLibrary.map { it.discoveryBook() }))
        }
    }
    val ranking by key(distance, freshGenre, sourceScope) {
        produceState(RankedExploreBooks(), rankingRequest) {
            value = withContext(Dispatchers.Default) {
                val pool = (if (freshGenre != null) categoryBooks else candidates + starterCatalog + sharedPools.flatten())
                    .filter { it.sourceId in enabledIds && (additionalExcluded.isEmpty() || catalogWorkKey(it) !in additionalExcluded) }
                    .filterLanguages(languageFilter).distinctBy { it.sourceId to it.id }
                val picks = ExploreDialRanking.rank(pool, saved, follows, sessionTaste, interested, distance,
                    freshGenre, litRpg.takeUnless { privateMode }, categoryTrusted)
                RankedExploreBooks(picks, picks.map { catalogWorkKey(it.group.book) }, rankingRequest)
            }
        }
    }
    val rankingComputing = ranking.request !== rankingRequest
    // Filling slots stops at the first free picks, so this stays cheap on the UI thread and hides a
    // marked, rated or saved pick against the last ranking without waiting for the next one.
    val immediateHidden = locallyHidden.keys.toSet()
    val addedBooks = pendingSaved.values.map { it.first }
    val pendingOwnership = remember(addedBooks) { RecommendationOwnership(addedBooks) }
    val visible = remember(session, ranking, exclusions, limit, languageFilter, immediateHidden, pendingOwnership) {
        // A newly selected distance/category starts with placeholders, even for a previously visited session.
        if (ranking.request == null || !exclusions.ready) emptyList() else {
            val groups = mutableMapOf<String, CatalogGroup?>()
            fun filtered(pick: PersonalPick): CatalogGroup? {
                val key = pick.group.key
                if (key !in groups) groups[key] = listOf(pick.group).filterLanguages(languageFilter).firstOrNull()
                return groups[key]
            }
            session.visible(ranking.picks, exclusions.excluded + immediateHidden, limit, requireRanked = ranking.request === rankingRequest, hidden = { filtered(it) == null || it.group.offers.any { offer -> exclusions.ownership.contains(offer) || pendingOwnership.contains(offer) } })
                .mapNotNull { pick -> filtered(pick)?.let { pick.copy(group = it) } }
        }
    }
    val newCount = remember(ranking, visible) {
        val visibleKeys = visible.map { catalogWorkKey(it.group.book) }.toSet()
        ranking.workKeys.count { it !in visibleKeys }
    }
    val pending = loading || categoryLoading || starterLoading || rankingComputing || !exclusions.ready
    seriesReadSeed?.let { seed ->
        val savedCatalog = exclusions.savedCatalog
        val known = remember(candidates, savedCatalog) { candidates + savedCatalog }
        SeriesReadSelectionSheet(seed, known = known,
            load = { target, force, cached -> app.discovery.load(target, force, cached) },
            save = { value, checked ->
                seriesReadUndo = app.library.markSeriesRead(value, checked)
                singleBookReadUndo = false
            },
            onDiscovered = {}, onDismiss = { seriesReadSeed = null })
    }
    actionBook?.let { book ->
        AlertDialog(onDismissRequest = { actionBook = null }, title = { Text(book.title) },
            text = { Column {
                TextButton(onClick = { actionBook = null; dismissRecommendation(book, false) }) { Text("Archive recommendation") }
                TextButton(onClick = { actionBook = null; dismissRecommendation(book, true) }) { Text("Thumbs down · recommend less") }
                Text("Archiving only hides this recommendation. Thumbs down also changes future suggestions. Neither marks it read.", style = MaterialTheme.typography.bodySmall)
            } }, confirmButton = { TextButton(onClick = { actionBook = null }) { Text("Done") } })
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = if (detailed) uiState.recommendationScroll else androidx.compose.foundation.lazy.rememberLazyListState(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = if (detailed && seriesReadUndo != null) 104.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (privateMode) item("private-session") { Text("Private session · ratings and dismissals stay here. Adding a book saves it to your library.", style = MaterialTheme.typography.bodySmall, color = Muted) }
            if (detailed) item("recommendations-header") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onRate) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to rating books") }
                    Text("Your recommendations", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                    TextButton(onClick = onRate) { Text("Rate more") }
                }
            } else item {
                Surface(onClick = onRate, color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Rounded.Favorite, null)
                        Column(Modifier.weight(1f)) {
                            Text("Rate books you’ve finished", style = MaterialTheme.typography.titleSmall)
                            Text(if (rated == 0) "A few ratings help find your next listen." else "$rated rated · recommendations follow your taste", style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (freshGenre == null) "Find your next listen" else "By genre", Modifier.weight(1f), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = { uiState.freshGenre = if (freshGenre == null) "Fantasy" else null; uiState.limit = 6 }) { Text(if (freshGenre == null) "Browse a genre" else "End") }
                    }
                    if (freshGenre != null) {
                        Text("Category picks, without your usual preferences.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Fantasy", "Romance", "Literary", "Nonfiction").forEach { genre -> FilterChip(freshGenre == genre, { uiState.freshGenre = genre; uiState.limit = 6 }, { Text(genre) }) }
                        }
                    } else {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            listOf(ExploreDistance.Close to "Close to home", ExploreDistance.StepOut to "A step out", ExploreDistance.Far to "Far afield").forEachIndexed { index, (value, label) ->
                                SegmentedButton(selected = distance == value, onClick = { uiState.distance = value; if (!privateMode) prefs.edit().putString("position", value.name).apply(); uiState.limit = 6 }, shape = SegmentedButtonDefaults.itemShape(index, 3), enabled = value == ExploreDistance.Close || hasSignals) { Text(label, style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                    }
                    Text(when {
                        freshGenre != null -> "Category picks from your enabled catalogs."
                        !hasSignals -> "Catalog picks until you rate or save a few books."
                        distance == ExploreDistance.Close -> "Familiar authors and themes, using the evidence available."
                        distance == ExploreDistance.StepOut -> "A different direction with something in common."
                        else -> "Literary detours connected by real affinities and supported ratings."
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            interestError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
            categoryError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
            if (pending && (detailed || visible.isEmpty())) item("recommendations-loading") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (detailed) Text(if (visible.isEmpty()) "Finding books for you…" else "Finding more books…",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            if (detailed && pending && visible.isEmpty()) item("recommendations-placeholders") {
                Column(Modifier.semantics { contentDescription = "Loading recommendations" }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    repeat(3) { RecommendationListRowPlaceholder() }
                }
            }
            if (!pending && visible.isEmpty()) item { Text("No supported recommendations here yet. Try another position or browse the catalogs.", style = MaterialTheme.typography.bodyMedium) }
            if (detailed) items(visible, key = { it.group.key }, contentType = { "recommendation" }) { pick ->
                val book = pick.group.book
                val isRead = remember(book, exclusions) { catalogWorkKey(book) in exclusions.finished }
                // Keyed by date so "Releases" turns into "Released" after midnight, as before.
                val today = java.time.LocalDate.now()
                val display = remember(book, today) { recommendationRowDisplay(book, today) }
                RecommendationListRow(pick, isRead,
                    onOpen = { onOpen(pick.group) }, onSave = onSave?.let { save -> { pendingSaved[catalogWorkKey(book)] = book to android.os.SystemClock.elapsedRealtime(); save(book) } },
                    onMarkRead = { actionScope.launch {
                        try {
                            val undo = app.library.setBookReadWithUndo(book, !isRead)
                            if (!isRead) {
                                seriesReadUndo = undo
                                singleBookReadUndo = true
                            }
                            interestError = null
                        }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { interestError = "Read state could not be saved. Try again." }
                    } },
                    onMarkSeriesRead = { seriesReadSeed = book },
                    onNarrator = onBrowseTarget?.let { browse -> { name -> browse(DiscoveryTarget("narrator", name)) } },
                    display = display, onArchive = { dismissRecommendation(book, false) }, onDislike = { dismissRecommendation(book, true) }, allowRead = !privateMode)
            } else {
            visible.chunked(3).forEach { row -> item(key = row.joinToString { it.group.key }, contentType = "covers") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { pick -> Column(Modifier.weight(1f).combinedClickable(onClick = { onOpen(pick.group) },
                        onLongClickLabel = "Book actions", onLongClick = { actionBook = pick.group.book })) {
                        Cover(pick.group.book.title, pick.group.book.coverUrl, Modifier.fillMaxWidth().aspectRatio(1f))
                        Text(pick.group.book.title, Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Text(pick.group.book.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { actionBook = pick.group.book }, contentPadding = PaddingValues(0.dp)) { Text("Actions", style = MaterialTheme.typography.labelSmall) }
                        if (pick.reason.isNotBlank()) Text(pick.reason, Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            } }
            }
            if (newCount > 0) item { OutlinedButton(onClick = { uiState.limit += 6 }, modifier = Modifier.fillMaxWidth()) { Text(if (detailed) "More recommendations" else if (limit == 6) "Six more like these" else "${minOf(newCount, 6)} more") } }
            item {
                HorizontalDivider()
                TextButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Browse the catalogs", style = MaterialTheme.typography.titleSmall)
                        Text("By genre, author or series", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Rounded.ChevronRight, null)
                }
            }
        }
        if (detailed && seriesReadUndo != null) Box(Modifier.align(Alignment.BottomCenter)) {
            SeriesReadUndoNotice(seriesReadUndo, onUndo = {
                seriesReadUndo?.let { undo -> actionScope.launch {
                    try { app.library.undoSeriesRead(undo); seriesReadUndo = null; interestError = null }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { interestError = "Read state could not be saved. Try again." }
                } }
            }, onDismiss = { seriesReadUndo = null }, message = if (singleBookReadUndo) "Marked read" else "Books marked read")
        }
    }
}
