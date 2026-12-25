@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.releases.FollowReleaseJobService
import app.mybooks.releases.ReleaseAlarmReceiver
import app.mybooks.sources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.DateFormat
import java.util.Date

internal const val FOLLOW_NOTIFICATIONS_OFF_MESSAGE = "Alert saved, but notifications are off in Android settings."

internal fun followNotificationsAllowed(context: Context): Boolean =
    ReleaseAlarmReceiver.notificationsAllowed(context, FollowReleaseJobService.CHANNEL) &&
        ReleaseAlarmReceiver.notificationsAllowed(context)

internal data class PersonalRow(val group: CatalogGroup, val reason: String, val status: String, val meta: String)
internal data class PersonalShelf(val title: String, val rows: List<PersonalRow>)
internal data class PersonalPage(val shelves: List<PersonalShelf> = emptyList(), val authorsSeries: List<String> = emptyList())

/** Filter the displayed snapshot even while a slower ranking pass still contains dismissed work. */
internal fun PersonalPage.withoutWorks(keys: Set<String>) = if (keys.isEmpty()) this else copy(
    shelves = shelves.map { shelf -> shelf.copy(rows = shelf.rows.filterNot { catalogWorkKey(it.group.book) in keys }) }
        .filter { it.rows.isNotEmpty() },
)

/** Kept above bottom navigation; large catalog data never goes into the saved-state Bundle. */
internal class DiscoveryHomeState {
    val picker = PickBooksSession()
    val following = FollowingCatalogState()
    var agendaVisible by mutableStateOf(false)
    var targets by mutableStateOf(emptyList<DiscoveryTarget>())
    var results by mutableStateOf(emptyMap<String, DiscoveryResult>())
    var page by mutableStateOf(PersonalPage())
    var taste: List<Taste> = emptyList()
    var pendingHidden by mutableStateOf(emptySet<String>())
    var targetsReady by mutableStateOf(false)
    var loadedFor by mutableStateOf<List<String>?>(null)
    var rankedFor by mutableStateOf<List<CatalogBook>?>(null)
}

internal enum class DiscoveryPhase { Loading, NoTargets, NoSuggestions, Ready }

/** Shelves win; otherwise any unsettled stage is Loading so the empty state only shows once checks and ranking are done. */
internal fun discoveryPhase(targetsReady: Boolean, targetCount: Int, checksSettled: Boolean, rankingSettled: Boolean, hasShelves: Boolean) = when {
    hasShelves -> DiscoveryPhase.Ready
    !targetsReady || !checksSettled || !rankingSettled -> DiscoveryPhase.Loading
    targetCount == 0 -> DiscoveryPhase.NoTargets
    else -> DiscoveryPhase.NoSuggestions
}

internal fun discoveryStatusLine(checked: Int, total: Int, updated: String?) =
    listOfNotNull(updated?.let { "Updated $it" }, "$checked/$total checked").joinToString(" · ")

