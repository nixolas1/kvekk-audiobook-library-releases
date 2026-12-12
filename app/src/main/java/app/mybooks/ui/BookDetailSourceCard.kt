package app.mybooks.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.libby.LibbyHold
import app.mybooks.sources.libby.LibbyLendingAction
import app.mybooks.sources.libby.LibbyLoan

/** Native providers keep their entitlement state machines while sharing the comparison footer. */
internal val LocalCompactSourceCard = staticCompositionLocalOf { false }
internal val LocalSourceCardPrice = staticCompositionLocalOf<String?> { null }

@Composable internal fun SourceCardFooter(price: String?, status: String? = null, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp, top = 4.dp, bottom = 4.dp)) {
            price?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
            status?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
        }
        actions()
    }
}

internal fun detailSourceCardTag(sourceId: String, cardTagSuffix: String = ""): String =
    "detail-source-card-$sourceId$cardTagSuffix"

internal fun detailLoanStatusLabel(offer: CatalogBook): String =
    if (isLibbySourceId(offer.sourceId)) {
        offer.availabilityLabel?.substringAfter(" · ", "")?.takeIf(String::isNotBlank)?.let { "In your loans · $it" }
            ?: "In your loans"
    } else {
        "In your loans"
    }

/** Provider comparison and actions, independent of account/search loading for rendering fixtures. */
@Composable internal fun BookDetailSourceCard(
    offer: CatalogBook, displayed: CatalogBook, sourceName: String,
    isOwned: Boolean, signedIn: Boolean, landingPage: String?, acquisitionLabel: String,
    onMoreResults: () -> Unit, onNarrator: (String) -> Unit,
    onCheckLibrary: () -> Unit, onSignIn: () -> Unit, onAcquire: () -> Unit, onOpenSource: () -> Unit,
    downloadAction: (@Composable () -> Unit)? = null,
    suppressAcquisition: Boolean = false,
    providerInformationOnly: Boolean = false,
    libraryAbsenceConfirmed: Boolean = false,
    libraryCheckUnavailable: Boolean = false,
    releasePending: Boolean = detailReleaseIsFuture(offer.releaseDate),
    editions: List<CatalogBook> = emptyList(), onSelectEdition: (CatalogBook) -> Unit = {},
    matchingLoanCount: Int = 0, onManageLoan: () -> Unit = {},
    cardTagSuffix: String = "",
    trustedLibby: Boolean = false, libbyConnected: Boolean = false, libbyLoans: List<LibbyLoan> = emptyList(), libbyHolds: List<LibbyHold> = emptyList(),
    lending: LibbyLending? = null, onAcquireOffer: ((CatalogBook) -> Unit)? = null,
    onOpenLibby: (CatalogBook) -> Unit = {}, onConnect: (CatalogBook) -> Unit = {},
) {
    val isAudible = offer.sourceId in setOf("audible", "audible.owned")
    val downloadable = isOwned && !releasePending
    val libraryEditions = editions.ifEmpty { listOf(offer) }
    val isLibby = trustedLibby
    val facts = detailOfferFacts(offer, displayed).filterNot { it == offer.priceLabel || it == offer.availabilityLabel ||
        (isLibby && libraryEditions.map(::reportedQuality).distinct().size > 1 && it == reportedQuality(offer)) }
    val release = detailOfferRelease(offer, displayed).takeUnless { isLibby && libraryEditions.map { it.releaseDate }.distinct().size > 1 }
    val language = detailOfferLanguage(offer).takeUnless { isLibby && libraryEditions.map { it.language }.distinct().size > 1 }
    val libraryStatus = audibleLibraryStatus(isOwned, signedIn, libraryAbsenceConfirmed, libraryCheckUnavailable)
    var more by remember(offer.sourceId, offer.id) { mutableStateOf(false) }
    var details by remember(offer.sourceId, offer.id) { mutableStateOf(false) }
    Surface(modifier = Modifier.testTag(detailSourceCardTag(offer.sourceId, cardTagSuffix)), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SourceLogo(offer.sourceId)
                Spacer(Modifier.width(8.dp))
                Text(sourceName, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                if (editions.size > 1 && !isLibbySourceId(offer.sourceId)) {
                    var choosing by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { choosing = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text("${editions.size} editions", style = MaterialTheme.typography.labelMedium)
                            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                        }
                        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                            editions.forEach { edition -> DropdownMenuItem(text = {
                                Column {
                                    if (edition.sourceId == "soulseek") {
                                        Text(edition.availabilityLabel?.takeIf(String::isNotBlank) ?: edition.title)
                                        val secondary = listOfNotNull(
                                            formatBytes(edition.sizeBytes),
                                            formatLength(edition.durationMs),
                                            edition.title.takeIf { it.isNotBlank() && it != edition.availabilityLabel },
                                        ).joinToString(" · ")
                                        if (secondary.isNotBlank()) Text(secondary, style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        Text(edition.narrator?.takeIf(String::isNotBlank) ?: edition.title)
                                        Text(listOfNotNull(formatLength(edition.durationMs), formatReleaseDate(edition.releaseDate), edition.language).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }, onClick = { choosing = false; onSelectEdition(edition) }) }
                        }
                    }
                }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, "More $sourceName options") }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(text = { Text("More $sourceName results") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            onClick = { more = false; onMoreResults() })
                        if (release != null || language != null) DropdownMenuItem(text = { Text("Recording details") },
                            onClick = { more = false; details = true })
                        if (landingPage != null) DropdownMenuItem(text = { Text("Open in $sourceName") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) }, onClick = { more = false; onOpenSource() })
                    }
                }
            }
            val narrator = if (isLibbySourceId(offer.sourceId)) libbySharedNarrator(editions.ifEmpty { listOf(offer) }) else offer.narrator?.takeIf(String::isNotBlank)
            if (narrator != null) Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onNarrator(narrator) },
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                if (facts.isNotEmpty()) Text(facts.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(narrator, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            } else if (facts.isNotEmpty()) Text(facts.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
            val providerFooter = downloadAction != null && !isAudible && (!suppressAcquisition || providerInformationOnly) && matchingLoanCount <= 1
            if (trustedLibby) {
                // One card per edition: the shared recording facts stay above, each library gets its own row and action.
                LibbyOfferRows(group = editions.ifEmpty { listOf(offer) }, sourceName = sourceName, connected = libbyConnected, loans = libbyLoans, holds = libbyHolds,
                    lending = lending, suppressAcquisition = suppressAcquisition, onAcquire = onAcquire, onAcquireOffer = onAcquireOffer,
                    onManageLoan = onManageLoan, onOpenLibby = onOpenLibby, onConnect = onConnect,
                    rowTagPrefix = detailSourceCardTag(offer.sourceId, cardTagSuffix))
            } else if (providerFooter) {
                CompositionLocalProvider(LocalCompactSourceCard provides true, LocalSourceCardPrice provides offer.priceLabel) { downloadAction?.invoke() }
            } else {
                SourceCardFooter(offer.priceLabel, when {
                    matchingLoanCount > 0 -> detailLoanStatusLabel(offer)
                    isOwned -> "In your library"
                    isAudible && libraryStatus == AudibleLibraryStatus.Absent -> "Not in Audible library"
                    isAudible && libraryStatus == AudibleLibraryStatus.SignedOut -> "Not connected"
                    else -> offer.availabilityLabel?.takeUnless { it.startsWith("Check ", true) }
                }) {
                    if (isAudible && !isOwned) TextButton(onClick = if (signedIn) onCheckLibrary else onSignIn) {
                        Text("Check library", style = MaterialTheme.typography.labelMedium)
                    }
                    if (matchingLoanCount > 0) TextButton(onClick = onManageLoan) {
                        Text(if (matchingLoanCount == 1) "Manage loan" else "Manage loans", style = MaterialTheme.typography.labelMedium)
                    }
                    if (!suppressAcquisition && matchingLoanCount <= 1 && !(isAudible && downloadable && downloadAction != null) && !(isAudible && isOwned && releasePending)) {
                        FilledTonalButton(onClick = if (isAudible && !isOwned) onOpenSource else onAcquire,
                            enabled = !isAudible || isOwned || landingPage != null) {
                            val label = when {
                                isAudible && !isOwned -> "Buy"
                                matchingLoanCount == 1 || acquisitionLabel == "Download from $sourceName" -> "Download"
                                else -> acquisitionLabel
                            }
                            SourceOfferActionLabel(label)
                        }
                    }
                }
                if (!suppressAcquisition && isAudible && downloadable) downloadAction?.invoke()
            }
            if (isAudible && libraryStatus in setOf(AudibleLibraryStatus.Unavailable, AudibleLibraryStatus.Unknown)) {
                Text(if (libraryStatus == AudibleLibraryStatus.Unavailable) "Audible library unavailable. Check library to retry." else "Audible library status unknown.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (isAudible && isOwned && releasePending) Text("Available when released", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
    if (details) AlertDialog(onDismissRequest = { details = false }, title = { Text("Recording details") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            release?.let { Text("${releaseDateLabel(offer.releaseDate)} $it") }
            language?.let { Text(it) }
        }
    }, confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } })
}

