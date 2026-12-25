@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.mybooks.AudiobookApp
import app.mybooks.data.orderSources
import app.mybooks.data.sourceOrderRank
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.sources.*
import app.mybooks.sources.audible.AudibleMarkets
import app.mybooks.sources.audible.AudibleSource
import app.mybooks.sources.soulseek.SoulseekSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Optional enrichment belongs to this exact recording, and cannot erase known offer facts. */
internal fun detailRecordingExtras(offer: CatalogBook, detail: CatalogBook): CatalogBook {
    if (offer.sourceId != detail.sourceId || offer.id != detail.id) return offer
    return offer.copy(priceLabel = detail.priceLabel ?: offer.priceLabel, preview = detail.preview ?: offer.preview,
        description = TextSanitizer.bestDescription(listOf(offer.description, detail.description)),
        booksellerRecommendations = detail.booksellerRecommendations.ifEmpty { offer.booksellerRecommendations })
}

internal data class DetailSourceAccess(val ownedLibroIds: Set<String> = emptySet(), val loans: List<app.mybooks.sources.libby.LibbyLoan> = emptyList(), val holds: List<app.mybooks.sources.libby.LibbyHold> = emptyList())
internal val LocalDetailRecordingLoader = staticCompositionLocalOf<(suspend (CatalogBook) -> CatalogBook)?> { null }
internal val LocalDetailSourceSearchLoader = staticCompositionLocalOf<(suspend (String, String) -> CatalogSearchBatch)?> { null }
internal val LocalDetailLibbyConnectedOverride = staticCompositionLocalOf<Boolean?> { null }
internal val LocalDetailLibbyLoanDownload = staticCompositionLocalOf<((app.mybooks.sources.libby.LibbyLoan, CatalogBook) -> Unit)?> { null }
internal val LocalDetailSourceAccessLoader = staticCompositionLocalOf<(suspend (Boolean, Boolean, Boolean) -> DetailSourceAccess)?> { null }

internal val LocalDetailLoanManagement = staticCompositionLocalOf<(CatalogBook) -> Unit> { {} }

internal val LocalDetailSnackbar = staticCompositionLocalOf<SnackbarHostState?> { null }

private class DetailDismissGesture {
    var sheet: SheetState? = null
    var coordinates: LayoutCoordinates? = null
    var startOffset = 0f
    var velocity = 0f
    var lastEventAt = 0L
    val recent get() = SystemClock.uptimeMillis() - lastEventAt < 250
}

/** Native nested scrolling lets a downward gesture at the top dismiss details. */
@Composable internal fun BookDetailSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val minimumPull by rememberUpdatedState(with(density) { 160.dp.toPx() })
    val minimumFling by rememberUpdatedState(with(density) { 500.dp.toPx() })
    // Observe without consuming: native sheet/nested-scroll gestures still own movement.
    val gesture = remember { DetailDismissGesture() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { value ->
        value != SheetValue.Hidden || !gesture.recent ||
            ((gesture.sheet?.requireOffset() ?: gesture.startOffset) - gesture.startOffset) >= minimumPull || gesture.velocity >= minimumFling
    })
    SideEffect { gesture.sheet = sheetState }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .onGloballyPositioned { gesture.coordinates = it }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    val tracker = VelocityTracker()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        if (!change.pressed && !change.previousPressed) continue
                        val screenPosition = gesture.coordinates?.localToWindow(change.position) ?: change.position
                        if (change.pressed && !change.previousPressed) {
                            tracker.resetTracking()
                            gesture.startOffset = sheetState.requireOffset()
                            gesture.velocity = 0f
                        }
                        tracker.addPosition(change.uptimeMillis, screenPosition)
                        gesture.velocity = tracker.calculateVelocity().y
                        gesture.lastEventAt = SystemClock.uptimeMillis()
                    }
                }
            },
        sheetState = sheetState,
        containerColor = Paper, dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        SheetSystemBars()
        BackHandler(onBack = onDismiss)
        Box(Modifier.fillMaxSize()) {
            BookPreviewScope(content)
            LocalDetailSnackbar.current?.let { SnackbarHost(it, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)) }
        }
    }
}

internal const val COLLAPSED_CONTRIBUTOR_LIMIT = 3

/** Comma-separated names keep their order; blanks and the "Unknown author" placeholder (for authors) are dropped. */
internal fun parseContributors(raw: String?, filterUnknownAuthor: Boolean = false): List<String> = raw.orEmpty().split(',')
    .map(String::trim)
    .filter { it.isNotBlank() && !(filterUnknownAuthor && it.equals("Unknown author", ignoreCase = true)) }
    .distinct()

internal data class ContributorSlice(val visible: List<String>, val hiddenCount: Int)

/** Only lists longer than [COLLAPSED_CONTRIBUTOR_LIMIT] collapse; shorter lists always show in full. */
internal fun contributorSlice(names: List<String>, expanded: Boolean): ContributorSlice =
    if (expanded || names.size <= COLLAPSED_CONTRIBUTOR_LIMIT) ContributorSlice(names, 0)
    else ContributorSlice(names.take(COLLAPSED_CONTRIBUTOR_LIMIT), names.size - COLLAPSED_CONTRIBUTOR_LIMIT)