@Composable internal fun DiscoveryHome(
    app: AudiobookApp, sources: List<SourceInfo>, saved: List<Book>, follows: List<Follow>,
    onSave: (CatalogBook) -> Unit, onFollow: (String) -> Unit, onFollowSeries: (String) -> Unit,
    onUnfollow: (Follow) -> Unit, onDownload: (CatalogBook) -> Unit,
    onSignIn: (String) -> Unit, onPlay: (Book) -> Unit, onCheckAudibleLibrary: (CatalogBook) -> Unit,
    requestedTarget: DiscoveryTarget? = null, requestedSeed: CatalogBook? = null, onRequestConsumed: () -> Unit = {},
    requestedExplore: Boolean = false, requestedQuery: String? = null,
    requestedRelease: String? = null, onReleaseConsumed: () -> Unit = {},
    searchRequest: Int = 0,
    exploreSearchSession: ExploreSearchSession = rememberExploreSearchSession(),
    active: Boolean = true,
    retainedState: DiscoveryHomeState = remember { DiscoveryHomeState() },
    loadCached: suspend (List<DiscoveryTarget>) -> Map<String, DiscoveryResult> = app.discovery::cached,
    load: suspend (DiscoveryTarget, Boolean, (DiscoveryResult) -> Unit) -> DiscoveryResult = { target, force, cached -> app.discovery.load(target, force, cached) },
    loadCatalog: suspend (String, String?, Boolean, (CatalogSearchBatch) -> Unit) -> CatalogSearchBatch = { term, source, browse, update ->
        if (browse) app.sources.browseAll(term, source, update) else app.sources.searchAll(term, source, update)
    },
) {
    val languageFilter by remember(app) { LanguagePreferences.get(app) }.filter.collectAsStateWithLifecycle()
    val taste by app.discovery.feedback.collectAsStateWithLifecycle(retainedState.taste)
    LaunchedEffect(taste) {
        retainedState.taste = taste
        retainedState.pendingHidden -= taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) }.toSet()
    }
    val scope = rememberCoroutineScope()
    var view by rememberSaveable { mutableStateOf("For you") }
    val forYouScroll = rememberLazyListState()
    val followingScroll = rememberLazyListState()
    var searchEntityReturn by rememberSaveable { mutableStateOf(false) }
    var targetJson by rememberSaveable { mutableStateOf<String?>(null) }
    var seedJson by rememberSaveable { mutableStateOf<String?>(null) }
    val target = remember(targetJson) { targetJson?.let { Json.decodeFromString<DiscoveryTarget>(it) } }
    val seed = remember(seedJson) { seedJson?.let { Json.decodeFromString<CatalogBook>(it) } }
    // Author/similar pages must not replace the retained For you page.
    val content = remember(retainedState, target, seed) {
        if (target == null && seed == null) retainedState else DiscoveryHomeState()
    }
    val releaseRepository = remember(app) { ReleaseRepository(app) }
    val context = LocalContext.current
    var pendingFollowSubscription by remember { mutableStateOf<Pair<DiscoveryTarget, Boolean>?>(null) }
    var followNotificationsNotice by remember { mutableStateOf<String?>(null) }
    fun applyFollowSubscription(request: Pair<DiscoveryTarget, Boolean>) {
        val (followTarget, enabled) = request
        val isFollowed = discoveryFollows(follows).any { it.key == followTarget.key }
        if (enabled && !isFollowed) {
            if (followTarget.kind == "series") onFollowSeries(followTarget.name) else onFollow(followTarget.name)
        }
        scope.launch(Dispatchers.IO) { releaseRepository.setFollowSubscribed(followTarget, enabled) }
    }
    fun notifySubscriptionChanged(followTarget: DiscoveryTarget, enabled: Boolean) {
        val text = if (enabled) "Release alerts on for ${followTarget.name}" else "Release alerts off for ${followTarget.name}"
        Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
    }
    fun notifyFollowNotificationsOff() {
        followNotificationsNotice = FOLLOW_NOTIFICATIONS_OFF_MESSAGE
        Toast.makeText(context.applicationContext, FOLLOW_NOTIFICATIONS_OFF_MESSAGE, Toast.LENGTH_LONG).show()
    }
    val followSubscriptionPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = pendingFollowSubscription
        pendingFollowSubscription = null
        if (pending != null) {
            applyFollowSubscription(pending)
            if (pending.second && (!granted || !followNotificationsAllowed(context))) notifyFollowNotificationsOff()
            else {
                followNotificationsNotice = null
                notifySubscriptionChanged(pending.first, pending.second)
            }
        }
    }
    fun requestFollowSubscription(followTarget: DiscoveryTarget, enabled: Boolean) {
        if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingFollowSubscription = followTarget to enabled
            followSubscriptionPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            applyFollowSubscription(followTarget to enabled)
            if (enabled && !followNotificationsAllowed(context)) notifyFollowNotificationsOff()
            else {
                followNotificationsNotice = null
                notifySubscriptionChanged(followTarget, enabled)
            }
        }
    }
    val releaseState by releaseRepository.state.collectAsStateWithLifecycle()
    var agendaOpen by rememberSaveable { mutableStateOf(false) }
    var inlineReminder by remember { mutableStateOf<ReleaseEntry?>(null) }
    var inlinePermissionDenied by remember { mutableStateOf(false) }
    var releaseRouteUnavailable by remember { mutableStateOf(false) }
    SideEffect { retainedState.agendaVisible = agendaOpen }
    var reveal by remember { mutableStateOf(emptyList<ReleaseEntry>()) }
    val releaseToday = rememberReleaseCalendar(onRefresh = {
        scope.launch(Dispatchers.IO) { releaseRepository.reconcile() }
    })
    LaunchedEffect(active) { if (active) withContext(Dispatchers.IO) { releaseRepository.reconcile() } }
    val releaseMarket = app.sources.audible.signedInMarket()?.id ?: "us"
    LaunchedEffect(sources, releaseMarket, follows) {
        withContext(Dispatchers.IO) { releaseRepository.reconcileScope(sources.map { it.id }.toSet(), releaseMarket, follows) }
    }
    LaunchedEffect(requestedRelease) {
        if (requestedRelease != null) {
            agendaOpen = true
        }
    }
    val exploreScreenState = rememberSaveableStateHolder()
    var handledSearchRequest by rememberSaveable { mutableIntStateOf(0) }
    var focusSearchRequest by rememberSaveable { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<CatalogGroup?>(null) }
    var nonce by remember { mutableIntStateOf(0) }
    var handledRefresh by remember { mutableIntStateOf(0) }
    val results = content.results
    var loading by remember { mutableStateOf(true) }
    var ranking by remember { mutableStateOf(true) }
    var completedChecks by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf<CatalogBook?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var statusOpen by rememberSaveable { mutableStateOf(false) }
    var targetLimit by rememberSaveable { mutableIntStateOf(12) }

    fun suspendSearchForEntity() {
        if (exploreSearchSession.destinationOpen) {
            searchEntityReturn = true
            exploreSearchSession.destinationOpen = false
        }
    }
    fun browse(value: DiscoveryTarget) { suspendSearchForEntity(); targetJson = Json.encodeToString(value); seedJson = null; detail = null }
    fun similar(value: CatalogBook) { suspendSearchForEntity(); seedJson = Json.encodeToString(value.copy(audioUrl = null)); targetJson = null; detail = null }
    fun backFromEntity() {
        targetJson = null; seedJson = null
        if (searchEntityReturn) {
            searchEntityReturn = false
            exploreSearchSession.destinationOpen = true
        }
    }
    fun rate(book: CatalogBook, verdict: String?) {
        val key = catalogWorkKey(book)
        if (verdict == "hidden") retainedState.pendingHidden += key
        scope.launch {
            var saved = false
            try {
                app.discovery.rate(book, verdict)
                saved = true
                if (verdict == "hidden") hidden = book
                actionError = null
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { actionError = "Your preference could not be saved. Try again." }
            finally { if (!saved && verdict == "hidden") retainedState.pendingHidden -= key }
        }
    }
    LaunchedEffect(requestedTarget, requestedSeed, requestedExplore, requestedQuery) {
        if (requestedTarget != null || requestedSeed != null || requestedExplore) { agendaOpen = false }
        requestedTarget?.let(::browse); requestedSeed?.let(::similar)
        if (requestedExplore || requestedQuery != null) {
            view = "Explore"; targetJson = null; seedJson = null; search = requestedQuery
            if (requestedQuery != null) exploreSearchSession.destinationOpen = true

        }
        if (requestedTarget != null || requestedSeed != null || requestedExplore || requestedQuery != null) onRequestConsumed()
    }
    LaunchedEffect(searchRequest) {
        if (searchRequest != handledSearchRequest) {
            handledSearchRequest = searchRequest
            agendaOpen = false
            exploreSearchSession.destinationOpen = true
            focusSearchRequest++
        }
    }
    val targets = content.targets
    LaunchedEffect(content, target, seed, saved, follows, taste, view) {
        if (seed != null || (target == null && seed == null && view != "For you")) return@LaunchedEffect
        content.targets = withContext(Dispatchers.Default) {
            when { target != null -> listOf(target)
                seed != null -> PersonalDiscovery.targets(listOf(Book(title = seed.title, author = seed.author, description = seed.description, series = seed.series)), emptyList(), listOf(Taste(seed, "liked")))
                else -> PersonalDiscovery.targets(saved, follows, taste) }
        }
        content.targetsReady = true
    }
    val selectedTargets = remember(targets, targetLimit) { targets.take(targetLimit) }
    val requestKey = remember(selectedTargets) { selectedTargets.map { it.key } }
    val allTargetKeys = remember(targets) { targets.map { it.key }.toSet() }
    LaunchedEffect(content, requestKey, allTargetKeys, view, target, seed, nonce, sources) {
        if (seed != null || (target == null && seed == null && view != "For you")) return@LaunchedEffect
        content.results = content.results.filterKeys { it in allTargetKeys }
        loading = targets.isNotEmpty()
        completedChecks = 0
        val key = requestKey
        val force = nonce != handledRefresh
        handledRefresh = nonce
        try {
            // Disk reads are independent of slow/expired queries occupying the network slots.
            val cached = try { loadCached(targets) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { emptyMap() } // Individual loads report their failures below.
            content.results = cached + content.results
            coroutineScope {
                val gate = Semaphore(2)
                val updates = Channel<Pair<String, DiscoveryResult>>(Channel.UNLIMITED)
                val collector = launch { for ((key, result) in updates) content.results = content.results + (key to result) }
                selectedTargets.map { item -> async {
                    gate.withPermit {
                        val result = try { load(item, force) { cached -> updates.trySend(item.key to cached) } }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { (content.results[item.key] ?: DiscoveryResult(emptyList())).copy(warning = "Could not check ${item.name}. Try refreshing.") }
                        updates.send(item.key to result)
                        completedChecks++
                    }
                } }.awaitAll()
                updates.close(); collector.join()
            }
            content.loadedFor = key
        } finally { if (coroutineContext.isActive) loading = false }
    }
    // Keep the prepared shelves visible while refreshing/ranking off the main thread.
    var seriesReadSeed by remember { mutableStateOf<CatalogBook?>(null) }
    var seriesReadUndo by remember { mutableStateOf<SeriesReadUndo?>(null) }
    var seriesReadKnown by remember { mutableStateOf(emptyList<CatalogBook>()) }
    val candidates = remember(results, seriesReadKnown, languageFilter) { (results.values.flatMap { it.books } + seriesReadKnown).distinctBy { it.sourceId to it.id }.filterLanguages(languageFilter) }
    val releaseCandidates = remember(retainedState.results) { retainedState.results.values.flatMap { it.books }.distinctBy { it.sourceId to it.id } }
    val releaseCheckedAt = remember(retainedState.results) { retainedState.results.values.map { it.checkedAt }.filter { it > 0 }.minOrNull() }
    LaunchedEffect(releaseCandidates, saved, follows, releaseCheckedAt, loading, sources) {
        if (!loading && content === retainedState && retainedState.loadedFor == requestKey && retainedState.targetsReady) {
            withContext(Dispatchers.IO) { releaseRepository.observe(
                releaseCandidates, saved, follows, app.sources.audible.signedInMarket()?.id ?: "us", releaseCheckedAt ?: 0L) }
        }
    }
    LaunchedEffect(requestedRelease, releaseState, loading, requestKey) {
        requestedRelease?.let { key ->
            val entry = releaseEntryForNotification(releaseState, key)
            when {
                key == "agenda" -> onReleaseConsumed()
                entry != null -> {
                    detail = CatalogGroup(entry.workKey, entry.book, listOf(entry.book))
                    releaseRouteUnavailable = false
                    onReleaseConsumed()
                }
                !loading && retainedState.targetsReady && retainedState.loadedFor == requestKey -> {
                    releaseRouteUnavailable = true
                    onReleaseConsumed()
                }
            }
        }
    }

    LaunchedEffect(active, releaseState, detail, agendaOpen, view, seriesReadSeed, releaseToday) {
        if (active && detail == null && !agendaOpen && view == "For you" && seriesReadSeed == null && target == null && seed == null) {
            reveal = releaseRepository.pendingReveal(releaseToday)
        }
    }
    seriesReadSeed?.let { selected ->
        SeriesReadSelectionSheet(selected, candidates + seriesReadKnown + saved.map { it.discoveryBook() }, load,
            save = { seedBook, checked -> seriesReadUndo = app.library.markSeriesRead(seedBook, checked) },
            onDiscovered = { found -> seriesReadKnown = (seriesReadKnown + found).distinctBy { it.sourceId to it.id } },
            onDismiss = { seriesReadSeed = null })
    }
    val excluded = remember(taste, retainedState.pendingHidden) {
        retainedState.pendingHidden + taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) }
    }
    // First value inline so finished books never flash on the shelf; later library changes recompute off main.
    val initialCompleted = remember { finishedDiscoveryWorkKeys(saved) }
    val completed by produceState(initialCompleted, saved) { value = withContext(Dispatchers.Default) { finishedDiscoveryWorkKeys(saved) } }
    val page = remember(content.page, excluded, completed, target, languageFilter) {
        (if (target == null) content.page.withoutWorks(excluded + completed) else content.page).filterLanguages(languageFilter)
    }
    LaunchedEffect(content, candidates, target, seed, saved, follows, taste, view) {
        if (seed != null || (target == null && seed == null && view != "For you")) return@LaunchedEffect
        ranking = true
        try {
            content.page = withContext(Dispatchers.Default) { preparePersonalPage(candidates, saved, follows, taste, target, seed, releaseMarket) }
            content.rankedFor = candidates
        } finally { if (coroutineContext.isActive) ranking = false }
    }
    val followed = remember(follows) { discoveryFollows(follows) }
    val followingPrefs = remember(app) { app.getSharedPreferences("discovery-following", 0) }
    var followingSort by remember { mutableStateOf(runCatching { FollowingSort.valueOf(followingPrefs.getString("sort", null).orEmpty()) }.getOrDefault(FollowingSort.Recent)) }
    var followingRetry by remember { mutableIntStateOf(0) }
    val followingCatalogs = retainedState.following
    val followingScope = sources.map { it.id }.sorted() + followed.map { it.key }.sorted() + listOf(releaseMarket, followingRetry.toString())
    LaunchedEffect(view, target, seed, followingScope) {
        if (view != "Following" || target != null || seed != null) return@LaunchedEffect
        if (followingCatalogs.loadedScope == followingScope) return@LaunchedEffect
        followingCatalogs.loading = true
        followingCatalogs.results = followingCatalogs.results.filterKeys { key -> followed.any { it.key == key } }
        followingCatalogs.settled = emptySet()
        try {
            loadFollowingCatalogs(followed.filter { it.kind == "author" }, loadCached, load, force = followingRetry > 0) { key, value, settled ->
                followingCatalogs.results = followingCatalogs.results + (key to value)
                if (settled) followingCatalogs.settled += key
            }
            followingCatalogs.loadedScope = followingScope
        } finally { followingCatalogs.loading = false }
    }
    LaunchedEffect(followed, followingCatalogs.results, followingSort, languageFilter) {
        followingCatalogs.authors = withContext(Dispatchers.Default) { followingAuthors(followed, followingCatalogs.results.mapValues { (_, result) -> result.copy(books = result.books.filterLanguages(languageFilter)) }, followingSort) }
    }
    val checked = results.values.map { it.checkedAt }.filter { it > 0 }.minOrNull()
    val updatedText = remember(checked) { checked?.let {
        val at = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())
        if (at.toLocalDate() == java.time.LocalDate.now()) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))
        else at.format(java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.getDefault()))
    } }
    val phase = discoveryPhase(content.targetsReady, targets.size, content.loadedFor == requestKey, content.rankedFor == candidates, page.shelves.any { it.rows.isNotEmpty() })
    val busy = loading || phase == DiscoveryPhase.Loading
    val entityOpen = target != null || seed != null

    androidx.activity.compose.BackHandler(enabled = !exploreSearchSession.destinationOpen && !entityOpen && (view == "Following" || view == "Explore")) { view = "For you"; search = null }
    androidx.activity.compose.BackHandler(enabled = !exploreSearchSession.destinationOpen && entityOpen) { backFromEntity() }
    Column(Modifier.fillMaxSize()) {
        SeriesReadUndoNotice(seriesReadUndo,
            onUndo = { seriesReadUndo?.let { undo -> scope.launch { app.library.undoSeriesRead(undo); seriesReadUndo = null } } },
            onDismiss = { seriesReadUndo = null })
        followNotificationsNotice?.let { notice ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Muted)
                TextButton(onClick = { followNotificationsNotice = null }) { Text("Dismiss") }
            }
        }
        if (!agendaOpen && !exploreSearchSession.destinationOpen && entityOpen) Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::backFromEntity) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to discovery") }
            Text(target?.name ?: "Similar to ${seed?.title}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
        } else if (!agendaOpen && !exploreSearchSession.destinationOpen && !(view == "Explore" && retainedState.picker.open)) Row(Modifier.padding(horizontal = 24.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("For you", "Following", "Explore").forEach { label -> FilterChip(view == label, onClick = { view = label; search = null }, label = { Text(label) },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp), border = null,
                colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f),
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer)) }
        }
        if (agendaOpen) {
            if (releaseRouteUnavailable) Text("This recording is no longer available in the release agenda.",
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
            ReleaseAgenda(releaseState, onBack = { agendaOpen = false },
                onOpen = { entry -> detail = CatalogGroup(entry.workKey, entry.book, listOf(entry.book)) },
                onReminder = { key, enabled -> scope.launch(Dispatchers.IO) { releaseRepository.setReminder(key, enabled) } },
                onHide = { key -> scope.launch(Dispatchers.IO) { releaseRepository.hide(key) } },
                onPermissionChanged = { scope.launch(Dispatchers.IO) { releaseRepository.reconcile() } },
                onActivateReminder = { key -> withContext(Dispatchers.IO) { releaseRepository.activateReminder(key) } },
                todayFor = { releaseToday })
        } else if (seed != null && !exploreSearchSession.destinationOpen) {
            GoodreadsRelatedScreen(seed, sources.any { it.id == "goodreads" }, app.sources::relatedGoodreads) { book ->
                detail = CatalogGroup(catalogWorkKey(book), book, listOf(book))
            }
        } else if (exploreSearchSession.destinationOpen || (!entityOpen && view == "Explore")) {
            exploreScreenState.SaveableStateProvider("explore") {
            DiscoverScreen(app, sources, saved, follows, onSave, onFollow, onDownload, onSignIn, onPlay, onCheckAudibleLibrary,
                knownCatalog = candidates, pickerSession = retainedState.picker, focusSearchRequest = focusSearchRequest, requestedSearch = search, onSearchConsumed = { search = null },
                searchSession = exploreSearchSession, active = active, taste = taste, onTaste = ::rate, onBrowseTarget = ::browse, onSimilar = ::similar, onFollowSeries = onFollowSeries, loadCatalog = loadCatalog)
            }
        } else if (target?.kind == "series") {
            val seriesTarget = target!!
            val isFollowed = followed.any { it.key == seriesTarget.key }
            SeriesDetailScreen(seriesTarget, candidates, saved, busy, isFollowed,
                onFollow = {
                    if (isFollowed) follows.filter { discoveryFollows(listOf(it)).any { normalized -> normalized.key == seriesTarget.key } }.forEach(onUnfollow)
                    else onFollowSeries(seriesTarget.name)
                }, onRead = { seriesReadSeed = it }, onPlay = onPlay, onOpenBook = { detail = it }, modifier = Modifier.weight(1f), showTitle = false,
                subscribed = seriesTarget.key in releaseState.subscribedFollows,
                onSubscriptionChange = { enabled -> requestFollowSubscription(seriesTarget, enabled) })
        } else LazyColumn(state = if (view == "Following") followingScroll else forYouScroll, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (!entityOpen && view == "Following") {
                followingShelves(followed, followingCatalogs, followingSort,
                    onSort = { option -> followingSort = option; followingPrefs.edit().putString("sort", option.name).apply() },
                    onBrowse = ::browse, onOpen = { detail = it }, onRetry = { followingRetry++ }, onExplore = { view = "Explore" },
                    subscribedFollows = releaseState.subscribedFollows, onSubscriptionChange = ::requestFollowSubscription)
            } else {
                if (!entityOpen) item(key = "release-agenda-entry") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val next = nextInlineRelease(releaseState, releaseToday, languageFilter)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (next != null && isPastRelease(next, releaseToday)) "Recently released" else "Coming up", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                            TextButton(onClick = { agendaOpen = true }) { Text("See agenda") }
                        }
                        if (next != null && isPastRelease(next, releaseToday)) RecentReleaseCard(next, releaseToday,
                            onOpen = { detail = CatalogGroup(next.workKey, next.book, listOf(next.book)) },
                            onHide = { scope.launch(Dispatchers.IO) { releaseRepository.hide(next.key) } })
                        else if (next != null) ReleaseCard(next, true, true, next.key in releaseState.reminders, releaseToday,
                            onOpen = { detail = CatalogGroup(next.workKey, next.book, listOf(next.book)) },
                            onReminder = { inlineReminder = next },
                            onHide = { scope.launch(Dispatchers.IO) { releaseRepository.hide(next.key) } })
                        else Text("Follow authors or series to find known upcoming recordings.", style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (inlinePermissionDenied) Text("Reminder saved. Notifications are off; it stays in your agenda.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                item(key = "status", contentType = "status") { Column(Modifier.padding(start = 24.dp, end = 12.dp)) {
                    val heading = when (target?.kind) { "series" -> "Known series order"; "author" -> "Books by this author"; else -> if (seed != null) "Related books and other work by this author" else null }
                    val line = when {
                        busy -> (if (candidates.isNotEmpty()) "Refreshing suggestions…" else "Finding books…") + if (!entityOpen && selectedTargets.isNotEmpty()) " $completedChecks of ${selectedTargets.size}" else ""
                        heading != null -> heading + (updatedText?.let { " · Updated $it" } ?: "")
                        targets.isNotEmpty() -> discoveryStatusLine(selectedTargets.size, selectedTargets.size, updatedText)
                        else -> ""
                    }
                    // Details stay behind a toggle; the compact line flags catalog problems so they are not missed.
                    val warnings = results.values.mapNotNull { it.warning }.distinct().take(2)
                    val notes = listOfNotNull("Catalogs may be incomplete. Extras and unknown positions are kept separate.".takeIf { target != null },
                        "Metadata includes AudiobookDB".takeIf { results.values.any { it.books.any { b -> b.sourceId == AudiobookDbSource.ID } } }) + warnings
                    val summary = line + if (!busy && warnings.isNotEmpty()) " · Catalog issues" else ""
                    Row(Modifier.fillMaxWidth().then(if (notes.isNotEmpty()) Modifier.clickable(onClickLabel = if (statusOpen) "Hide details" else "Show details") { statusOpen = !statusOpen }
                        .semantics { stateDescription = if (statusOpen) "Expanded" else "Collapsed" } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Text(summary, Modifier.weight(1f, fill = false), color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (notes.isNotEmpty()) Icon(if (statusOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.padding(start = 4.dp).size(18.dp), tint = Muted)
                        }
                        IconButton(onClick = { nonce++ }, enabled = !loading) { Icon(Icons.Rounded.Refresh, "Refresh discovery") }
                    }
                    Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        AnimatedVisibility(statusOpen && notes.isNotEmpty()) {
                            Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { notes.forEach { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) } }
                        }
                        actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        hidden?.let { book -> Row(verticalAlignment = Alignment.CenterVertically) { Text("Hidden: ${book.title}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall); TextButton(onClick = { rate(book, null); hidden = null }) { Text(stringResource(R.string.ui_undo_a8283a)) } } }
                    }
                } }
                if (target != null && (target.kind != "narrator" || followed.any { it.key == target.key })) item(key = "follow-action") {
                    val isFollowed = followed.any { it.key == target.key }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { if (isFollowed) follows.filter { discoveryFollows(listOf(it)).any { f -> f.key == target.key } }.forEach(onUnfollow) else if (target.kind == "series") onFollowSeries(target.name) else onFollow(target.name) }, Modifier.padding(start = 16.dp).heightIn(min = 48.dp)) {
                            Icon(if (target.kind == "series") { if (isFollowed) Icons.Rounded.PlaylistRemove else Icons.Rounded.PlaylistAdd } else { if (isFollowed) Icons.Rounded.PersonRemove else Icons.Rounded.PersonAddAlt1 }, null)
                            Spacer(Modifier.width(8.dp)); Text(if (isFollowed) "Unfollow ${target.kind}" else "Follow ${target.kind}")
                        }
                        if (target.kind == "author" || target.kind == "series") {
                            val subscribed = target.key in releaseState.subscribedFollows
                            IconButton(
                                onClick = { requestFollowSubscription(target, !subscribed) },
                                modifier = Modifier.size(48.dp).semantics {
                                    selected = subscribed
                                    stateDescription = if (subscribed) "Subscribed" else "Not subscribed"
                                },
                            ) {
                                Icon(if (subscribed) Icons.Rounded.NotificationsActive else Icons.Outlined.NotificationsNone,
                                    contentDescription = if (subscribed) "Unsubscribe from ${target.kind} notifications" else "Subscribe to ${target.kind} notifications",
                                    tint = if (subscribed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (page.authorsSeries.isNotEmpty()) item(key = "author-series") { Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    page.authorsSeries.forEach { series -> AssistChip(onClick = { browse(DiscoveryTarget("series", series)) }, label = { Text(series) }) }
                } }
                if (phase == DiscoveryPhase.NoTargets || phase == DiscoveryPhase.NoSuggestions) item(key = "empty") {
                    DiscoveryEmpty(if (phase == DiscoveryPhase.NoTargets) "Make this shelf yours" else "No suggestions yet", if (phase == DiscoveryPhase.NoTargets) "Follow an author or series, save books, or mark a book as liked." else "Try another author or series, or explore a topic.") { targetJson = null; seedJson = null; view = "Explore" }
                }
                page.shelves.filter { it.rows.isNotEmpty() }.forEach { shelf ->
                    item(key = "heading:${shelf.title}", contentType = "heading") { Text(shelf.title, Modifier.padding(start = 24.dp, top = 20.dp, bottom = 8.dp), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge) }
                    items(shelf.rows, key = { "${shelf.title}:${it.group.key}" }, contentType = { "book" }) { row ->
                        DiscoveryBookRow(row.group.book.title, row.group.series(), row.group.book.author, row.group.book.coverUrl, joinMeta(row.status, row.reason), release = notableRelease(row.group.book.releaseDate), onClick = { detail = row.group }) {
                            if (target == null) {
                                var menuOpen by remember { mutableStateOf(false) }
                                Box {
                                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreVert, "Options for ${row.group.book.title}") }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(text = { Text("Mark read") }, onClick = {
                                            menuOpen = false
                                            scope.launch {
                                                try { app.library.markBookRead(row.group.book); actionError = null }
                                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                                catch (_: Exception) { actionError = "Book could not be marked read. Try again." }
                                            }
                                        })
                                        if (discoverySeries(row.group.book.series) != null) DropdownMenuItem(text = { Text("Mark series read…") }, onClick = {
                                            menuOpen = false
                                            seriesReadKnown = seriesReadKnown + candidates + row.group.offers
                                            seriesReadSeed = row.group.book
                                        })
                                        DropdownMenuItem(text = { Text("Not interested") }, onClick = { menuOpen = false; rate(row.group.book, "hidden") })
                                    }
                                }
                            }
                        }
                    }
                }
                if (taste.any { it.verdict != "liked" } && !entityOpen) item(key = "reset-hidden") {
                    TextButton(onClick = { taste.filter { it.verdict != "liked" }.forEach { rate(it.book, null) } }, Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.ui_reset_hidden_and_disliked_books_9961f9)) }
                }
                if (!entityOpen && targets.size > selectedTargets.size) item(key = "more-targets") {
                    OutlinedButton(onClick = { targetLimit += 12 }, Modifier.padding(horizontal = 24.dp), enabled = !loading) { Text(stringResource(R.string.ui_check_more_authors_and_series_a8f1d9)) }
                }
            }
        }
    }
    ReleaseReminderDialog(inlineReminder, releaseState,
        onReminder = { key, enabled -> scope.launch(Dispatchers.IO) { releaseRepository.setReminder(key, enabled) } },
        onDismiss = { inlineReminder = null },
        onPermissionChanged = { scope.launch(Dispatchers.IO) { releaseRepository.reconcile() } },
        onPermissionDenied = { inlinePermissionDenied = true },
        onActivateReminder = { key -> withContext(Dispatchers.IO) { releaseRepository.activateReminder(key) } })
    val visibleReveal = remember(reveal, languageFilter) { reveal.filter { languageFilter.allows(it.book) } }
    if (visibleReveal.isNotEmpty() && active && detail == null && !agendaOpen && seriesReadSeed == null) {
        fun dismissReveal() { releaseRepository.acknowledgeReveal(reveal.map { it.key }); reveal = emptyList() }
        ReleaseDaySheet(visibleReveal, onDismiss = ::dismissReveal, onAgenda = { dismissReveal(); agendaOpen = true },
            onOpen = { entry -> dismissReveal(); detail = CatalogGroup(entry.workKey, entry.book, listOf(entry.book)) })
    }
    detail?.let { group -> DiscoverDetail(app, group, sources, saved, follows, { detail = null }, onSave, onFollow, onDownload,
        onSignIn, onPlay, onCheckAudibleLibrary, taste, ::rate, onFollowSeries, ::browse, ::similar,
        onFindSources = { book -> detail = null; targetJson = null; seedJson = null; search = book.title; view = "Explore" }) }
}

