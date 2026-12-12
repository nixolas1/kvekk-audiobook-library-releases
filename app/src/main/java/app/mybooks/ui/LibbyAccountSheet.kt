@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.PersistableBundle
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.mybooks.data.hasAudio
import app.mybooks.data.Book
import app.mybooks.downloads.TransferJob
import app.mybooks.R
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.libby.LibbyAccountSummary
import app.mybooks.sources.libby.LibbyCard
import app.mybooks.sources.libby.LibbyClient
import app.mybooks.sources.libby.LibbyLibrary
import app.mybooks.sources.libby.LibbyLoan
import app.mybooks.sources.libby.LibbyLendingOption
import app.mybooks.sources.libby.LibbyLendingAction
import app.mybooks.sources.libby.LibbyPairingCode
import app.mybooks.sources.libby.LibbySyncSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class LibbyLoanAttribution(
    val libraryKey: String?,
    val libraryLabel: String?,
    val cardLabel: String?,
    val dueLabel: String?,
) {
    fun subtitle(): String? = listOfNotNull(
        libraryLabel?.takeIf(String::isNotBlank),
        cardLabel?.takeIf(String::isNotBlank),
        dueLabel?.takeIf(String::isNotBlank),
    ).joinToString(" · ").takeIf(String::isNotBlank)
}

internal data class LibbyLibraryFilter(
    val id: String,
    val label: String,
    val loanCount: Int,
)