/** The toggle advertises the whole list, not just the names currently hidden. */
internal fun contributorToggleLabel(names: List<String>, expanded: Boolean): String =
    if (expanded) "Show less" else "Show all (${names.size})"

@Composable internal fun BookDetailHeader(book: CatalogBook, onBrowseTarget: (DiscoveryTarget) -> Unit, sample: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        NaturalCover(book.title, book.coverUrl, Modifier.widthIn(max = 176.dp), maxHeight = 200.dp)
        Spacer(Modifier.height(24.dp))
        Text(book.title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.headlineMedium)
        sample()
        val authors = parseContributors(book.author, filterUnknownAuthor = true)
        val narrators = parseContributors(book.narrator)
        val contributors = mutableListOf<@Composable () -> Unit>()
        if (authors.isNotEmpty()) contributors.add { ExpandableContributorColumn("By", authors, "author", book, onBrowseTarget) }
        if (narrators.isNotEmpty()) contributors.add { ExpandableContributorColumn("Narrated by", narrators, "narrator", book, onBrowseTarget) }
        if (contributors.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            DetailMetadataRow(contributors)
        }
        discoverySeries(book.series)?.let { series ->
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { onBrowseTarget(DiscoveryTarget("series", series, book.author)) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Icon(Icons.Rounded.CollectionsBookmark, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(book.series ?: series)
            }
        }
    }
}

/** The saved state is a readable status, never a second add or removal action. */
@Composable internal fun DetailLibraryButton(saved: Boolean, onAdd: () -> Unit = {}, modifier: Modifier = Modifier) {
    val buttonModifier = modifier.heightIn(min = 48.dp).semantics {
        if (saved) stateDescription = "Added to library"
    }
    if (saved) FilledTonalButton(onClick = {}, enabled = false, modifier = buttonModifier,
        colors = ButtonDefaults.filledTonalButtonColors(
            disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            disabledContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )) {
        Icon(Icons.Rounded.BookmarkAdded, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("Added to library")
    } else Button(onClick = onAdd, modifier = buttonModifier) {
        Icon(Icons.Rounded.BookmarkAdd, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("Add to library")
    }
}

/** Equal centered cells share a top label baseline without independent button padding. */
@Composable internal fun DetailMetadataRow(cells: List<@Composable () -> Unit>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        cells.forEach { cell -> Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) { cell() } }
    }
}

/** One centered contributor cell. Lists longer than the limit collapse so long anthologies stay scannable. */
@Composable private fun ExpandableContributorColumn(
    label: String, names: List<String>, kind: String, book: CatalogBook, onBrowseTarget: (DiscoveryTarget) -> Unit,
) {
    var expanded by rememberSaveable(book.sourceId, book.id, kind) { mutableStateOf(false) }
    val slice = contributorSlice(names, expanded)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        slice.visible.forEachIndexed { index, name ->
            Text(name + if (index < slice.visible.lastIndex) "," else "",
                modifier = Modifier.clickable(onClickLabel = "Browse $name") { onBrowseTarget(DiscoveryTarget(kind, name)) },
                color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
        }
        if (names.size > COLLAPSED_CONTRIBUTOR_LIMIT) {
            TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                Text(contributorToggleLabel(names, expanded))
            }
        }
    }
}

/** Keep returned ABB results reachable without implying a confirmed recording match. */
@Composable internal fun UnmatchedSourceResultsCard(source: SourceInfo, resultCount: Int, onShowResults: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SourceLogo(source.id)
                Spacer(Modifier.width(8.dp))
                Text(source.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onShowResults) {
                    Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Show results")
                }
            }
            Text("$resultCount result${if (resultCount == 1) "" else "s"} · No confirmed match",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Match conservatively: no different author, sequel, bundle or conflicting volume can become an offer. */
internal fun matchingDetailOffers(seed: CatalogBook, candidates: List<CatalogBook>): List<CatalogBook> {
    val verifiedSeed = candidates.firstOrNull { it.sourceId == seed.sourceId && it.id == seed.id && it.abbEvidence != null } ?: seed
    val position = SearchRanking.seriesPosition(verifiedSeed.series)
    return candidates.filter { candidate ->
        val sameRecord = seed.sourceId == candidate.sourceId && seed.id == candidate.id
        val candidatePosition = SearchRanking.seriesPosition(candidate.series)
        (sameRecord || sameDetailWork(verifiedSeed, candidate)) &&
            (position == null || candidatePosition == null || position == candidatePosition)
    }.distinctBy { it.sourceId to it.id }
}

/** Keeps the default Libby test tag on the primary card while disambiguating extra library cards. */
internal fun detailLibbyCardTagSuffix(offer: CatalogBook, isFirstLibbyCard: Boolean): String =
    if (isLibbySourceId(offer.sourceId) && !isFirstLibbyCard) "-${offer.id}" else ""

/** Display grouping only. Lending authority is checked against the registry implementation. */
internal fun isLibbySourceId(sourceId: String) = sourceId == "no.deichman.libby"

/** Stable source order, keeping metadata catalogs out of the audio-source disclosure. */
internal fun detailSourceGroups(sources: List<SourceInfo>, preferredOrder: List<String> = emptyList()): Pair<List<SourceInfo>, List<SourceInfo>> {
    val (metadata, audio) = sources.partition { isMetadataOnly(it.id) }
    return orderSources(audio, preferredOrder) { it.id } to metadata
}

/** Native disclosure targets stay usable while keeping low-priority sources out of the main comparison. */
@Composable private fun DetailDisclosureRow(label: String, expanded: Boolean, tag: String, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
        .clickable(onClickLabel = if (expanded) "Collapse $label" else "Expand $label", onClick = onToggle)
        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = Muted)
        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = Muted)
    }
}