@Composable private fun DiscoveryEmpty(title: String, explanation: String, explore: () -> Unit) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.headlineSmall)
        Text(explanation, color = Muted)
        OutlinedButton(onClick = explore) { Text(stringResource(R.string.ui_explore_books_95c662)) }
    }
}

@Composable internal fun DiscoveryBookActions(
    book: CatalogBook, taste: List<Taste>, onTaste: (CatalogBook, String?) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        BookTasteActions(book, taste, onTaste)
    }
}

/** Shared with the compact finished-book row so selection uses the same visual language. */
@Composable internal fun BookTasteActions(
    book: CatalogBook, taste: List<Taste>, onTaste: (CatalogBook, String?) -> Unit,
) {
    val verdict = taste.firstOrNull { catalogWorkKey(it.book) == catalogWorkKey(book) }?.verdict
    Text("Rate:", Modifier.padding(end = 4.dp), style = MaterialTheme.typography.labelLarge, color = Muted)
    IconToggleButton(checked = verdict == "liked", onCheckedChange = { onTaste(book, if (verdict == "liked") null else "liked") }, modifier = Modifier.size(48.dp)) {
        Icon(if (verdict == "liked") Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp, "Like", Modifier.size(20.dp))
    }
    IconToggleButton(checked = verdict == "disliked", onCheckedChange = { onTaste(book, if (verdict == "disliked") null else "disliked") }, modifier = Modifier.size(48.dp)) {
        Icon(if (verdict == "disliked") Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDown, "Not for me", Modifier.size(20.dp))
    }
    InterestedBookAction(book)
}

