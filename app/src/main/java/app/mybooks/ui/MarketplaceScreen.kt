@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.sources.OFFICIAL_CATALOG_BASE
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.UrlPolicy
import app.mybooks.sources.bundledPackageAssetPath
import app.mybooks.sources.marketplace.*
import app.mybooks.support.SupportLinks
import kotlinx.coroutines.*

private const val OFFICIAL_BASE = OFFICIAL_CATALOG_BASE
private const val OFFICIAL_REPO = SupportLinks.SOURCES_URL
private const val SEARCH_THRESHOLD = 8

/**
 * Official = the catalog maintained with Kvekk and bundled offline; it is not a statement about any provider.
 * Community = catalogs the user added. Browsing never executes or installs anything: Install/Review always opens the
 * root's manifest preview, which checks the package checksum and shows permissions.
 */
@Composable
fun MarketplaceScreen(
    installed: List<SourceInfo>, onInstall: (json: String, origin: String) -> Unit, onDismiss: () -> Unit,
    initialUrl: String? = null, onInitialUrlConsumed: () -> Unit = {}, onImport: () -> Unit = {},
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val prefs = remember { context.getSharedPreferences("source-marketplace", 0) }
    val service = remember { Marketplace() }
    val scope = rememberCoroutineScope()
    var urls by remember { mutableStateOf(prefs.getStringSet("catalogs", emptySet()).orEmpty().sorted()) }
    var community by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var catalog by remember { mutableStateOf<MarketplaceCatalog?>(null) }
    var filter by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf<String?>(null) }
    var addOpen by rememberSaveable { mutableStateOf(false) }
    var addInput by rememberSaveable { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    val source = if (community) selected else null

    // A deep link only opens the add dialog prefilled; the user must press Preview before anything is fetched.
    LaunchedEffect(initialUrl) {
        val link = initialUrl ?: return@LaunchedEffect
        addInput = link
        addError = (InstallLink.resolve(link) as? InstallLinkResult.Invalid)?.reason
        addOpen = true
        onInitialUrlConsumed()
    }
    LaunchedEffect(community, selected, refresh) {
        loading = true; error = null; catalog = null; filter = ""
        try {
            if (!community) catalog = withContext(Dispatchers.IO) {
                Marketplace.parse(context.assets.open("marketplace.json").bufferedReader().use { it.readText() }, OFFICIAL_BASE)
            } else selected?.let { url -> catalog = withContext(Dispatchers.IO) { service.catalog(url) } }
        } catch (e: Exception) { if (e is CancellationException) throw e; error = "Could not load this catalog. Check its public URL and try again." }
        finally { loading = false }
    }
    fun forget(url: String) {
        urls = urls - url; prefs.edit().putStringSet("catalogs", urls.toSet()).apply(); if (selected == url) selected = null
    }
    fun submit() {
        val link = InstallLink.resolve(addInput)
        if (link !is InstallLinkResult.Valid) { addError = (link as InstallLinkResult.Invalid).reason; return }
        scope.launch {
            adding = true; addError = null
            try {
                val url = Marketplace.catalogUrl(link.url)
                if (url == OFFICIAL_BASE) {
                    community = false; selected = null; addOpen = false; addInput = ""; refresh++
                    return@launch
                }
                if (url.substringBefore('?').endsWith(".source.json")) {
                    val host = UrlPolicy.requireHttps(url, "plugin URL").host
                    val fetched = withContext(Dispatchers.IO) { app.mybooks.sources.OkHttpFetcher(maxBytes = 65_536).get(url, setOf(host)) }
                    check(fetched.status in 200..299) { "Could not fetch plugin." }
                    addOpen = false; addInput = ""
                    onInstall(fetched.body, app.mybooks.sources.SourceStore.linkOrigin(url))
                } else {
                    withContext(Dispatchers.IO) { service.catalog(url) }
                    urls = (urls + url).distinct(); prefs.edit().putStringSet("catalogs", urls.toSet()).apply()
                    community = true; selected = url; refresh++
                    addOpen = false; addInput = ""
                }
            } catch (e: Exception) { if (e is CancellationException) throw e; addError = "Could not read this URL. Use a public GitHub repository, catalog JSON, or plugin file." }
            finally { adding = false }
        }
    }
    fun review(entry: MarketplaceEntry) {
        val bundled = !community
        scope.launch {
            installing = entry.id; error = null
            try {
                val json = withContext(Dispatchers.IO) {
                    if (bundled) {
                        val path = bundledPackageAssetPath(entry.packageUrl)
                        context.assets.open(path).bufferedReader().use { it.readText() }.also { Marketplace.verify(it, entry) }
                    } else service.packageJson(entry)
                }
                onInstall(json, if (bundled) app.mybooks.sources.SourceStore.ORIGIN_BUNDLED else app.mybooks.sources.SourceStore.catalogOrigin(entry.packageUrl))
            } catch (e: Exception) { if (e is CancellationException) throw e; error = "Could not load this plugin. Refresh the catalog and try again." }
            finally { installing = null }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().fillMaxHeight(.94f)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_source_marketplace_e62488), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) filter = "" }) { Icon(Icons.Rounded.Search, "Search sources in this catalog") }
                IconButton(onClick = { addError = null; addOpen = true }) { Icon(Icons.Rounded.Link, "Add GitHub or JSON catalog") }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close") }
            }
            TabRow(if (community) 1 else 0) {
                Tab(!community, { community = false }, text = { Text(stringResource(R.string.ui_official_c409c6)) })
                Tab(community, { community = true }, text = { Text(stringResource(R.string.ui_community_bb501d)) })
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!community) item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_maintained_with_my_audiobooks_included_with_t_193e68), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { uriHandler.openUri(OFFICIAL_REPO) }) { Text(stringResource(R.string.ui_github_f911e4), style = MaterialTheme.typography.labelMedium) }
                    }
                } else {
                    if (urls.isEmpty()) item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.ui_no_community_catalogs_added_da2974), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.ui_catalogs_you_add_from_github_or_a_json_url_ap_1bec63), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { addError = null; addOpen = true }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.ui_add_catalog_72f6ca)) }
                        }
                    } else items(urls, key = { it }) { url ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { selected = url }, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                                Icon(if (selected == url) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(url.removePrefix("https://"), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            }
                            TextButton(onClick = { forget(url) }) { Text(stringResource(R.string.ui_remove_c3812f)) }
                        }
                    }
                }
                val c = catalog
                if (searchOpen || (c != null && c.entries.size >= SEARCH_THRESHOLD)) item {
                    OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.ui_search_sources_in_this_catalog_178ef5)) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = { if (filter.isNotEmpty()) IconButton(onClick = { filter = "" }) { Icon(Icons.Rounded.Clear, "Clear search") } })
                }
                if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                if (c != null) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${c.name} · ${c.entries.size} sources", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (community) TextButton(onClick = { refresh++ }, enabled = !loading) { Text(stringResource(R.string.ui_refresh_0e9161)) }
                        }
                    }
                    items(c.entries.filter { filter.isBlank() || (it.name + " " + it.description + " " + it.kind + " " + it.tags.joinToString()).contains(filter, ignoreCase = true) }, key = { it.id }) { entry ->
                        val present = installed.any { it.id == entry.id }
                        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(entry.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Text(entry.kind.ifBlank { "Source" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                            if (entry.description.isNotBlank()) Text(entry.description, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (community) "Community catalog" else "Maintained with Kvekk") + " · v${entry.version}" +
                                    (if (entry.tags.isNotEmpty()) " · " + entry.tags.take(3).joinToString(", ") else ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (present) {
                                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                    Text(stringResource(R.string.ui_installed_f8b32f), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                    OutlinedButton(enabled = installing == null, onClick = { review(entry) }) { Text(if (installing == entry.id) "Loading…" else "Review") }
                                } else {
                                    Spacer(Modifier.weight(1f))
                                    Button(enabled = installing == null, onClick = { review(entry) }) { Text(if (installing == entry.id) "Loading…" else "Install") }
                                }
                            }
                        } }
                    }
                } else if (community && urls.isNotEmpty() && selected == null) item {
                    Text(stringResource(R.string.ui_choose_a_catalog_to_browse_its_sources_c1ca37), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    if (addOpen) AlertDialog(
        onDismissRequest = { if (!adding) addOpen = false },
        title = { Text(stringResource(R.string.ui_add_github_or_json_catalog_5950fa)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(addInput, { addInput = it; addError = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ui_public_https_url_f57955)) },
                isError = addError != null, supportingText = { Text(addError ?: "A GitHub repository, a catalog JSON, or a .source.json plugin file") })
            Text(stringResource(R.string.ui_adding_only_previews_it_nothing_installs_unti_301f97), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { addOpen = false; onImport() }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.ui_import_json_file_instead_0418ae)) }
        } },
        confirmButton = { Button(enabled = addInput.isNotBlank() && !adding, onClick = { submit() }) { Text(if (adding) "Checking…" else "Preview") } },
        dismissButton = { TextButton(enabled = !adding, onClick = { addOpen = false }) { Text(stringResource(R.string.ui_cancel_19766e)) } },
    )
}