@Composable private fun UnmatchedDetailSourceRow(source: SourceInfo, hasResults: Boolean, error: String?, onShowResults: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceLogo(source.id)
            Text(source.name, style = MaterialTheme.typography.labelLarge)
        }
        if (error != null) {
            var errorOpen by rememberSaveable(source.id) { mutableStateOf(false) }
            TextButton(onClick = { errorOpen = !errorOpen }, contentPadding = PaddingValues(0.dp)) { Text(if (errorOpen) "Hide error" else "Could not check · Show error") }
            if (errorOpen) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } else Text(if (hasResults) "Results found, but none matched this title and author." else "No matching title found.", color = Muted, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onShowResults, contentPadding = PaddingValues(0.dp)) {
            Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text(if (hasResults) "Show results" else "More results")
        }
    }
}

/** Next means the next main-numbered book after this title, never an inferred gap or an omnibus. */
internal fun detailNextInSeries(seed: CatalogBook, candidates: List<CatalogBook>, saved: List<Book>): CatalogGroup? {
    val series = discoverySeries(seed.series) ?: return null
    val seedPosition = SearchRanking.seriesPosition(seed.series) ?: return null
    if (seedPosition <= 0 || seedPosition % 1.0 != 0.0) return null
    val authors = LocalRecommender.authorsOf(seed.author).toSet()
    if (authors.isEmpty() || "unknown author" in authors) return null
    val matching = candidates.filter {
        discoveryName(discoverySeries(it.series).orEmpty()) == discoveryName(series) &&
            LocalRecommender.authorsOf(it.author).toSet() == authors
    }
    val ordered = seriesReadingList(groupCatalog(matching), emptyList()).numbered
    val byPosition = ordered.groupBy { SearchRanking.seriesPosition(it.book.series) }
    val finished = saved.filter { it.finished }.map { catalogWorkKey(it.discoveryBook()) }.toSet()
    var expected = seedPosition + 1
    while (true) {
        val entries = byPosition[expected] ?: return null
        if (entries.size != 1) return null
        val candidate = entries.single()
        if (catalogWorkKey(candidate.book) !in finished) return candidate
        expected++
    }
}

/** Shared by saved-library and catalog entry points. Each opened book gets its own cancellable lookup. */
@Composable internal fun BookSourcesAndNext(
    app: AudiobookApp, group: CatalogGroup, sources: List<SourceInfo>, saved: List<Book>,
    onDownload: (CatalogBook) -> Unit, onSignIn: (String) -> Unit,
    onCheckAudibleLibrary: (CatalogBook) -> Unit, onBrowseTarget: (DiscoveryTarget) -> Unit,
    onOpenBook: (CatalogGroup) -> Unit, onMetadata: (CatalogBook) -> Unit = {}, onOffers: (List<CatalogBook>) -> Unit = {}, personalActions: @Composable () -> Unit = {}, relatedActions: @Composable () -> Unit = {},
    primaryAudibleAsin: String? = null,
    primaryDownloadKey: String? = null,
    beforeSources: (@Composable (CatalogBook?) -> Unit)? = null,
    targetBook: Book? = null,
) {
    val selected by app.sources.discoverySelection.collectAsStateWithLifecycle()
    val enabled = sources.filter { sourceEnabled(selected, it.id) }
    // This boundary owns eligibility even for nested details and reusable fixtures
    // that supply installed sources. Changing it cancels requests and open sheets.
    key(enabled.map { it.id }) {
        EnabledBookSourcesAndNext(app, group.copy(offers = group.offers.filter { offer ->
            enabled.any { detailSourceContains(it.id, offer.sourceId) }
        }), enabled, saved, onDownload, onSignIn, onCheckAudibleLibrary, onBrowseTarget,
            onOpenBook, onMetadata, onOffers, personalActions, relatedActions,
            primaryAudibleAsin, primaryDownloadKey, beforeSources, targetBook)
    }
}

