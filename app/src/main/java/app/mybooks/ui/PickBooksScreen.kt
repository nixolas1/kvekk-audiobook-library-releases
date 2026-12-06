@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.input.key.*
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.mybooks.sources.*
import app.mybooks.data.*

internal fun pickGridColumns(widthDp: Float, fontScale: Float) = if (widthDp >= 380f && fontScale <= 1.15f) 3 else 2

internal fun pickCoverTag(book: CatalogBook) = "pick-cover:${catalogWorkKey(book)}"

/** Prepared away from rendering so one tap never renormalizes the complete feedback history. */
private data class StoredRatingView(val taste: List<Taste> = emptyList(), val keyed: Map<String, Taste> = emptyMap(),
    val verdicts: Map<String, String> = emptyMap(), val likes: List<CatalogBook> = emptyList(),
    val liked: Set<String> = emptySet(), val disliked: Set<String> = emptySet(), val excluded: Set<String> = emptySet())
private fun storedRatingView(taste: List<Taste>): StoredRatingView {
    val keyed = taste.associateBy { catalogWorkKey(it.book) }
    return StoredRatingView(taste, keyed, keyed.mapValues { it.value.verdict },
        keyed.values.filter { it.verdict == "liked" }.map { it.book },
        keyed.filterValues { it.verdict == "liked" }.keys, keyed.filterValues { it.verdict == "disliked" }.keys,
        keyed.filterValues { it.verdict != "liked" }.keys)
}

/** Compact verdict covers; library membership is a separate, read-only marker. */
@Composable internal fun PickBooksFeedContent(
    books: List<CatalogBook>, liked: Set<String>, inLibrary: Set<String>,
    loading: Boolean, exhausted: Boolean, warning: String?, canRetry: Boolean,
    grid: LazyGridState, view: String, onView: (String) -> Unit,
    onLike: (CatalogBook) -> Unit, onOpen: (CatalogBook) -> Unit,
    onMore: () -> Unit, onRetry: () -> Unit, onBack: () -> Unit, sampleLabel: String? = null,
    extraControls: @Composable () -> Unit = {}, backEnabled: Boolean = true,
    disliked: Set<String> = emptySet(), onDislike: (CatalogBook) -> Unit = {},
    onRecommendations: (() -> Unit)? = null,
    privateMode: Boolean = false,
) {
    var buttons by remember { mutableStateOf(false) }
    val identities = remember { java.util.IdentityHashMap<CatalogBook, String>() }
    val keyedBooks = remember(books) { books.map { book -> identities.getOrPut(book) { catalogWorkKey(book) } to book } }
    BackHandler(enabled = backEnabled, onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Explore") }
            Text(if (privateMode) "Rate books privately" else "Rate finished books", Modifier.weight(1f), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { buttons = !buttons }) { Text(if (buttons) "Gestures" else "Buttons") }
            extraControls()
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            sampleLabel?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall) }
            Text(if (privateMode) "Tap liked. Hold disliked. Ratings only tailor this session." else "Tap liked. Hold disliked. Tap a title to preview.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (if (privateMode) listOf("picks" to "To rate", "listened" to "Rated") else listOf("picks" to "To rate", "interested" to "Interested", "listened" to "Rated")).forEach { (key, label) ->
                    FilterChip(view == key, { onView(key) }, { Text(label) })
                }
            }
        }
        if (books.isEmpty()) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            PickBooksFeedStatus(true, view, loading, exhausted, warning, canRetry, onMore, onRetry)
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val columns = pickGridColumns(maxWidth.value, androidx.compose.ui.platform.LocalDensity.current.fontScale)
            LazyVerticalGrid(GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize().testTag("pick-books-grid"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(keyedBooks, key = { it.first }) { (key, book) ->
                    val like = remember(book, onLike) { { onLike(book) } }
                    val dislike = remember(book, onDislike) { { onDislike(book) } }
                    val preview = remember(book, onOpen) { { onOpen(book) } }
                    PickBookTile(book.title, book.author, book.coverUrl, key in liked, key in inLibrary,
                        like, dislike, preview, key in disliked, buttons, key)
                }
                if (books.isNotEmpty()) item("feed-status", span = { GridItemSpan(maxLineSpan) }) {
                    PickBooksFeedStatus(false, view, loading, exhausted, warning, canRetry, onMore, onRetry)
                }
            }
        }
        onRecommendations?.let { done ->
            Button(onClick = done, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp)) { Text("See recommendations") }
        }
    }
}

