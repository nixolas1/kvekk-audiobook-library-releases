@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import app.mybooks.sources.SourceAccount
import app.mybooks.sources.SourceInfo
import app.mybooks.support.SupportLinks
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation

internal enum class SourcesLayout(val label: String) { DIRECTORY("Rows"), CARDS("Cards"), GROUPED("Groups") }

/** One presentation for native adapters and installed plugins; each keeps its own account workflow. */
@Composable internal fun SourcesScreen(sources: List<SourceInfo>, accounts: List<SourceAccount>,
    onImportFolder: () -> Unit = {}, preferredOrder: List<String> = emptyList(),
    onUpdateSourceOrder: (List<String>) -> Unit = {}, onResetSourceOrder: () -> Unit = {},
    enabledSources: Set<String> = sources.map { it.id }.toSet(), onEnabled: (String, Boolean) -> Unit = { _, _ -> },
    nativeUi: Map<String, NativeSourceUi>, sourceKinds: Map<String, String>, onManage: (String) -> Unit,
    canChooseLibbyLibrary: Boolean, onChooseLibbyLibrary: () -> Unit, onLibbyLoans: () -> Unit = {}, libbyConnected: Boolean = false, libbyNeedsReconnect: Boolean = false, onSignIn: (String) -> Unit,
    onSignOut: (String) -> Unit, onSyncAudible: () -> Unit, publicLibrarySources: Set<String>,
    onPublicLibrary: (String) -> Unit, onMarketplace: () -> Unit, onInstall: () -> Unit, onRemove: (String) -> Unit,
    libbyCardCount: Int = 0, libbyLibraryCount: Int = 1,
    libbyDownloadMethod: app.mybooks.downloads.LibbyDownloadMethod = app.mybooks.downloads.LibbyDownloadMethod.NATIVE,
    onLibbyDownloadMethod: (app.mybooks.downloads.LibbyDownloadMethod) -> Unit = {},
    libbySingleM4b: Boolean = false, onLibbySingleM4b: (Boolean) -> Unit = {}) {
    val presentations = sources.associate { source -> source.id to
        key(source.id) { nativeUi[source.id]?.card() ?: legacySourcePresentation(source, sourceKinds[source.id]) } }
    var reordering by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = reordering) { reordering = false }
    if (reordering) {
        SourceOrderScreen(sources, preferredOrder, onUpdateSourceOrder, onResetSourceOrder, onDone = { reordering = false })
        return
    }
    var layout by rememberSaveable { mutableStateOf(SourcesLayout.DIRECTORY) }
    val displayEntries = orderSourcesForDisplay(
        sources = sources,
        preferredOrder = preferredOrder,
        sourceKinds = sourceKinds,
        layout = layout,
        accounts = accounts,
        managedSourceIds = presentations.filterValues { it.managementLabel != null }.keys,
        sortRanks = presentations.mapValues { it.value.sortRank },
    )
    val uriHandler = LocalUriHandler.current
    var requestLinkFailed by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Your sources", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            IconButton(onClick = { reordering = true }) { Icon(Icons.Rounded.SwapVert, "Reorder sources") }
        } }
        item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onMarketplace, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Explore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Marketplace")
            }
            TextButton(onClick = onImportFolder, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Import folder")
            }
        } }
        item { Text("Discovery switches keep your saved library intact.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (app.mybooks.BuildConfig.DEBUG) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SourcesLayout.entries.forEach { option ->
                    FilterChip(selected = layout == option, onClick = { layout = option }, label = { Text(option.label) })
                }
            }
        }
        val helpers = displayEntries.filter { it.metadata }.map { it.source }
        displayEntries.forEachIndexed { index, entry ->
            val source = entry.source
            if (entry.sectionHeading != null) item("source-heading-${source.id}") {
                Text(entry.sectionHeading, Modifier.padding(top = if (index == 0) 0.dp else 12.dp),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (source.id == "org.openlibrary.metadata" || (helpers.none { it.id == "org.openlibrary.metadata" } && source == helpers.firstOrNull()))
                item("librarything-connection") { LibraryThingConnectionCard() }
            item(source.id) {
            val account = accounts.firstOrNull { it.sourceId == source.id }
            val presentation = presentations.getValue(source.id)
            val managed = presentation.managementLabel != null
            val libraryChoice = source.id == "no.deichman.libby" && canChooseLibbyLibrary
            val publicImport = source.id in publicLibrarySources
            val libbyStatus = if (source.id == "no.deichman.libby" && libbyConnected) {
                if (libbyCardCount > 0) {
                    "$libbyCardCount ${if (libbyCardCount == 1) "card" else "cards"} · $libbyLibraryCount ${if (libbyLibraryCount == 1) "library" else "libraries"}"
                } else {
                    "Connected"
                }
            } else null
            val status = when {
                source.id == "goodreads" -> "Ratings and public shelves"
                source.id == "no.deichman.libby" && libbyNeedsReconnect -> "Reconnect your Libby account"
                libbyStatus != null -> libbyStatus
                managed -> presentation.status.orEmpty()
                account?.signedIn == true -> "Signed in"
                presentation.status != null -> presentation.status
                else -> ""
            }
            if (entry.groupHeading != null) {
                Text(entry.groupHeading, Modifier.padding(top = 12.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            CompactSourceCard(source, presentation, status, layout, source.id in enabledSources,
                quickAction = if (source.id !in enabledSources) null else when {
                    libraryChoice && !libbyConnected -> ({ onLibbyLoans() })
                    publicImport -> ({ onPublicLibrary(source.id) })
                    source.id == "audible" && account?.signedIn != true -> ({ onSignIn(source.id) })
                    else -> null
                },
                quickLabel = when { libraryChoice -> "Connect to listen"; publicImport -> "Import shelves"; else -> "Sign in" },
                onEnabled = { onEnabled(source.id, it) },
                primaryActions = { close ->
                    when {
                        libraryChoice -> Button(onClick = { close(); onLibbyLoans() }, modifier = Modifier.fillMaxWidth()) { Text(if (libbyConnected) "Manage connection" else "Connect to listen") }
                        managed -> Button(onClick = { close(); onManage(source.id) }, modifier = Modifier.fillMaxWidth()) {
                            Text(presentation.managementLabel.orEmpty())
                        }
                        account?.signedIn == true && source.id == "audible" -> Button(onClick = { close(); onSyncAudible() }, modifier = Modifier.fillMaxWidth()) { Text("Sync my library") }
                        publicImport -> Button(onClick = { close(); onPublicLibrary(source.id) }, modifier = Modifier.fillMaxWidth()) { Text("Import public shelves") }
                        account?.signedIn == true -> OutlinedButton(onClick = { close(); onSignOut(source.id) }, modifier = Modifier.fillMaxWidth()) { Text("Sign out") }
                        account != null -> Button(onClick = { close(); if (account.signedIn) onSignOut(source.id) else onSignIn(source.id) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (account.signedIn) "Sign out" else "Sign in")
                        }
                    }
                }, extraActions = { close ->
                    if (account?.signedIn == true && source.id == "audible") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { close(); onSignIn(source.id) }) { Text("Reconnect") }
                        }
                    }
                    if (source.id == "no.deichman.libby") {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            LibbyDownloadMethodOption(libbyDownloadMethod, onLibbyDownloadMethod)
                            HorizontalDivider()
                            LibbyDownloadOption(libbySingleM4b, onLibbySingleM4b)
                        }
                    }
                    if (libraryChoice) TextButton(onClick = { close(); onChooseLibbyLibrary() }) { Text(if (libbyLibraryCount > 1) "Manage libraries" else "Change library") }
                    if (account?.signedIn == true && (source.id == "audible" || publicImport)) TextButton(onClick = { close(); onSignOut(source.id) }) { Text("Sign out") }
                    if (!source.builtIn) TextButton(onClick = { close(); onRemove(source.id) }, modifier = Modifier.semantics { contentDescription = "Remove ${source.name}" }) {
                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Remove source")
                    }
                })

            }
        }
        if (helpers.isEmpty()) {
            item("metadata-heading") { Text("Metadata & recommendations", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item("librarything-connection") { LibraryThingConnectionCard() }
        }
        item { TextButton(onClick = onInstall) {
            Icon(Icons.Rounded.AddLink, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Import source JSON")
        } }
        item { Text("Manage torrent downloads in Profile → Downloads.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        item("request-source") {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Missing a source?", style = MaterialTheme.typography.titleSmall)
                Text("See or add requests on GitHub.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { requestLinkFailed = !runCatching { uriHandler.openUri(SupportLinks.SOURCE_REQUESTS_URL) }.isSuccess },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Request a source on GitHub" }) {
                    Icon(Icons.Rounded.AddLink, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Request a source")
                }
                if (requestLinkFailed) Text("Couldn't open a browser. Visit ${SupportLinks.PUBLIC_SUPPORT_URL}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

private val SOURCE_GROUP_ORDER = listOf("Audiobook sources", "Your accounts", "Public catalogs", "Installed add-ons")

internal data class SourceDisplayEntry(
    val source: SourceInfo,
    val metadata: Boolean,
    val sectionHeading: String?,
    val groupHeading: String?,
)

internal fun orderSourcesForDisplay(
    sources: List<SourceInfo>,
    preferredOrder: List<String>,
    sourceKinds: Map<String, String> = emptyMap(),
    layout: SourcesLayout = SourcesLayout.DIRECTORY,
    accounts: List<SourceAccount> = emptyList(),
    managedSourceIds: Set<String> = emptySet(),
    sortRanks: Map<String, Int> = emptyMap(),
): List<SourceDisplayEntry> {
    val ordered = sources.sortedWith(
        compareBy<SourceInfo> { isMetadataHelper(it, sourceKinds[it.id]) }
            .thenBy { source ->
                if (layout == SourcesLayout.GROUPED && !isMetadataHelper(source, sourceKinds[source.id])) {
                    SOURCE_GROUP_ORDER.indexOf(sourceGroup(source, accounts, source.id in managedSourceIds))
                } else {
                    0
                }
            }
            .thenBy { app.mybooks.data.sourceOrderRank(it.id, preferredOrder) }
            .thenBy { sortRanks[it.id] ?: 1 }
    )
    var previousMetadata: Boolean? = null
    var previousGroup: String? = null
    return ordered.map { source ->
        val metadata = isMetadataHelper(source, sourceKinds[source.id])
        val sectionHeading = if (previousMetadata == null || metadata != previousMetadata) {
            if (metadata) "Metadata & recommendations" else "Audiobook sources"
        } else {
            null
        }
        val group = if (layout == SourcesLayout.GROUPED && !metadata) {
            sourceGroup(source, accounts, source.id in managedSourceIds)
        } else {
            null
        }
        val groupHeading = if (group != null && group != "Audiobook sources" && group != previousGroup) {
            group
        } else {
            null
        }
        previousMetadata = metadata
        previousGroup = group
        SourceDisplayEntry(source, metadata, sectionHeading, groupHeading)
    }
}

internal fun isMetadataHelper(source: SourceInfo, kind: String?): Boolean =
    source.id in setOf("goodreads", "org.openlibrary.metadata", "audiobookdb") ||
        kind?.contains("metadata", ignoreCase = true) == true

internal fun sourceDisplayPriority(id: String): Int = app.mybooks.data.sourceOrderRank(id, emptyList())

private fun sourceGroup(source: SourceInfo, accounts: List<SourceAccount>, managed: Boolean): String = when {
    sourceDisplayPriority(source.id) != Int.MAX_VALUE -> "Audiobook sources"
    managed || accounts.any { it.sourceId == source.id } -> "Your accounts"
    !source.builtIn -> "Installed add-ons"
    else -> "Public catalogs"
}

@Composable private fun CompactSourceCard(source: SourceInfo, presentation: SourceCardPresentation, status: String,
    layout: SourcesLayout, enabled: Boolean, quickAction: (() -> Unit)? = null, quickLabel: String = "", onEnabled: (Boolean) -> Unit,
    primaryActions: @Composable (() -> Unit) -> Unit, extraActions: @Composable (() -> Unit) -> Unit) {
    var details by rememberSaveable(source.id) { mutableStateOf(false) }
    var expanded by rememberSaveable(source.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val card = layout == SourcesLayout.CARDS
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column {
            Row(Modifier.fillMaxWidth().clickable {
                if (layout == SourcesLayout.GROUPED) expanded = !expanded else details = true
            }.padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceIdentity(source, presentation, Modifier.size(if (card) 28.dp else 24.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(source.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (source.id == "no.deichman.libby") Surface(shape = RoundedCornerShape(6.dp), color = colors.secondaryContainer) {
                            Text("Beta", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSecondaryContainer)
                        }
                    }
                    Text(if (status.isNotBlank()) status else presentation.kind,
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (layout == SourcesLayout.GROUPED) Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if (expanded) "Hide ${source.name} settings" else "Show ${source.name} settings")
                else {
                    Switch(checked = enabled, onCheckedChange = onEnabled,
                        modifier = Modifier.semantics { contentDescription = "Use ${source.name} for discovery" })
                    if (!card) Icon(Icons.Rounded.ChevronRight, "${source.name} details", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
            }
            if (!card && layout != SourcesLayout.GROUPED && quickAction != null) {
                Button(onClick = quickAction, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).semantics { contentDescription = "$quickLabel in ${source.name}" }) {
                    if (source.id in setOf("kobo", "downpour")) { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
                    Text(quickLabel)
                }
            }
            if (card) {
                Text(presentation.description, Modifier.padding(horizontal = 16.dp), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    primaryActions { details = false }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        extraActions { details = false }
                    }
                }
            }
            if (layout == SourcesLayout.GROUPED && expanded) {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(presentation.description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    DiscoveryToggle(source.name, enabled, onEnabled)
                    primaryActions { details = false }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { extraActions { details = false } }
                }
            }
        }
    }
    if (details) {
        SheetSystemBars()
        ModalBottomSheet(onDismissRequest = { details = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SourceIdentity(source, presentation, Modifier.size(32.dp))
                    Text(source.name, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                }
                Text(presentation.description, style = MaterialTheme.typography.bodyMedium)
                DiscoveryToggle(source.name, enabled, onEnabled)
                primaryActions { details = false }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { extraActions { details = false } }
            }
        }
    }
}

@Composable private fun DiscoveryToggle(name: String, enabled: Boolean, onEnabled: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Search & discovery", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = enabled, onCheckedChange = onEnabled,
            modifier = Modifier.semantics { contentDescription = "Use $name for discovery" })
    }
}

@Composable private fun SourceIdentity(source: SourceInfo, presentation: SourceCardPresentation, modifier: Modifier) {
    if (source.id in setOf("audible", "audible.owned", "no.deichman.libby", "hoopla", "goodreads", "org.archive.librivox", "org.openlibrary.metadata", "audiobookbay", "soulseek", "kobo", "downpour"))
        SourceLogo(source.id, modifier)
    else Icon(presentation.icon, null, modifier, tint = MaterialTheme.colorScheme.primary)
}

@Composable internal fun LibbyDownloadOption(singleM4b: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Save as a single M4B", style = MaterialTheme.typography.bodyLarge)
            Text("Joins audio parts after downloading, adding extra preparation time.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = singleM4b, onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = "Save as a single M4B" })
    }
}

@Composable internal fun LibbyDownloadMethodOption(method: app.mybooks.downloads.LibbyDownloadMethod,
    onChange: (app.mybooks.downloads.LibbyDownloadMethod) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Download method", style = MaterialTheme.typography.titleSmall)
        Text("Applies to new downloads. Queued downloads keep their method.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        app.mybooks.downloads.LibbyDownloadMethod.entries.forEach { choice ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = method == choice,
                role = androidx.compose.ui.semantics.Role.RadioButton, onClick = { onChange(choice) }),
                verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = method == choice, onClick = null)
                Column(Modifier.padding(start = 8.dp)) {
                    Text(choice.label)
                    Text(if (choice == app.mybooks.downloads.LibbyDownloadMethod.WEB) "Prepare in the Libby web player" else "Download directly in Kvekk",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