@Composable private fun EnabledBookSourcesAndNext(
    app: AudiobookApp, group: CatalogGroup, sources: List<SourceInfo>, saved: List<Book>,
    onDownload: (CatalogBook) -> Unit, onSignIn: (String) -> Unit,
    onCheckAudibleLibrary: (CatalogBook) -> Unit, onBrowseTarget: (DiscoveryTarget) -> Unit,
    onOpenBook: (CatalogGroup) -> Unit, onMetadata: (CatalogBook) -> Unit = {}, onOffers: (List<CatalogBook>) -> Unit = {}, personalActions: @Composable () -> Unit = {}, relatedActions: @Composable () -> Unit = {},
    primaryAudibleAsin: String? = null,
    primaryDownloadKey: String? = null,
    beforeSources: (@Composable (CatalogBook?) -> Unit)? = null,
    targetBook: Book? = null,
) {
    val audibleAccounts by app.sources.accounts.collectAsStateWithLifecycle()
    val confirmedAudibleIds by app.sources.audible.confirmedLibraryIds.collectAsStateWithLifecycle()
    var results by remember(group.key) { mutableStateOf(group.offers) }
    var libraryCheckUnavailable by remember(group.key) { mutableStateOf(false) }
    val hasAudibleOffer = results.any { it.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID) }
    LaunchedEffect(group.key, audibleAccounts, hasAudibleOffer) {
        if (hasAudibleOffer) try { app.sources.audible.ensureLibraryConfirmation(); libraryCheckUnavailable = false }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { libraryCheckUnavailable = true }
    }
    var loading by remember(group.key) { mutableStateOf(true) }
    var warning by remember(group.key) { mutableStateOf<String?>(null) }
    var failures by remember(group.key) { mutableStateOf(emptyMap<String, String>()) }
    var searched by remember(group.key) { mutableStateOf(emptyList<CatalogBook>()) }
    var exploringSource by remember(group.key) { mutableStateOf<SourceInfo?>(null) }
    var retry by remember(group.key) { mutableIntStateOf(0) }
    var sourcesExpanded by rememberSaveable(group.key) { mutableStateOf(!detailReleaseIsFuture(group.book.releaseDate)) }
    val sourceSectionState = rememberSaveableStateHolder()
    val sourceKey = sources
    var recordingDetails by remember(group.key, retry) { mutableStateOf<Map<Pair<String, String>, CatalogBook>>(emptyMap()) }
    var requestedRecordings by remember(group.key) { mutableStateOf<Map<String, CatalogBook>>(emptyMap()) }
    fun eligible(book: CatalogBook) = sources.any { detailSourceContains(it.id, book.sourceId) }
    fun eligibleBatch(batch: CatalogSearchBatch) = batch.copy(
        books = batch.books.filter(::eligible), failures = batch.failures.filterKeys { id -> sources.any { detailSourceContains(it.id, id) } })
    val detailCandidates = ((listOf(group.book) + matchingDetailOffers(group.book, results))
        .distinctBy { it.sourceId to it.id }.take(10) + requestedRecordings.values).filter(::eligible).distinctBy { it.sourceId to it.id }
    val recordingLoader = LocalDetailRecordingLoader.current
    val detailCandidateKeys = detailCandidates.map { it.sourceId to it.id }
    LaunchedEffect(group.key, detailCandidateKeys, retry) {
        val gate = Semaphore(3)
        coroutineScope {
            detailCandidates.filter { (it.sourceId to it.id) !in recordingDetails }.map { offer -> async {
                gate.withPermit {
                    try {
                        val detail = withTimeoutOrNull(5_000) { recordingLoader?.invoke(offer) ?: app.sources.detail(offer) } ?: return@withPermit
                        if (detail.sourceId == offer.sourceId && detail.id == offer.id) {
                            recordingDetails = recordingDetails + ((offer.sourceId to offer.id) to detail)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Optional details never hide the existing recording. */ }
                }
            } }.awaitAll()
        }
    }
    val detailCatalogLoader = LocalDetailCatalogLoader.current
    LaunchedEffect(group.key, sourceKey, retry) {
        loading = true; warning = null
        try {
            val batch = searchDetailCatalogs(group.book,
                abbEnabled = detailCatalogLoader == null && sources.any { it.id == "audiobookbay" } && app.sources.discoveryEnabled("audiobookbay"),
                searchAll = { query -> eligibleBatch(detailCatalogLoader?.invoke(query) ?: app.sources.searchAll(query, onUpdate = { update ->
                    val partial = eligibleBatch(update)
                    failures = partial.failures; searched = partial.books
                    results = (matchingDetailOffers(group.book, partial.books) + group.offers).distinctBy { it.sourceId to it.id }
                })) },
                searchAbb = { query -> app.sources.searchAll(query, sourceId = "audiobookbay") },
                loadDetail = { if (eligible(it)) app.sources.detail(it) else it })
            failures = batch.failures; searched = batch.books
            results = (matchingDetailOffers(group.book, batch.books) + group.offers).distinctBy { it.sourceId to it.id }
            if (batch.failures.isNotEmpty()) {
                val names = batch.failures.keys.map { sourceLabel(sources, it) }.distinct()
                val failedNames = names.take(2).joinToString(", ") +
                    if (names.size > 2) " and ${names.size - 2} other sources" else ""
                warning = "$failedNames could not be checked. Tap refresh to retry."
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { warning = "Sources could not be checked. Try again."; failures = sources.associate { it.id to "Search did not complete" } }
        finally { loading = false }
    }
    val enriched = remember(group, results, recordingDetails) {
        fun withExtras(offer: CatalogBook): CatalogBook {
            val detail = recordingDetails[offer.sourceId to offer.id] ?: return offer
            return detailRecordingExtras(offer, detail)
        }
        val baseBook = withExtras(group.book)
        val matched = matchingDetailOffers(group.book, results).map(::withExtras)
        val audible = matched.firstOrNull {
            it.id == group.book.id && it.sourceId in setOf("audible", "audible.owned") &&
                group.book.sourceId in setOf("audible", "audible.owned") && it.audibleRating != null
        }
        val knownSeries = group.book.series?.takeIf { SearchRanking.seriesPosition(it) != null }
            ?: matched.firstNotNullOfOrNull { it.series?.takeIf { series -> SearchRanking.seriesPosition(series) != null } }
            ?: group.book.series ?: matched.firstNotNullOfOrNull { it.series }
        val exact = matched.firstOrNull { it.sourceId == baseBook.sourceId && it.id == baseBook.id }
        group.copy(book = baseBook.copy(series = knownSeries,
            preview = baseBook.preview ?: exact?.preview,
            booksellerRecommendations = baseBook.booksellerRecommendations.ifEmpty { exact?.booksellerRecommendations.orEmpty() },
            audibleRating = audible?.audibleRating ?: group.book.audibleRating,
            audibleRatingCount = audible?.audibleRatingCount ?: group.book.audibleRatingCount,
            audibleUrl = audible?.audibleUrl ?: group.book.audibleUrl,
            description = TextSanitizer.bestWorkDescription(listOf(baseBook) + matched, ::isMetadataOnly),
            goodreadsRating = matched.firstNotNullOfOrNull { it.goodreadsRating },
            goodreadsRatingCount = matched.firstNotNullOfOrNull { it.goodreadsRatingCount },
            goodreadsUrl = matched.firstNotNullOfOrNull { it.goodreadsUrl }), offers = matched)
    }
    val latestMetadataCallback by rememberUpdatedState(onMetadata)
    val latestOffersCallback by rememberUpdatedState(onOffers)
    LaunchedEffect(enriched.book, enriched.offers) { latestMetadataCallback(enriched.book); latestOffersCallback(enriched.offers) }
    // Catalog details put their owned recording's single acquisition group above Sources.
    // Saved-library details already render that group in their parent.
    val primaryOffer = if (beforeSources != null) enriched.offers.firstOrNull { offer ->
        confirmedAudibleIds != null && app.sources.audible.libraryOwnershipConfirmed(offer) &&
            !detailReleaseIsFuture(offer.releaseDate) && !detailReleaseIsFuture(app.sources.audible.confirmedReleaseDate(offer.id))
    }?.let(enriched::displayOffer) else null
    beforeSources?.invoke(primaryOffer)
    BookDetailSourcesHeader(sourcesExpanded, loading, onToggle = { sourcesExpanded = !sourcesExpanded }, onRefresh = { retry++ })
    if (sourcesExpanded) sourceSectionState.SaveableStateProvider(group.key) {
        saved.firstOrNull { it.id == group.book.id || (it.sourceBookId == group.book.id && it.sourceId == group.book.sourceId) }?.let { book -> app.nativeSourceUi.values.forEach { it.BookStatus(book) } }
        if (loading) Text("Searching other sources…", style = MaterialTheme.typography.bodySmall, color = Muted)
        warning?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
        BookSourceRows(app, enriched, sources, saved, onDownload, onSignIn, onCheckAudibleLibrary, onBrowseTarget,
            onShowResults = { sourceId -> exploringSource = sources.firstOrNull { detailSourceContains(it.id, sourceId) } }, primaryAudibleAsin = primaryAudibleAsin ?: primaryOffer?.id,
            primaryDownloadKey = primaryDownloadKey, libraryCheckUnavailable = libraryCheckUnavailable, targetBook = targetBook, refreshRevision = retry,
            onRequestRecording = { offer -> requestedRecordings = requestedRecordings + (offer.sourceId to offer) })
        val browseOnlyAbb = sources.firstOrNull { source -> source.id == "audiobookbay" &&
            searched.any { it.sourceId == source.id } && enriched.offers.none { it.sourceId == source.id } }
        browseOnlyAbb?.let { source ->
            UnmatchedSourceResultsCard(source, searched.count { it.sourceId == source.id }) { exploringSource = source }
        }
        val browseOnlySoulseek = sources.firstOrNull { source -> source.id == SoulseekSource.ID &&
            searched.any { it.sourceId == source.id } && enriched.offers.none { it.sourceId == source.id } }
        browseOnlySoulseek?.let { source ->
            UnmatchedSourceResultsCard(source, searched.count { it.sourceId == source.id }) { exploringSource = source }
        }
        val preferredSourceOrder by app.sourceOrder.state.collectAsStateWithLifecycle()
        val (audioSources, metadataSources) = detailSourceGroups(sources, preferredSourceOrder)
        // Peer searches are explicit so their search window never delays catalog details.
        val manualSoulseek = audioSources.firstOrNull { it.id == SoulseekSource.ID &&
            it.id != browseOnlySoulseek?.id && enriched.offers.none { offer -> offer.sourceId == it.id } }
        manualSoulseek?.let { source ->
            TextButton(onClick = { exploringSource = source }, contentPadding = PaddingValues(0.dp)) {
                SourceLogo(source.id)
                Spacer(Modifier.width(8.dp))
                Text("Search Soulseek")
            }
        }
        val unmatched = if (loading) emptyList() else audioSources.filter { source -> source.id != manualSoulseek?.id && source.id != browseOnlyAbb?.id && source.id != browseOnlySoulseek?.id && results.none { detailSourceContains(source.id, it.sourceId) } }
        var otherSourcesExpanded by rememberSaveable(group.key) { mutableStateOf(false) }
        DetailDisclosureRow("Other audiobook sources", otherSourcesExpanded, "other-audiobook-sources") { otherSourcesExpanded = !otherSourcesExpanded }
        if (otherSourcesExpanded) {
            unmatched.forEach { source ->
                key(source.id) {
                    UnmatchedDetailSourceRow(source, searched.any { detailSourceContains(source.id, it.sourceId) }, failures[source.id]) { exploringSource = source }
                }
            }
            Column(Modifier.fillMaxWidth().testTag("book-library-sources")) { WorldCatLookupAction(group.book) }
        }
        val matchedMetadata = metadataSources.filter { source -> results.any { detailSourceContains(source.id, it.sourceId) } }
        val unmatchedMetadata = if (loading) emptyList() else metadataSources.filter { it !in matchedMetadata }
        if (matchedMetadata.isNotEmpty() || unmatchedMetadata.isNotEmpty()) {
            var variantsExpanded by rememberSaveable(group.key) { mutableStateOf(false) }
            DetailDisclosureRow("More book variants", variantsExpanded, "more-book-variants") { variantsExpanded = !variantsExpanded }
            if (variantsExpanded) {
                matchedMetadata.forEach { source ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .clickable(onClickLabel = "View ${source.name} results") { exploringSource = source }
                        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SourceLogo(source.id)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(source.name, style = MaterialTheme.typography.bodyMedium)
                            Text("More results", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                unmatchedMetadata.forEach { source ->
                    key(source.id) {
                        UnmatchedDetailSourceRow(source, searched.any { detailSourceContains(source.id, it.sourceId) }, failures[source.id]) { exploringSource = source }
                    }
                }
            }
        }
    }
    val sourceSearchLoader = LocalDetailSourceSearchLoader.current
    exploringSource?.let { source ->
        SourceResultsSheet(source, if (source.id == SoulseekSource.ID) soulseekDetailQuery(group.book) else detailSearchTitle(group.book), preferredAuthor = group.book.author, series = group.book.series,
            initialBooks = searched.filter { detailSourceContains(source.id, it.sourceId) },
            search = { query -> eligibleBatch(sourceSearchLoader?.invoke(source.id, query) ?: app.sources.searchAll(query, source.id)) },
            onDismiss = { exploringSource = null },
            onOpenBook = { candidate -> exploringSource = null; onOpenBook(candidate) })
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { personalActions() }
    val series = discoverySeries(enriched.book.series)
    if (series != null) {
        var seriesBooks by remember(group.key, series) { mutableStateOf(emptyList<CatalogBook>()) }
        var seriesLoading by remember(group.key, series) { mutableStateOf(true) }
        var seriesWarning by remember(group.key, series) { mutableStateOf<String?>(null) }
        LaunchedEffect(group.key, series, sourceKey, retry) {
            seriesLoading = true
            try {
                val result = app.discovery.load(DiscoveryTarget("series", series, group.book.author), force = retry > 0,
                    onCached = { seriesBooks = it.books })
                seriesBooks = result.books; seriesWarning = result.warning
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { seriesWarning = "Series could not be checked. Try refreshing sources." }
            finally { seriesLoading = false }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "View series") {
            onBrowseTarget(DiscoveryTarget("series", series, group.book.author))
        }, verticalAlignment = Alignment.CenterVertically) {
            Text("Next up in series", Modifier.weight(1f), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
            Icon(Icons.Rounded.ChevronRight, null)
        }
        val next = remember(enriched.book, seriesBooks, saved) {
            detailNextInSeries(enriched.book, seriesBooks + saved.map { it.discoveryBook() }, saved)
        }
        when {
            next != null -> Surface(onClick = { onOpenBook(next) }, shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(next.book.title, next.book.coverUrl, Modifier.size(64.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(next.book.title, style = MaterialTheme.typography.titleMedium)
                        Text(next.book.series.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Icon(Icons.Rounded.ChevronRight, "Open next book")
                }
            }
            seriesLoading -> Text("Finding the next book…", color = Muted)
            else -> Text("No next numbered book found in the available catalogs.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        seriesWarning?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
    }
    relatedActions()
    if (enriched.book.description.isNotBlank()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Summary", fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
        Text(remember(enriched.book.description) { readableBookSummary(enriched.book.description) }, style = MaterialTheme.typography.bodyLarge)
    }
    val recommendationOrder by app.sourceOrder.state.collectAsStateWithLifecycle()
    detailBooksellerRecommendation(enriched.book, enriched.offers, recommendationOrder)?.let { recommendation ->
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        BooksellerRecommendationSection(recommendation, sources, app.sources.sourcePageUrl(recommendation.sourceId, recommendation.sourceUrl))
    }
}

@Composable private fun BookSourceRows(
    app: AudiobookApp, group: CatalogGroup, sources: List<SourceInfo>, saved: List<Book>,
    onDownload: (CatalogBook) -> Unit, onSignIn: (String) -> Unit, onCheckAudibleLibrary: (CatalogBook) -> Unit,
    onBrowseTarget: (DiscoveryTarget) -> Unit, onShowResults: (String) -> Unit, primaryAudibleAsin: String? = null,
    primaryDownloadKey: String? = null, libraryCheckUnavailable: Boolean = false, targetBook: Book? = null, refreshRevision: Int = 0,
    onRequestRecording: (CatalogBook) -> Unit = {},
) {
    val accounts by app.sources.accounts.collectAsStateWithLifecycle()
    val signedIn = accounts.any { it.sourceId == "audible" && it.signedIn }
    val confirmedLibraryIds by app.sources.audible.confirmedLibraryIds.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun audible(offer: CatalogBook) = offer.sourceId in setOf("audible", AudibleSource.LIBRARY_SOURCE_ID)
    fun owned(offer: CatalogBook) = confirmedLibraryIds != null && app.sources.audible.libraryOwnershipConfirmed(offer)
    val preferredSourceOrder by app.sourceOrder.state.collectAsStateWithLifecycle()
    val offers = group.offers.filter { offer -> sources.any { detailSourceContains(it.id, offer.sourceId) } && !isMetadataOnly(offer.sourceId) && app.sources.canResolve(offer) }
        .sortedBy { sourceOrderRank(it.sourceId, preferredSourceOrder) }
        .distinctBy { (if (audible(it)) "audible" else it.sourceId) to it.id }
    if (offers.isEmpty()) Text(
        if (primaryDownloadKey != null || primaryAudibleAsin != null || targetBook?.hasAudio == true)
            "No other matching audio sources found yet."
        else "No matching audio source found yet.",
        color = Muted,
        style = MaterialTheme.typography.bodySmall,
    )
    var access by remember(group.key) { mutableStateOf(DetailSourceAccess()) }
    val accessLoader = LocalDetailSourceAccessLoader.current
    val needsLibro = offers.any { it.sourceId == "librofm" }
    val needsLibby = offers.any { isLibbySourceId(it.sourceId) }
    var resumedRevision by remember { mutableIntStateOf(0) }
    val libbyCards by app.libby.cards.collectAsStateWithLifecycle()
    val libbyConnected = LocalDetailLibbyConnectedOverride.current ?: remember(libbyCards) { app.libby.connected }
    val directLoanDownload by rememberUpdatedState(LocalDetailLibbyLoanDownload.current)
    val scope = rememberCoroutineScope()
    val currentOffers by rememberUpdatedState(offers)
    val currentGroup by rememberUpdatedState(group)
    val currentDownload by rememberUpdatedState(onDownload)
    val lending = remember(app.libby, scope, group.key) {
        LibbyLending(app.libby, scope, onBorrowed = { option, loan ->
            val borrowed = currentOffers.firstOrNull { libbyTitleScope(it)?.let { s -> s.first == option.libraryKey && s.second == option.titleId } == true } ?: return@LibbyLending
            directLoanDownload?.invoke(loan, currentGroup.displayOffer(borrowed)) ?: currentDownload(currentGroup.displayOffer(borrowed))
        }, onSynced = { snapshot -> access = access.copy(loans = snapshot.loans, holds = snapshot.holds) })
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopped = true
            if (event == Lifecycle.Event.ON_RESUME && stopped) { stopped = false; resumedRevision++ }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(group.key, needsLibro, needsLibby, accounts, refreshRevision, resumedRevision) {
        val forceRefresh = refreshRevision > 0 || resumedRevision > 0
        access = if (accessLoader != null) accessLoader(needsLibro, needsLibby, forceRefresh) else {
            val ownedIds = if (needsLibro && app.libroLibrary.isSignedIn()) try {
                app.libroLibrary.ownedBooks(refresh = forceRefresh).map { it.id }.toSet()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptySet() } else emptySet()
            val libbySync = if (needsLibby && app.libby.connected) try { app.libby.sync() }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null } else null
            DetailSourceAccess(ownedIds, libbySync?.loans.orEmpty(), libbySync?.holds.orEmpty())
        }
    }
    val manageLoan = LocalDetailLoanManagement.current
    val editionGroups = detailSourceEditions(offers, access.ownedLibroIds)
    val firstLibbyGroupIndex = editionGroups.indexOfFirst { isLibbySourceId(it.first().sourceId) }
    editionGroups.forEachIndexed { index, editions ->
        var selectedEdition by rememberSaveable(group.key, editions.first().sourceId, editions.first().id) { mutableStateOf<String?>(null) }
        val offer = editions.firstOrNull { it.id == selectedEdition } ?: editions.first()
        key(offer.sourceId, offer.id) {
            val landingPage = detailSourceLandingPage(offer, app.sources.audible.confirmedMarket()?.storeHost ?: AudibleMarkets.US.storeHost, runCatching { app.sources.allowedHosts(offer.sourceId) }.getOrDefault(emptySet()))
            fun openLandingPage() {
                landingPage?.let { url ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        .onFailure { Toast.makeText(context, "No browser could open this page.", Toast.LENGTH_SHORT).show() }
                }
            }
            val isOwned = owned(offer)
            val releasePending = detailReleaseIsFuture(offer.releaseDate) || detailReleaseIsFuture(app.sources.audible.confirmedReleaseDate(offer.id))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BookDetailSourceCard(offer, group.book, sourceLabel(sources, offer.sourceId), isOwned, signedIn,
                    landingPage, if (audible(offer)) "Download from Audible" else if (isLibbySourceId(offer.sourceId)) "Borrow or download" else app.sources.actionLabel(offer).let {
                        if (it == "Download audio" || it == "Download") "Download from ${sourceLabel(sources, offer.sourceId)}" else it
                    },
                    onMoreResults = { onShowResults(offer.sourceId) },
                    onNarrator = { onBrowseTarget(DiscoveryTarget("narrator", it)) },
                    onCheckLibrary = { onCheckAudibleLibrary(group.displayOffer(offer)) },
                    onSignIn = { onSignIn("audible") }, onAcquire = { onDownload(group.displayOffer(offer)) },
                    onOpenSource = ::openLandingPage,
                    downloadAction = if (audible(offer)) ({ AudibleBookDownloadAction(app, group.displayOffer(offer), { onDownload(group.displayOffer(offer)) }) })
                        else app.nativeSourceUi[offer.sourceId]?.takeIf { it.hasCatalogActions(offer) }?.let { ui ->
                            val acquisitionOffer = if (offer.sourceId == SoulseekSource.ID) group.displayOffer(offer) else offer
                            ({ ui.CatalogAcquisition(acquisitionOffer, targetBook ?: saved.firstOrNull { it.sourceId == offer.sourceId && it.sourceBookId == offer.id }) })
                        },
                    suppressAcquisition = isOwned && !releasePending && mainAudibleActionsCover(offer, primaryAudibleAsin) ||
                        primaryDownloadKey != null && detailDownloadKey(offer) == primaryDownloadKey ||
                        targetBook?.hasAudio == true && (
                            targetBook.sourceId == offer.sourceId && targetBook.sourceBookId == offer.id ||
                                isLibbySourceId(offer.sourceId) && access.loans.any { loan ->
                                    libbyLoanMatches(offer, loan) && libbyLoanMatches(targetBook.discoveryBook(), loan)
                                }),
                    providerInformationOnly = offer.sourceId == "downpour" && targetBook?.hasAudio == true,
                    libraryCheckUnavailable = libraryCheckUnavailable,
                    libraryAbsenceConfirmed = confirmedLibraryIds != null && app.sources.audible.libraryAbsenceConfirmed(offer),
                    releasePending = releasePending,
                    editions = editions, onSelectEdition = { selectedEdition = it.id; onRequestRecording(it) },
                    matchingLoanCount = access.loans.count { libbyLoanMatches(offer, it) },
                    onManageLoan = { manageLoan(offer) },
                    cardTagSuffix = detailLibbyCardTagSuffix(offer, index == firstLibbyGroupIndex),
                    trustedLibby = app.sources.isTrustedLibby(offer.sourceId), libbyConnected = libbyConnected, libbyLoans = access.loans, libbyHolds = access.holds, lending = lending,
                    onAcquireOffer = { row -> onDownload(group.displayOffer(row)) },
                    onOpenLibby = { row -> openLibbyApp(libbyOfficialUrl(row, app.sources.libbyLibrary.value.key), context::startActivity) { url ->
                        context.startActivity(Intent(context, LibbyBrowserActivity::class.java).putExtra("url", url))
                    } },
                    onConnect = { manageLoan(it) })
            }
        }
    }
}

@Composable internal fun BookDetailSourcesHeader(expanded: Boolean, loading: Boolean, onToggle: () -> Unit, onRefresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp)
            .clickable(onClickLabel = if (expanded) "Collapse sources" else "Expand sources", onClick = onToggle)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }, verticalAlignment = Alignment.CenterVertically) {
            Text("Sources", Modifier.weight(1f), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        IconButton(onClick = onRefresh, enabled = !loading) { Icon(Icons.Rounded.Refresh, "Refresh book sources") }
    }
}


@Composable internal fun FinishedDisclosure(onMarkUnfinished: () -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        AssistChip(onClick = { expanded = !expanded }, label = { Text("Finished") },
            leadingIcon = { Icon(Icons.Rounded.CheckCircle, null) },
            trailingIcon = { Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "Hide finished options" else "Show finished options") })
        if (expanded) TextButton(onClick = { expanded = false; onMarkUnfinished() }) { Text("Mark as unfinished") }
    }
}