@Composable private fun PickBooksFeedStatus(empty: Boolean, view: String, loading: Boolean,
    exhausted: Boolean, warning: String?, canRetry: Boolean, onMore: () -> Unit, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Finding more books…", color = Muted) }
        warning?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        when {
            view == "interested" && empty -> Text("Mark Interested from a book preview to keep it here.", color = Muted)
            view == "listened" && empty -> Text("Books you rate appear here. Ratings save Finished status too.", color = Muted)
            canRetry && !loading -> OutlinedButton(onClick = onRetry) { Text("Try again") }
            exhausted && !loading -> Text("You’ve reached the available books. More likes can open new suggestions.", color = Muted, style = MaterialTheme.typography.bodySmall)
            view == "picks" && !loading -> TextButton(onClick = onMore) { Text("Load more books") }
        }
    }
}

@Composable private fun PickBookTile(title: String, author: String, coverUrl: String?, liked: Boolean, inLibrary: Boolean,
    onLike: () -> Unit, onDislike: () -> Unit, onOpen: () -> Unit,
    disliked: Boolean = false, buttons: Boolean = false, identity: String) {
    var pressed by remember { mutableStateOf(false) }
    val interactions = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    LaunchedEffect(interactions) { interactions.interactions.collect { event ->
        pressed = event is androidx.compose.foundation.interaction.PressInteraction.Press
    } }
    val progress by androidx.compose.animation.core.animateFloatAsState(if (pressed) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(if (pressed) 500 else 0), label = "Hold to dislike")
    Column {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).testTag("pick-cover:$identity").clip(MaterialTheme.shapes.medium)
            .border(if (liked || disliked) 2.dp else 0.dp, if (disliked) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                    if (event.isShiftPressed) onDislike() else onLike(); true
                } else false
            }.focusable()
            .combinedClickable(interactionSource = interactions, indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onLike, onClickLabel = "Liked", onLongClick = onDislike, onLongClickLabel = "Disliked", role = Role.Button)
            .semantics(mergeDescendants = true) {
                contentDescription = title
                stateDescription = if (liked) "Finished, liked" else if (disliked) "Finished, disliked" else "Not rated"
                customActions = listOf(CustomAccessibilityAction("Liked") { onLike(); true },
                    CustomAccessibilityAction("Disliked") { onDislike(); true }, CustomAccessibilityAction("Preview") { onOpen(); true })
            }) {
            if (coverUrl.isNullOrBlank()) Cover(title, null, Modifier.fillMaxSize())
            else coil.compose.AsyncImage(coverUrl, null, Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                colorFilter = if (disliked) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null)
            if (inLibrary) Surface(Modifier.align(Alignment.TopStart).padding(4.dp).testTag("pick-library:$identity")
                .semantics { contentDescription = "In your library" }, shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                Icon(Icons.Rounded.Bookmark, null, Modifier.padding(4.dp).size(16.dp))
            }
            if (liked || disliked) Surface(Modifier.align(Alignment.TopEnd).padding(4.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(if (disliked) Icons.Rounded.Block else Icons.Rounded.Favorite, null, Modifier.padding(4.dp).size(20.dp))
            }
            if (pressed) LinearProgressIndicator(progress = { progress }, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth())
        }
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onOpen).padding(top = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Icon(Icons.Rounded.ChevronRight, null, Modifier.padding(start = 2.dp).size(14.dp), tint = Muted)
            }
            Text(author, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = Muted)
        }
        if (buttons) Column {
            TextButton(onClick = onLike, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(2.dp)) { Text("Liked") }
            TextButton(onClick = onDislike, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(2.dp)) { Text("Disliked") }
        }
    }
}

/** Kept in DiscoveryHomeState rather than saved-state Bundles; each view keeps its own anchor. */
internal class PickBooksSession(val sampleLabel: String? = null) {
    val dial = ExploreDialUiState()
    val tailoredDial = ExploreDialUiState().apply { distance = ExploreDistance.Close }
    var privateMode by mutableStateOf(false)
    var privateRandom = kotlin.random.Random(kotlin.random.Random.nextInt())
        private set
    var privateDial = ExploreDialUiState().apply { distance = ExploreDistance.Close }
        private set
    var privateGrid = LazyGridState()
        private set
    var privateRatedGrid = LazyGridState()
        private set
    val normalView = mutableStateOf("picks")
    val privateView = mutableStateOf("picks")
    val privateTaste = mutableStateMapOf<String, Taste>()
    var privateFeed: PickBooksFeed? = null
    var recommendationsOpen by mutableStateOf(false)
    var open by mutableStateOf(false)
    var feed: PickBooksFeed? = null
    val grid = LazyGridState()
    val interestedGrid = LazyGridState()
    val listenedGrid = LazyGridState()
    var community by mutableStateOf<app.mybooks.recommendations.SeriesPicks?>(null)
    var communityChecked = false
    var libraryCandidates: List<CatalogBook>? = null