internal fun formatLibbyDueDate(
    dueAtEpochMs: Long?,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String? {
    val epoch = dueAtEpochMs?.takeIf { it > 0L } ?: return null
    return runCatching {
        val date = Instant.ofEpochMilli(epoch).atZone(zoneId).toLocalDate()
        DateTimeFormatter.ofPattern("MMM d", locale).format(date)
    }.getOrNull()
}

private fun cleanLibbyText(value: String?): String? = value?.trim()?.takeIf(String::isNotBlank)

private fun resolvedLibraryKey(
    loan: LibbyLoan,
    cardsById: Map<String, LibbyCard>,
): String? = cleanLibbyText(loan.libraryKey) ?: cleanLibbyText(cardsById[loan.cardId]?.libraryKey)

private fun resolvedLibraryIdentity(
    libraryKey: String?,
    libraryName: String?,
): String? = cleanLibbyText(libraryKey)?.lowercase(Locale.ROOT)
    ?: cleanLibbyText(libraryName)?.lowercase(Locale.ROOT)

private fun loanFilterId(
    loan: LibbyLoan,
    cardsById: Map<String, LibbyCard>,
): String? {
    val card = cardsById[loan.cardId]
    val key = cleanLibbyText(loan.libraryKey) ?: cleanLibbyText(card?.libraryKey)
    if (key != null) return "key:${key.lowercase(Locale.ROOT)}"
    val name = cleanLibbyText(loan.libraryName) ?: cleanLibbyText(card?.libraryName)
    return name?.let { "name:${it.lowercase(Locale.ROOT)}" }
}

private fun cardFilterId(card: LibbyCard): String? {
    val key = cleanLibbyText(card.libraryKey)
    if (key != null) return "key:${key.lowercase(Locale.ROOT)}"
    val name = cleanLibbyText(card.libraryName)
    return name?.let { "name:${it.lowercase(Locale.ROOT)}" }
}

/** Resolves originating library, conditional card disambiguation, and formatted due date for a loan row. */
internal fun libbyLoanAttribution(
    loan: LibbyLoan,
    allLoans: List<LibbyLoan>,
    cards: List<LibbyCard>,
    fallbackLibraryName: String? = null,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    libraryNamesByKey: Map<String, String> = emptyMap(),
): LibbyLoanAttribution {
    val cardsById = cards.associateBy { it.cardId }
    val matchedCard = cardsById[loan.cardId]
    val libraryKey = resolvedLibraryKey(loan, cardsById)
    val libraryLabel = cleanLibbyText(loan.libraryName)
        ?: cleanLibbyText(matchedCard?.libraryName)
        ?: libraryKey?.let { cleanLibbyText(libraryNamesByKey[it]) }
        ?: libraryKey
        ?: cleanLibbyText(fallbackLibraryName)
    val identity = resolvedLibraryIdentity(libraryKey, libraryLabel)
    val libraryCardIds = if (identity != null) {
        val fromCards = cards.filter { card ->
            resolvedLibraryIdentity(card.libraryKey, card.libraryName) == identity
        }.map { it.cardId }
        val fromLoans = allLoans.filter { item ->
            val itemCard = cardsById[item.cardId]
            val itemKey = resolvedLibraryKey(item, cardsById)
            val itemName = cleanLibbyText(item.libraryName) ?: cleanLibbyText(itemCard?.libraryName)
            resolvedLibraryIdentity(itemKey, itemName) == identity
        }.map { it.cardId }
        (fromCards + fromLoans).toSet()
    } else {
        emptySet()
    }
    val titleCardIds = allLoans.filter { it.id == loan.id }.map { it.cardId }.toSet()
    val includeCard = libraryCardIds.size > 1 || titleCardIds.size > 1
    val cardLabel = if (includeCard) {
        cleanLibbyText(loan.cardName)
            ?: matchedCard?.displayName
            ?: "Card …${loan.cardId.takeLast(4)}"
    } else {
        null
    }
    val dueLabel = formatLibbyDueDate(loan.dueAtEpochMs, zoneId, locale)?.let { "Due $it" }
    return LibbyLoanAttribution(
        libraryKey = libraryKey,
        libraryLabel = libraryLabel,
        cardLabel = cardLabel,
        dueLabel = dueLabel,
    )
}

/** Builds distinct library filter options across loans and connected cards without duplicating libraries. */
internal fun libbyLibraryFilters(
    loans: List<LibbyLoan>,
    cards: List<LibbyCard>,
    libraryNamesByKey: Map<String, String> = emptyMap(),
): List<LibbyLibraryFilter> {
    val cardsById = cards.associateBy { it.cardId }
    val entries = linkedMapOf<String, Pair<LibbyLibraryFilter, Boolean>>()
    fun record(id: String, candidateLabel: String, hasExplicitName: Boolean, countIncrement: Int) {
        val existing = entries[id]
        if (existing == null) {
            entries[id] = LibbyLibraryFilter(id = id, label = candidateLabel, loanCount = countIncrement) to hasExplicitName
        } else {
            val (filter, existingHasName) = existing
            val useCandidate = !existingHasName && hasExplicitName
            entries[id] = filter.copy(
                label = if (useCandidate) candidateLabel else filter.label,
                loanCount = filter.loanCount + countIncrement,
            ) to (existingHasName || hasExplicitName)
        }
    }
    loans.forEach { loan ->
        val id = loanFilterId(loan, cardsById) ?: return@forEach
        val card = cardsById[loan.cardId]
        val key = resolvedLibraryKey(loan, cardsById)
        val explicitName = cleanLibbyText(loan.libraryName)
            ?: cleanLibbyText(card?.libraryName)
            ?: key?.let { cleanLibbyText(libraryNamesByKey[it]) }
        val label = explicitName ?: key ?: return@forEach
        record(id, label, explicitName != null, 1)
    }
    cards.forEach { card ->
        val id = cardFilterId(card) ?: return@forEach
        val key = cleanLibbyText(card.libraryKey)
        val explicitName = cleanLibbyText(card.libraryName)
            ?: key?.let { cleanLibbyText(libraryNamesByKey[it]) }
        val label = explicitName ?: key ?: return@forEach
        record(id, label, explicitName != null, 0)
    }
    return entries.values.map { it.first }
}

internal fun libbyFilterLoans(
    loans: List<LibbyLoan>,
    filterId: String?,
    cards: List<LibbyCard>,
): List<LibbyLoan> {
    if (filterId == null) return loans
    val cardsById = cards.associateBy { it.cardId }
    return loans.filter { loanFilterId(it, cardsById) == filterId }
}

@Composable internal fun LibbyManagementScreen(client: LibbyClient, libraryName: String,
    onConnectionChanged: (Boolean) -> Unit = {}, onBrowse: () -> Unit, onLibrary: () -> Unit,
    onDownload: (LibbyLoan) -> Unit, onOpenLibbyApp: () -> Unit, onBack: () -> Unit,
    selectedTitle: CatalogBook? = null, books: List<Book> = emptyList(), transfers: List<TransferJob> = emptyList(),
    onPlay: (Book) -> Unit = {}, onDownloads: () -> Unit = {},
    libraries: List<LibbyLibrary> = emptyList(), onSyncCards: (List<LibbyCard>) -> Unit = {}) {
    var connected by remember(client) { mutableStateOf(client.connected) }
    var showInstructions by remember { mutableStateOf(false) }
    var pairing by remember(client) { mutableStateOf<LibbyPairingCode?>(null) }
    var pairingJob by remember(client) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var showAddCard by remember(client) { mutableStateOf(false) }
    var addCardError by remember(client) { mutableStateOf<String?>(null) }
    var lending by remember(selectedTitle?.id) { mutableStateOf<List<LibbyLendingOption>>(emptyList()) }
    var heldCards by remember(selectedTitle?.id) { mutableStateOf<Set<String>>(emptySet()) }
    var generation by remember { mutableIntStateOf(0) }
    var notice by remember(selectedTitle?.id) { mutableStateOf<String?>(null) }
    val titleScope = selectedTitle?.let(::libbyTitleScope)
    val titleId = titleScope?.second
    val titleLibrary = titleScope?.first
    var loans by remember(client, selectedTitle?.id) { mutableStateOf<List<LibbyLoan>>(emptyList()) }
    var cards by remember(client) { mutableStateOf(client.cards.value) }
    var accounts by remember(client) { mutableStateOf<List<LibbyAccountSummary>>(emptyList()) }
    var failedAccounts by remember(client) { mutableStateOf<Set<String>>(emptySet()) }
    var selectedLibraryFilter by remember(client, selectedTitle?.id) { mutableStateOf<String?>(null) }
    var initialRefreshStarted by remember(client, selectedTitle?.id) { mutableStateOf(false) }
    var refreshed by remember(selectedTitle?.id) { mutableStateOf(false) }
    var busy by remember(selectedTitle?.id) { mutableStateOf(false) }
    var error by remember(selectedTitle?.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val distinctLibraries = remember(libraries) { libraries.distinctBy { it.key } }
    val libraryNamesByKey = remember(distinctLibraries) { distinctLibraries.associate { it.key to it.name } }
    val singleLibraryName = distinctLibraries.firstOrNull()?.name ?: libraryName
    val librariesSubtitle = if (distinctLibraries.size > 1) {
        distinctLibraries.take(3).joinToString(" · ") { it.name } +
            if (distinctLibraries.size > 3) " +${distinctLibraries.size - 3} more" else ""
    } else null
    val browseSubtitle = librariesSubtitle ?: singleLibraryName
    val fallbackLibrary = if (distinctLibraries.size <= 1) singleLibraryName else null
    val totalAccounts = if (connected) maxOf(accounts.size, client.connectedAccountCount()) else 0
    fun applySnapshot(snapshot: LibbySyncSnapshot) {
        loans = snapshot.loans
        cards = snapshot.cards
        accounts = snapshot.accounts
        failedAccounts = snapshot.failedAccountIds
        onSyncCards(snapshot.cards)
    }
    fun resetDisconnectedState() {
        connected = false
        onConnectionChanged(false)
        loans = emptyList()
        cards = emptyList()
        accounts = emptyList()
        failedAccounts = emptySet()
        lending = emptyList()
        heldCards = emptySet()
        notice = null
        error = null
        addCardError = null
        showAddCard = false
        pairing = null
        pairingJob?.cancel(); pairingJob = null
        selectedLibraryFilter = null
        onSyncCards(emptyList())
    }
    var choosingCard by remember(client, selectedTitle?.id) { mutableStateOf<List<LibbyLendingOption>?>(null) }
    val lendingRequests = remember(client, scope) { LibbyLending(client, scope,
        onBorrowed = { _, loan -> lending = emptyList(); busy = false; onDownload(loan) },
        onSynced = { snapshot -> if (client.connected) applySnapshot(snapshot) }) }
    val lendingSteps by lendingRequests.steps.collectAsStateWithLifecycle()
    val titleLendingStep = if (titleLibrary != null && titleId != null) lendingSteps[lendingRequests.key(titleLibrary, titleId)] else null
    LaunchedEffect(titleLendingStep) {
        when (val step = titleLendingStep) {
            is LibbyLendingStep.Placed -> if (step.action == LibbyLendingAction.HOLD) {
                heldCards = heldCards + step.cardId
                notice = "Hold placed. Check Libby when it is ready to borrow."
                busy = false
            }
            is LibbyLendingStep.Rejected -> { error = step.message; busy = false }
            is LibbyLendingStep.ChooseCard -> { choosingCard = step.options; busy = false }
            is LibbyLendingStep.Blocked -> { error = step.reason; busy = false }
            else -> Unit
        }
    }
    choosingCard?.let { options -> ModalBottomSheet(onDismissRequest = { choosingCard = null; titleLibrary?.let { key -> titleId?.let { id -> lendingRequests.clear(key, id) } } }) {
        Text("Choose a library card", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleMedium)
        options.forEach { option -> TextButton(onClick = { choosingCard = null; busy = true; lendingRequests.submit(option) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp)) { Text(listOfNotNull(option.confirmedTitle, option.confirmedLibrary, option.cardLabel, if (option.action == LibbyLendingAction.HOLD) "Place hold" else "Borrow and download").joinToString(" · ")) } }
        Spacer(Modifier.height(24.dp))
    } }
    fun openSetupWebsite(url: String) {
        try {
            // Select the browser category so Libby's app links cannot intercept this session.
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
            })
        } catch (_: android.content.ActivityNotFoundException) {
            error = "No web browser is available. Open Libby on your signed-in device and follow the steps above."
        }
    }
    /** This device displays a setup code until Libby's Copy To Another Device screen approves it. */
    fun linkLibby(onFailure: (String) -> Unit, onLinked: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        pairingJob = scope.launch {
            try {
                client.connectWithLibbyApp { pairing = it }
                connected = true; onConnectionChanged(true); showInstructions = false
                cards = client.cards.value; onSyncCards(cards)
                onLinked()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (app.mybooks.BuildConfig.DEBUG) android.util.Log.w("LibbyPairing", "connect failed type=${e.javaClass.name}" +
                    (e as? java.io.IOException)?.let { " message=${it.message}" }.orEmpty())
                onFailure(if (connected) "Could not refresh your loans. Try again or open this title in Libby."
                    else "Could not connect. Try again, then copy and paste the new code in Libby.")
            } finally { pairing = null; pairingJob = null; refreshed = true; busy = false }
        }
    }
    fun refresh() {
        if (!connected || busy) return
        val requestGeneration = generation
        busy = true; error = null
        scope.launch {
            try {
                val snapshot = client.sync()
                if (requestGeneration == generation && client.connected) {
                    applySnapshot(snapshot)
                    lending = emptyList()
                    if (titleLibrary != null && titleId != null && snapshot.loans.none { it.id == titleId && libbyLibraryMatches(titleLibrary, it.libraryKey, it.libraryKeys) }) {
                        val options = client.lendingOptions(titleLibrary, titleId)
                        if (requestGeneration == generation && client.connected) lending = options
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (requestGeneration == generation && client.connected) error = "Could not refresh your loans. Try again or open this title in Libby."
            }
            finally {
                if (requestGeneration == generation) {
                    refreshed = true
                    busy = false
                }
            }
        }
    }
    fun disconnectSingleAccount(accountId: String) {
        if (busy) return
        generation++
        client.disconnectAccount(accountId)
        if (!client.connected) {
            resetDisconnectedState()
        } else {
            cards = client.cards.value
            loans = loans.filterNot { it.accountId == accountId }
            accounts = accounts.filterNot { it.accountId == accountId }
            failedAccounts = failedAccounts - accountId
            onSyncCards(cards)
            refresh()
        }
    }
    LaunchedEffect(client, selectedTitle?.id) {
        generation++; lending = emptyList()
        initialRefreshStarted = true
        refresh()
    }
    val latestRefresh by rememberUpdatedState(newValue = { if (initialRefreshStarted) refresh() })
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) { latestRefresh() } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun submit(option: LibbyLendingOption) {
        if (busy || lendingRequests.busy) return
        busy = true; error = null; notice = null
        lendingRequests.submit(option)
    }
    BackHandler(onBack = onBack)
    val (selectedLoans, otherLoans) = loans.partition { loan -> selectedTitle?.let { libbyLoanMatches(it, loan) } == true }
    val libraryFilters = remember(otherLoans, cards, libraryNamesByKey) { libbyLibraryFilters(otherLoans, cards, libraryNamesByKey) }
    val activeLibraryFilter = selectedLibraryFilter?.takeIf { id -> libraryFilters.size > 1 && libraryFilters.any { it.id == id } }
    val displayedOtherLoans = remember(otherLoans, activeLibraryFilter, cards) { libbyFilterLoans(otherLoans, activeLibraryFilter, cards) }
    val partialFailureNotice = when {
        failedAccounts.isEmpty() -> null
        loans.isNotEmpty() -> if (failedAccounts.size == 1) {
            "One Libby connection could not refresh. Showing loans from your other cards."
        } else {
            "Some Libby connections could not refresh. Showing loans from your other cards."
        }
        else -> if (failedAccounts.size == 1) {
            "One Libby connection could not refresh. Tap Refresh to try again."
        } else {
            "Some Libby connections could not refresh. Tap Refresh to try again."
        }
    }
    val libraryTypeface = remember { FontFamily(Font(R.font.fraunces_semibold, FontWeight.SemiBold)) }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            selectedTitle?.let { title -> item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title.title, fontFamily = libraryTypeface, style = MaterialTheme.typography.headlineSmall)
                    if (title.author.isNotBlank()) Text(title.author, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (connected && (!refreshed || busy) && selectedLoans.isEmpty()) {
                        Text("Checking your loans and borrowing options…", style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (selectedLoans.isNotEmpty()) selectedLoans.forEach { loan ->
                        val attribution = libbyLoanAttribution(loan, loans, cards, fallbackLibrary, libraryNamesByKey = libraryNamesByKey)
                        if (selectedLoans.size > 1) {
                            attribution.subtitle()?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                        } else {
                            attribution.subtitle()?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        LibbyOfflineAction(loan, !busy, libbyLoanAcquisition(loan, books, transfers), onDownload, onPlay, onDownloads)
                        LibbyOfficialLoanAction(loan, books)
                    } else if (lending.isEmpty()) {
                        Text(if (connected) "Open Libby to check this title’s availability and your card." else "Connect your library cards below to check borrowing options here.", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onOpenLibbyApp) { Text("Open title in Libby") }
                    } else lending.forEach { option ->
                        if (option.held || option.cardId in heldCards) {
                            Text("On hold · ${option.cardLabel}", style = MaterialTheme.typography.titleMedium)
                        } else {
                            Text(listOfNotNull(option.confirmedTitle, option.confirmedLibrary, option.cardLabel).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
                            option.period?.let { Text("Loan period: $it ${option.units.orEmpty()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            when (option.action) {
                                LibbyLendingAction.BORROW -> {
                                    Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { submit(option) }) { Text("Borrow and download") }
                                }
                                LibbyLendingAction.HOLD -> Button(enabled = !busy, onClick = { submit(option) }) { Text("Place hold") }
                                LibbyLendingAction.OFFICIAL -> {
                                    Text(option.denial?.let(::libbyLendingDenialReason) ?: "Libby needs to check this card or lending offer before you can borrow.", style = MaterialTheme.typography.bodyMedium)
                                    Button(enabled = !busy, onClick = onOpenLibbyApp) { Text("Open title in Libby") }
                                }
                            }
                        }
                    }
                    if (connected && refreshed && !busy && selectedLoans.isEmpty() && lending.isNotEmpty() &&
                        lending.none { it.action == LibbyLendingAction.OFFICIAL && !it.held && it.cardId !in heldCards }) {
                        TextButton(onClick = onOpenLibbyApp) { Text("Open title in Libby") }
                    }
                    if (connected) {
                        if (otherLoans.isEmpty() && selectedLoans.isNotEmpty()) {
                            partialFailureNotice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                        }
                        notice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (error != null) TextButton(enabled = !busy, onClick = ::refresh) { Text("Refresh loans") }
                    }
                }
                }
            } }
        item {
            val librariesTitle = if (distinctLibraries.size > 1) "${distinctLibraries.size} libraries" else singleLibraryName
            val librariesAction = if (distinctLibraries.size > 1) "Manage libraries" else "Change library"
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SourceLogo("no.deichman.libby", Modifier.size(40.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(librariesTitle, fontFamily = libraryTypeface, style = MaterialTheme.typography.titleLarge)
                        librariesSubtitle?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                        }
                    }
                    TextButton(onClick = onLibrary) { Text(librariesAction) }
                }
            }
        }
        if (!connected) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (client.needsReconnect) "Reconnect your Libby account" else "Bring your loans here", fontFamily = libraryTypeface, style = MaterialTheme.typography.headlineSmall)
                    Text(if (client.needsReconnect)
                        "Kvekk has disconnected your previous Libby sign-in. Your loans and downloaded books are unchanged. To reconnect, copy the setup code from Kvekk and paste it in Libby under Menu → Copy To Another Device. If you linked several accounts, reconnect each one."
                    else "Connect the library cards you already use in Libby to download and listen in Kvekk.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val shown = pairing
                    if (shown != null) LibbyPairingCodeCard(shown) { pairingJob?.cancel() }
                    val setupAction: () -> Unit = {
                        linkLibby(onFailure = { error = it }) {
                            val snapshot = client.sync()
                            applySnapshot(snapshot)
                            lending = if (titleLibrary != null && titleId != null && snapshot.loans.none { it.id == titleId && libbyLibraryMatches(titleLibrary, it.libraryKey, it.libraryKeys) }) client.lendingOptions(titleLibrary, titleId) else emptyList()
                        }
                    }
                    // With a title in context, opening it in Libby is the primary step; setup stays visible but secondary.
                    if (shown == null && selectedTitle != null) FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = setupAction) { Text("Connect Libby") }
                    else if (shown == null) Button(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = setupAction) { Text("Connect Libby") }
                    if (busy && shown == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = { showInstructions = !showInstructions }, contentPadding = PaddingValues(0.dp)) {
                        Text("How to connect Libby")
                        Icon(if (showInstructions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.padding(start = 8.dp).size(20.dp))
                    }
                    if (showInstructions) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SourceSetupStep("1", "Tap Connect Libby, then Copy code.")
                            SourceSetupStep("2", "In Libby, open Menu → Copy To Another Device, then paste the code. You can also type it on another device.")
                            SourceSetupStep("3", "Kvekk links your library cards as soon as Libby confirms the code.")
                        }
                    }
                }
            }
            item {
                Column {
                    SourceNavigationRow("Open Libby website", "Sign in to Libby in your browser, then paste the setup code there.", onClick = { openSetupWebsite("https://libbyapp.com/") })
                    SourceNavigationRow("Libby setup guide", "Steps for linking another device.", onClick = { openSetupWebsite("https://help.libbyapp.com/en-us/6070.htm") })
                    SourceNavigationRow("Browse audiobooks", browseSubtitle, onClick = onBrowse)
                    if (selectedTitle == null) SourceNavigationRow("Open Libby app", "Borrow with your library cards.", onClick = onOpenLibbyApp)
                }
            }
        } else {
            if (selectedTitle == null || otherLoans.isNotEmpty()) item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (selectedTitle == null) "Your loans" else "Other loans", fontFamily = libraryTypeface, style = MaterialTheme.typography.headlineSmall)
                        TextButton(enabled = !busy, onClick = ::refresh) { Text("Refresh") }
                    }
                    partialFailureNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (refreshed && !busy && error == null && loans.isEmpty() && failedAccounts.isEmpty()) {
                        Text("No loans yet. Find a title in Explore to borrow here when available, or borrow in Libby and refresh your loans.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (libraryFilters.size > 1 && otherLoans.isNotEmpty()) {
                item(key = "loan-library-filters") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "all") {
                            FilterChip(
                                selected = activeLibraryFilter == null,
                                onClick = { selectedLibraryFilter = null },
                                label = { Text("All (${otherLoans.size})") },
                            )
                        }
                        items(libraryFilters, key = { it.id }) { filter ->
                            FilterChip(
                                selected = activeLibraryFilter == filter.id,
                                onClick = { selectedLibraryFilter = if (activeLibraryFilter == filter.id) null else filter.id },
                                label = { Text(filter.label) },
                            )
                        }
                    }
                }
            }
            if (otherLoans.isNotEmpty() && displayedOtherLoans.isEmpty()) {
                item(key = "filtered-loans-empty") {
                    Text("No loans from this library.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(displayedOtherLoans, key = { "${it.cardId}:${it.id}" }) { loan ->
                val attribution = libbyLoanAttribution(loan, loans, cards, fallbackLibrary, libraryNamesByKey = libraryNamesByKey)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(loan.title, style = MaterialTheme.typography.titleMedium)
                    if (loan.author.isNotBlank()) Text(loan.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    attribution.subtitle()?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    LibbyOfflineAction(loan, !busy, libbyLoanAcquisition(loan, books, transfers), onDownload, onPlay, onDownloads)
                    LibbyOfficialLoanAction(loan, books)
                }
                HorizontalDivider(Modifier.padding(top = 16.dp))
            }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (selectedTitle == null) notice?.let { text -> item { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            if (selectedTitle == null) error?.let { text -> item { Text(text, color = MaterialTheme.colorScheme.error) } }
            if (cards.isNotEmpty()) {
                item(key = "connected-cards-header") {
                    Text("Connected cards", fontFamily = libraryTypeface, style = MaterialTheme.typography.titleLarge)
                }
                item(key = "connected-cards-list") {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            cards.forEachIndexed { index, card ->
                                if (index > 0) HorizontalDivider()
                                val cardLibrary = cleanLibbyText(card.libraryName)
                                    ?: cleanLibbyText(card.libraryKey)?.let { libraryNamesByKey[it] ?: it }
                                    ?: "Library card"
                                val loanUsage = card.loanLimit?.let { limit -> "${card.loanCount}/$limit loans" }
                                val cardSubtitle = listOfNotNull(card.displayName, loanUsage).joinToString(" · ")
                                val statusFlags = listOfNotNull(
                                    if (card.isExpired) "Expired" else null,
                                    if (card.isSuspended) "Suspended" else null,
                                    if (card.isVisiting) "Visiting" else null,
                                )
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(cardLibrary, style = MaterialTheme.typography.titleSmall)
                                        Text(cardSubtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (statusFlags.isNotEmpty()) {
                                            Text(statusFlags.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                    if (totalAccounts > 1) {
                                        TextButton(enabled = !busy, onClick = { disconnectSingleAccount(card.accountId) }) {
                                            Text("Disconnect")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "add-another-setup-code") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(enabled = !busy, onClick = { showAddCard = !showAddCard; addCardError = null }, contentPadding = PaddingValues(0.dp)) {
                        Text("Add another Libby account")
                        Icon(if (showAddCard) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.padding(start = 8.dp).size(20.dp))
                    }
                    if (showAddCard) {
                        Text("Link another library card or Libby account with a setup code.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        pairing?.let { LibbyPairingCodeCard(it) { pairingJob?.cancel() } }
                        if (pairing == null) FilledTonalButton(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                linkLibby(onFailure = { addCardError = it }) {
                                    showAddCard = false
                                    val snapshot = client.sync()
                                    applySnapshot(snapshot)
                                    lending = if (titleLibrary != null && titleId != null && snapshot.loans.none { it.id == titleId && libbyLibraryMatches(titleLibrary, it.libraryKey, it.libraryKeys) }) {
                                        client.lendingOptions(titleLibrary, titleId)
                                    } else emptyList()
                                }
                            },
                        ) { Text("Link account") }
                        if (busy && pairing == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        addCardError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        }
        if (connected) item {
            Column {
                SourceNavigationRow("Browse audiobooks", browseSubtitle, onClick = onBrowse)
                if (selectedTitle == null) SourceNavigationRow("Open Libby app", "Borrow with your library cards.", onClick = onOpenLibbyApp)
            }
        }
        if (connected) item {
            TextButton(enabled = !busy, onClick = {
                generation++
                client.disconnect()
                resetDisconnectedState()
            }) { Text(if (totalAccounts > 1) "Disconnect all" else "Disconnect Libby") }
        }
    }
    }
}

/** Copy the unformatted setup code; the pairing session renews it automatically on expiry. */
@Composable private fun LibbyPairingCodeCard(pairing: LibbyPairingCode, onCancel: () -> Unit) {
    val context = LocalContext.current
    fun secondsLeft() = ((pairing.expiresAtEpochMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L).toInt()
    var remainingSeconds by remember(pairing) { mutableIntStateOf(secondsLeft()) }
    var copyFeedback by remember(pairing) { mutableStateOf<String?>(null) }
    LaunchedEffect(pairing) {
        while (true) {
            remainingSeconds = secondsLeft()
            if (remainingSeconds == 0) copyFeedback = null
            delay(1_000)
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Copy your Libby setup code", style = MaterialTheme.typography.titleMedium)
            Text("In Libby, open Menu → Copy To Another Device, then paste the code.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                enabled = remainingSeconds > 0,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = {
                    if (secondsLeft() == 0) {
                        remainingSeconds = 0
                        copyFeedback = null
                    } else {
                        copyFeedback = runCatching {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                                ?: error("Clipboard unavailable")
                            val clip = ClipData.newPlainText("Libby setup code", pairing.code)
                            clip.description.extras = PersistableBundle().apply {
                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                            }
                            clipboard.setPrimaryClip(clip)
                            "Code copied. Paste it in Libby."
                        }.getOrElse { "Could not copy. Try again or type the code in Libby." }
                    }
                },
            ) { Text("Copy code") }
            copyFeedback?.let {
                Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Manual entry ·", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(pairing.code.take(4) + " " + pairing.code.drop(4), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            }
            Text(if (remainingSeconds > 0) "Waiting for Libby · expires in ${remainingSeconds}s" else "Waiting for Libby · getting a new code…",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onCancel, contentPadding = PaddingValues(0.dp)) { Text("Cancel") }
        }
    }
}

@Composable private fun LibbyOfflineAction(loan: LibbyLoan, enabled: Boolean,
    acquisition: LibbyLoanAcquisition, onDownload: (LibbyLoan) -> Unit, onPlay: (Book) -> Unit, onDownloads: () -> Unit) {
    val local = acquisition.book?.takeIf { it.hasAudio }
    when {
        local != null -> Button(onClick = { onPlay(local) }, modifier = Modifier.fillMaxWidth()) { Text("Play") }
        acquisition.transfer != null -> Button(onClick = onDownloads, modifier = Modifier.fillMaxWidth()) { Text("View download") }
        else -> Button(enabled = enabled, onClick = { onDownload(loan) }, modifier = Modifier.fillMaxWidth()) { Text("Download for offline") }
    }
}

/** Official loan controls stay scoped to the verified library and title, including duplicate cards. */
@Composable private fun LibbyOfficialLoanAction(loan: LibbyLoan, books: List<Book>) {
    val context = LocalContext.current
    val url = libbyDownloadRecoveryUrl(app.mybooks.downloads.LibbyReference.encode(loan.cardId, loan.id), books, loan.libraryKey) ?: return
    var failed by remember(url) { mutableStateOf(false) }
    TextButton(onClick = {
        failed = runCatching { context.startActivity(Intent(context, LibbyBrowserActivity::class.java).putExtra("url", url)) }.isFailure
    }) { Text("Manage in Libby") }
    if (failed) Text("Could not open this loan in Libby. Try again.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