/** Libraries as rows with their own status and action; options are resolved on tap, never while this renders. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun LibbyOfferRows(
    group: List<CatalogBook>, sourceName: String, connected: Boolean, loans: List<LibbyLoan>, holds: List<LibbyHold>,
    lending: LibbyLending?, suppressAcquisition: Boolean, onAcquire: () -> Unit, onAcquireOffer: ((CatalogBook) -> Unit)?,
    onManageLoan: () -> Unit, onOpenLibby: (CatalogBook) -> Unit, onConnect: (CatalogBook) -> Unit, rowTagPrefix: String,
) {
    val steps = lending?.steps?.collectAsStateWithLifecycle()?.value.orEmpty()
    val busy = steps.values.any { it is LibbyLendingStep.Checking || it is LibbyLendingStep.Placing }
    val choosing = group.firstNotNullOfOrNull { row -> libbyTitleScope(row)?.let { scope ->
        (steps[lending?.key(scope.first, scope.second)] as? LibbyLendingStep.ChooseCard)?.let { scope to it }
    } }
    Column(Modifier.fillMaxWidth()) {
        group.forEachIndexed { index, rowOffer ->
            if (index > 0) HorizontalDivider(Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.outlineVariant)
            val rowScope = libbyTitleScope(rowOffer)
            val rowStep = rowScope?.let { steps[lending?.key(it.first, it.second)] } ?: LibbyLendingStep.Idle
            LibbyOfferRow(rowOffer, rowStep, libbyVaryingRowFacts(rowOffer, group), sourceName, connected, loans, holds, lending, busy, suppressAcquisition, onAcquire, onAcquireOffer,
                onManageLoan, onOpenLibby, onConnect, Modifier.testTag("$rowTagPrefix:row:${rowOffer.id}"))
        }
    }
    choosing?.let { (scope, state) ->
        ModalBottomSheet(onDismissRequest = { lending?.clear(scope.first, scope.second) }) {
            Text("Choose a library card", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleMedium)
            state.options.forEach { option ->
                TextButton(onClick = { lending?.submit(option) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp)) { Text(listOfNotNull(option.confirmedTitle, option.confirmedLibrary, option.cardLabel, if (option.action == LibbyLendingAction.HOLD) "Place hold" else "Borrow and download").joinToString(" · ")) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable private fun LibbyOfferRow(
    rowOffer: CatalogBook, step: LibbyLendingStep, rowFacts: List<String>, sourceName: String, connected: Boolean, loans: List<LibbyLoan>, holds: List<LibbyHold>,
    lending: LibbyLending?, busy: Boolean, suppressAcquisition: Boolean, onAcquire: () -> Unit, onAcquireOffer: ((CatalogBook) -> Unit)?,
    onManageLoan: () -> Unit, onOpenLibby: (CatalogBook) -> Unit, onConnect: (CatalogBook) -> Unit, modifier: Modifier = Modifier,
) {
    val scope = libbyTitleScope(rowOffer)
    val rowLoans = loans.filter { libbyLoanMatches(rowOffer, it) }
    val hold = scope?.let { (key, id) -> holds.firstOrNull { it.titleId == id && libbyLibraryMatches(key, it.libraryKey, it.libraryKeys) } }
    val libraryName = libbyOfferLibraryName(rowOffer) ?: sourceName
    val blocked = step as? LibbyLendingStep.Blocked
    val rejected = step as? LibbyLendingStep.Rejected
    val placed = step as? LibbyLendingStep.Placed
    val acquire: () -> Unit = { if (onAcquireOffer != null) onAcquireOffer.invoke(rowOffer) else onAcquire() }
    val start: () -> Unit = { if (scope != null && lending != null) lending.start(scope.first, scope.second, libraryName, if (libbyOfferAvailability(rowOffer) == "Available now") LibbyLendingAction.BORROW else LibbyLendingAction.HOLD) else acquire() }
    val openInLibby: () -> Unit = { onOpenLibby(rowOffer) }
    val recovery = blocked != null || rejected != null
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 8.dp, bottom = 8.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(libraryName, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                if (rowFacts.isNotEmpty()) Text(rowFacts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val status = when (step) {
                    is LibbyLendingStep.Blocked -> step.reason
                    is LibbyLendingStep.Placed -> if (step.action == LibbyLendingAction.HOLD && hold == null) "Hold placed" else libbyRowStatus(rowOffer, rowLoans, hold)
                    else -> libbyRowStatus(rowOffer, rowLoans, hold)
                } ?: if (connected) "Check in Libby" else "Connect to check availability"
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (rowLoans.isEmpty() && hold == null && placed?.action != LibbyLendingAction.HOLD) {
                    libbyQueueSummary(rowOffer)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                rejected?.let { Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            if (!recovery) when {
                step is LibbyLendingStep.Checking || step is LibbyLendingStep.Placing -> FilledTonalButton(onClick = {}, enabled = false, modifier = Modifier.heightIn(min = 48.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(when (val placing = step as? LibbyLendingStep.Placing) {
                        null -> "Checking…"
                        else -> if (placing.action == LibbyLendingAction.HOLD) "Placing hold…" else "Borrowing…"
                    })
                }
                rowLoans.size > 1 -> TextButton(onClick = onManageLoan) { Text("Manage loans") }
                rowLoans.isNotEmpty() -> if (!suppressAcquisition) FilledTonalButton(onClick = acquire, modifier = Modifier.heightIn(min = 48.dp)) { SourceOfferActionLabel("Download") }
                hold != null || placed?.action == LibbyLendingAction.HOLD -> TextButton(onClick = openInLibby) { Text("Open in Libby") }
                !connected -> FilledTonalButton(onClick = { onConnect(rowOffer) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Connect") }
                libbyOfferAvailability(rowOffer) == null -> TextButton(onClick = openInLibby) { Text("Check in Libby") }
                else -> FilledTonalButton(onClick = start, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    SourceOfferActionLabel(if (libbyOfferAvailability(rowOffer) == "Available now") "Borrow" else "Place hold")
                }
            }
        }
        if (recovery) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (blocked?.connect == true) FilledTonalButton(onClick = { onConnect(rowOffer) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Connect") }
            if (rejected != null) TextButton(onClick = { scope?.let { lending?.clear(it.first, it.second) }; start() }, enabled = !busy) { Text("Try again") }
            TextButton(onClick = openInLibby) { Text("Open in Libby") }
        }
    }
}

/** Decorative icons reinforce the action while its text remains the accessible label. */
@Composable internal fun RowScope.SourceOfferActionLabel(label: String) {
    val icon = when {
        label == "Buy" -> Icons.AutoMirrored.Rounded.OpenInNew
        label == "Place hold" || label == "Borrow" || label == "Borrow or download" -> Icons.Rounded.LibraryBooks
        label.startsWith("Download", ignoreCase = true) -> Icons.Rounded.Download
        else -> null
    }
    if (icon != null) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
    }
    Text(label)
}