    fun startFresh() {
        endFresh()
        privateRandom = kotlin.random.Random(kotlin.random.Random.nextInt())
        privateDial = ExploreDialUiState().apply { distance = ExploreDistance.Close }
        privateGrid = LazyGridState()
        privateRatedGrid = LazyGridState()
        privateView.value = "picks"
        privateMode = true
    }

    fun endFresh() {
        privateMode = false
        privateTaste.clear()
        privateFeed = null
        privateDial = ExploreDialUiState().apply { distance = ExploreDistance.Close }
        recommendationsOpen = false
    }
}

@Composable internal fun PickBooksScreen(
    app: app.mybooks.AudiobookApp, sources: List<SourceInfo>, saved: List<Book>,
    known: List<CatalogBook>, taste: List<Taste>, session: PickBooksSession,
    onOpen: (CatalogBook) -> Unit, onBack: () -> Unit, backEnabled: Boolean = true,
    follows: List<Follow> = emptyList(), onSave: (CatalogBook) -> Unit = {}, onBrowse: () -> Unit = onBack,
    onBrowseTarget: ((DiscoveryTarget) -> Unit)? = null,
    loadTopics: suspend () -> BrowseTopicsBatch = app.sources::browseTopics,
    loadTopicCatalog: suspend (List<BrowseTopic>, String?, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = app.sources::browseTopicRefs,
    loadCatalog: suspend (String, String?, Boolean, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = { term, source, browse, update ->
        if (browse) app.sources.browseAll(term, source, update) else app.sources.searchAll(term, source, update)
    },
) {
    val languageFilter by remember(app) { LanguagePreferences.get(app) }.filter.collectAsStateWithLifecycle()
    var privatePreview by remember { mutableStateOf<CatalogBook?>(null) }
    val privateMode = session.privateMode
    DisposableEffect(session) { onDispose { session.endFresh() } }
    val activeGrid = if (privateMode) session.privateGrid else session.grid
    val activeRatedGrid = if (privateMode) session.privateRatedGrid else session.listenedGrid
    fun leavePicker(action: () -> Unit) { session.endFresh(); action() }
    val feed = remember(app, session, privateMode) {
        if (privateMode) session.privateFeed ?: PickBooksFeed(CatalogPickFeedProvider(app.sources,
            java.io.File(app.cacheDir, "private-pick-books"), persistCache = false), randomStart = session.privateRandom, privateSession = true).also { session.privateFeed = it }
        else session.feed ?: createPickBooksFeed(app).also { session.feed = it }
    }
    val state by feed.state.collectAsStateWithLifecycle()
    val storedTaste by app.discovery.feedback.collectAsStateWithLifecycle(taste)
    val interests = remember(app) { InterestedRepository.get(app) }
    val interested by interests.books.collectAsStateWithLifecycle()
    var view by if (privateMode) session.privateView else session.normalView
    val library by app.library.books.collectAsStateWithLifecycle(saved)
    val ratings = remember(app) { app.discovery.finishedRatings }
    DisposableEffect(ratings) {
        ratings.enterPicker()
        onDispose { ratings.leavePicker() }
    }
    val ratingState by ratings.state.collectAsStateWithLifecycle()
    val storedView by produceState(StoredRatingView(), storedTaste) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { storedRatingView(storedTaste) }
    }
    LaunchedEffect(storedView, ratingState.overrides) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ratings.reconcile(storedView.taste) }
    }
    val persistentTaste = remember(storedView, ratingState.overrides) {
        val replacements = ratingState.overrides
        storedView.keyed.filterKeys { it !in replacements }.values + replacements.values.mapNotNull { value -> value.verdict?.let { Taste(value.book, it) } }
    }
    val effectiveTaste = if (privateMode) session.privateTaste.values.toList() else persistentTaste
    val storedVerdicts = storedView.verdicts
    val scope = rememberCoroutineScope()
    val communityPrefs = remember(app) { app.getSharedPreferences("pick-books-options", 0) }
    var communityEnabled by remember { mutableStateOf(communityPrefs.getBoolean("community-enabled", true)) }
    var communityLoading by remember { mutableStateOf(false) }
    var communityError by remember { mutableStateOf<String?>(null) }
    val communityRanks by app.seriesPicks.ranks.collectAsStateWithLifecycle()
    LaunchedEffect(session, privateMode) {
        if (!privateMode && !session.communityChecked) {
            session.community = app.seriesPicks.load(false)
            session.communityChecked = true
        }
    }
    var community by remember { mutableStateOf<LitRpgPickContext?>(null) }
    LaunchedEffect(session.community, communityEnabled, communityRanks, library) {
        community = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            session.community?.takeIf { communityEnabled }?.let { index ->
                LitRpgPickContext(index, communityRanks, library.filter(PersonalDiscovery::hasListened).mapNotNull { index.match(it)?.id }.toSet())
            }
        }
    }
    val persistentLikedKeys = remember(storedView, ratingState.overrides) {
        (storedView.liked - ratingState.overrides.keys) + ratingState.overrides.filterValues { it.verdict == "liked" }.keys
    }
    val persistentDislikedKeys = remember(storedView, ratingState.overrides) {
        (storedView.disliked - ratingState.overrides.keys) + ratingState.overrides.filterValues { it.verdict == "disliked" }.keys
    }
    val likedKeys = if (privateMode) session.privateTaste.filterValues { it.verdict == "liked" }.keys else persistentLikedKeys
    val dislikedKeys = if (privateMode) session.privateTaste.filterValues { it.verdict == "disliked" }.keys else persistentDislikedKeys
    val rankingLikes = if (privateMode) effectiveTaste.filter { it.verdict == "liked" }.map { it.book } else storedView.likes
    val excluded = if (privateMode) dislikedKeys else storedView.excluded
    val libraryThing by app.libraryThing.state.collectAsStateWithLifecycle()
    val enabled = remember(sources, libraryThing.configured, libraryThing.enabled) {
        sources.map { it.id }.toSet() + if (libraryThing.configured && libraryThing.enabled) setOf("librarything") else emptySet()
    }
    val libbyLibraries by app.sources.libbyLibraries.collectAsStateWithLifecycle()
    val sourceAccounts by app.sources.accounts.collectAsStateWithLifecycle()
    val audibleMarket by produceState<String?>(null, app, sourceAccounts, sources) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.sources.audible.signedInMarket()?.id ?: "us" }
    }
    val scopeKey = audibleMarket?.let { "libby:${libbyLibraries.joinToString(",") { it.key }}:$it:${app.sources.discoveryScope()}:lt:${libraryThing.revision}" }
    fun freezeVisible() {
        if (view == "picks") feed.markViewed(activeGrid.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index + 1 } ?: 0)
    }
    LaunchedEffect(rankingLikes, known, saved, enabled, scopeKey, excluded, community, privateMode) {
        if (scopeKey == null) return@LaunchedEffect
        freezeVisible()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            feed.configure(rankingLikes, if (privateMode) emptyList() else known.filter { it.sourceId in enabled } + saved.map { it.discoveryBook() }, if (privateMode) enabled - "librarything" else enabled, "$scopeKey:private:$privateMode", excluded, community.takeUnless { privateMode })
        }
        if (state.books.isEmpty()) feed.nextPage()
    }
    LaunchedEffect(feed, view) {
        if (view == "picks") snapshotFlow { activeGrid.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index + 1 } ?: 0 }
            .collect { count ->
                feed.markViewed(count)
                val current = feed.state.value
                if (count > 0 && count >= current.books.size - 4 && !current.loading && !current.exhausted && !current.canRetry) feed.nextPage()
            }
    }
    // New likes can reopen an exhausted frontier without resetting the existing grid.
    LaunchedEffect(rankingLikes, community, scopeKey) { if (scopeKey != null) { freezeVisible(); feed.nextPage() } }
    fun rateFinished(book: CatalogBook, verdict: String) {
        val key = catalogWorkKey(book)
        freezeVisible()
        if (privateMode) {
            if (session.privateTaste[key]?.verdict == verdict) session.privateTaste.remove(key)
            else session.privateTaste[key] = Taste(book, verdict)
        } else ratings.rate(book, verdict, storedVerdicts[key])
    }

    val currentRate by rememberUpdatedState<(CatalogBook, String) -> Unit>(::rateFinished)
    val openBook: (CatalogBook) -> Unit = { book -> if (privateMode) privatePreview = book else onOpen(book) }
    privatePreview?.let { book -> AlertDialog(onDismissRequest = { privatePreview = null }, title = { Text(book.title) },
        text = { Column { Text(book.author); Text(book.description.ifBlank { "No description available." }) } },
        confirmButton = { TextButton(onClick = { privatePreview = null }) { Text("Done") } }) }
    val currentOpen by rememberUpdatedState(openBook)
    val likeCover = remember { { book: CatalogBook -> currentRate(book, "liked") } }
    val dislikeCover = remember { { book: CatalogBook -> currentRate(book, "disliked") } }
    val previewCover = remember { { book: CatalogBook -> currentOpen(book) } }

    var libraryMembership by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(library) {
        libraryMembership = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            library.map { catalogWorkKey(it.discoveryBook()) }.toSet()
        }
    }
    val libraryCandidates = remember(session) { session.libraryCandidates ?: library.map { it.discoveryBook() }.also { session.libraryCandidates = it } }
    val libraryDisplay = remember(libraryCandidates, privateMode) { if (privateMode) emptyList() else libraryCandidates.distinctBy(::catalogWorkKey) }
    val libraryKeys = remember(libraryDisplay) { libraryDisplay.map(::catalogWorkKey).toSet() }
    val feedDisplay = remember(libraryDisplay, state.books, languageFilter, libraryKeys) { libraryDisplay + state.books.filterLanguages(languageFilter).filter { catalogWorkKey(it) !in libraryKeys } }
    val ratedDisplay = remember(view, effectiveTaste) { if (view == "listened") effectiveTaste.filter { it.verdict == "liked" || it.verdict == "disliked" }.map { it.book } else emptyList() }
    val display = when (view) { "interested" -> if (privateMode) emptyList() else interested; "listened" -> ratedDisplay; else -> feedDisplay }
    if (session.recommendationsOpen) {
        BackHandler(enabled = backEnabled) { session.recommendationsOpen = false }
        val recommendationCandidates = remember(known, state.books, languageFilter, privateMode) { ((if (privateMode) emptyList() else known) + state.books).filterLanguages(languageFilter) }
        ExploreDialScreen(app, sources, if (privateMode) emptyList() else library, if (privateMode) emptyList() else follows, effectiveTaste, recommendationCandidates, state.loading, if (privateMode) session.privateDial else session.tailoredDial,
            loadTopics, loadTopicCatalog, loadCatalog,
            onRate = { session.recommendationsOpen = false }, onBrowse = { leavePicker(onBrowse) },
            onOpen = { openBook(it.book) }, detailed = true, onSave = onSave,
            additionalExcluded = likedKeys + dislikedKeys, onBrowseTarget = onBrowseTarget?.let { browse -> { target -> leavePicker { browse(target) } } }, privateMode = privateMode)
        return
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (privateMode) "Private session · ratings stay here" else "${likedKeys.size + dislikedKeys.size} rated", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
            TextButton(onClick = {
                privatePreview = null
                if (privateMode) session.endFresh() else session.startFresh()
            }) { Text(if (privateMode) "End fresh start" else "Fresh start") }
        }
        PickBooksFeedContent(display, likedKeys, if (privateMode) emptySet() else libraryMembership,
            view == "picks" && state.loading, view == "picks" && state.exhausted,
            ratingState.error?.takeUnless { privateMode } ?: state.warning?.takeIf { view == "picks" }, view == "picks" && state.canRetry,
            when (view) { "interested" -> session.interestedGrid; "listened" -> activeRatedGrid; else -> activeGrid }, view,
            onView = { freezeVisible(); view = it }, onLike = likeCover, onOpen = previewCover,
            onMore = { freezeVisible(); scope.launch { feed.nextPage() } },
            onRetry = { freezeVisible(); scope.launch { feed.nextPage(retry = true) } }, onBack = { leavePicker(onBack) }, sampleLabel = session.sampleLabel,
            disliked = dislikedKeys, onDislike = dislikeCover, privateMode = privateMode,
            onRecommendations = { freezeVisible(); session.recommendationsOpen = true },
            backEnabled = backEnabled, extraControls = { if (!privateMode) CommunityCatalogControls(session.community != null, communityEnabled, communityLoading, communityError,
                onEnabled = { communityEnabled = it; communityPrefs.edit().putBoolean("community-enabled", it).apply() },
                onLoad = { scope.launch {
                    communityLoading = true; communityError = null
                    try { session.community = app.seriesPicks.load(true); communityEnabled = true; communityPrefs.edit().putBoolean("community-enabled", true).apply() }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { communityError = "The catalog could not be loaded. Try again." }
                    finally { communityLoading = false }
                } }) })
    }
    ratingState.message?.takeUnless { privateMode }?.let { message ->
        Snackbar(Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 80.dp), action = {
            if (ratingState.undo != null) TextButton(onClick = ratings::undo) { Text("Undo") }
        }, dismissAction = { TextButton(onClick = ratings::dismissNotice) { Text("Dismiss") } }) { Text(message) }
    }
    }
}