@Composable internal fun SimilarBooksAction(book: CatalogBook, onSimilar: (CatalogBook) -> Unit) {
    TextButton(onClick = { onSimilar(book) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.ui_similar_books_92d784))
    }
}

internal fun preparePersonalPage(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>, target: DiscoveryTarget?, seed: CatalogBook?, market: String = "us"): PersonalPage {
    val local = saved.groupBy { catalogWorkKey(it.discoveryBook()) }.mapValues { (_, editions) ->
        editions.firstOrNull { it.finished } ?: editions.first()
    }
    val groups = groupCatalog(candidates + saved.map { it.discoveryBook() })
    fun row(group: CatalogGroup, reason: String): PersonalRow {
        val book = local[catalogWorkKey(group.book)]
        val state = when { book?.finished == true -> "Finished"; book?.tracks?.isNotEmpty() == true -> "On device"; book != null -> "Saved for later"; else -> "New to your library" }
        return PersonalRow(group, reason, state, group.book.series.orEmpty())
    }
    if (target != null) {
        val matching = groups.filter { matchesDiscoveryTarget(it.book, target) }
        if (target.kind == "series") {
            val series = seriesReadingList(matching, saved)
            return PersonalPage(listOf(PersonalShelf("Numbered books", series.numbered.map { row(it, if (it == series.next) "Next unread" else "In this series") }),
                PersonalShelf("Extras and other positions", series.extras.map { row(it, "Check reading order before starting") })))
        }
        return PersonalPage(listOf(PersonalShelf("Books", matching.sortedBy { it.book.title }.map { row(it, if (target.kind == "narrator") "Narrated by ${target.name}" else "By ${target.name}") })), matching.mapNotNull { discoverySeries(it.book.series) }.distinct().sorted())
    }
    val excluded = taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) }.toSet()
    val seriesNames = (discoveryFollows(follows).filter { it.kind == "series" }.map { it.name } + saved.mapNotNull { discoverySeries(it.series) }).map(::discoveryName).toSet()
    val next = if (seed == null) groups.filter { discoveryName(discoverySeries(it.book.series).orEmpty()) in seriesNames }
        .groupBy { discoveryName(discoverySeries(it.book.series).orEmpty()) }.values.mapNotNull { seriesReadingList(it, saved).next }.filter { catalogWorkKey(it.book) !in excluded }.take(8) else emptyList()
    val releases = if (seed == null) PersonalDiscovery.releases(candidates, saved, follows).filter { catalogWorkKey(it.group.book) !in excluded } else emptyList()
    val featured = (next.map { it.key } + releases.map { it.group.key }).toSet()
    val personalShelves = if (seed == null) forYouReasonShelves(candidates, saved, follows, taste, market = market) else emptyList()
    val reasonKeys = personalShelves.flatMap { it.rows }.map { it.group.key }.toSet()
    val picks = PersonalDiscovery.rank(candidates, saved, follows, taste, seed).filter { it.group.key !in featured && it.group.key !in reasonKeys }
    val owned = if (seed == null) saved.filter { !it.finished && catalogWorkKey(it.discoveryBook()) !in excluded }.sortedByDescending { it.lastPlayedAt }.take(6) else emptyList()
    return PersonalPage(listOf(
        PersonalShelf("Next in your series", next.map { row(it, "Next unread") })) + personalShelves + listOf(
        PersonalShelf(if (seed == null) "Discover your next listen" else "Related books", picks.map { row(it.group, it.reason) }),
        PersonalShelf("Already on your shelf", groupCatalog(owned.map { it.discoveryBook() }).filter { g -> next.none { it.key == g.key } }.map { row(it, "From your library") })))
}
