@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import android.content.Intent
import app.mybooks.DistributionChannel
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import app.mybooks.data.Book
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.sources.SourceInfo

/** Optional setup; native provider dialogs remain owned by their existing integration. */
@Composable internal fun WelcomeScreen(app: AudiobookApp, replay: Boolean, onClose: (Boolean) -> Unit, onAudible: () -> Unit,
    activeBookId: String? = null, onPlayBook: (Book) -> Unit, onDownloadBook: (Book) -> Unit) {
    val saved by app.welcome.state.collectAsStateWithLifecycle()
    val settings by app.preferences.state.collectAsStateWithLifecycle()
    val sources by app.sources.sources.collectAsStateWithLifecycle()
    val accounts by app.sources.accounts.collectAsStateWithLifecycle()
    val library by app.sources.libbyLibrary.collectAsStateWithLifecycle()
    val libbyLibraries by app.sources.libbyLibraries.collectAsStateWithLifecycle()
    val serverState by app.audiobookshelf.state.collectAsStateWithLifecycle()
    var replayStep by rememberSaveable { mutableIntStateOf(0) }
    val initialStep = (if (replay) replayStep else saved.step).coerceIn(0, 3)
    val pager = rememberPagerState(initialPage = initialStep, pageCount = { 4 })
    val page = pager.settledPage
    var draft by rememberSaveable { mutableStateOf((if (replay) null else app.welcome.draft())?.toList() ?: sources.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }) }
    val currentDraft by rememberUpdatedState(draft)
    fun updateDraft(value: List<String>) { draft = value; if (!replay) app.welcome.saveDraft(value.toSet()) }
    var termsSource by rememberSaveable { mutableStateOf<String?>(null) }
    /** Opt-in sources show their one-time terms before they join the draft. */
    fun toggleSource(id: String, checked: Boolean) {
        if (checked && app.sources.needsSourceTerms(id)) termsSource = id
        else updateDraft(if (checked) (draft + id).distinct() else draft - id)
    }
    var serverSetup by rememberSaveable { mutableStateOf(false) }
    var libbyOpen by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val motion = rememberFrogMotionAllowed()
    fun navigate(target: Int) {
        if (pager.isScrollInProgress) return
        scope.launch {
            if (motion) pager.animateScrollToPage(target.coerceIn(0, 3), animationSpec = tween(280))
            else pager.scrollToPage(target.coerceIn(0, 3))
        }
    }
    LaunchedEffect(pager, replay) {
        var previous = initialStep
        snapshotFlow { pager.settledPage }.distinctUntilChanged().collect { settled ->
            if (settled != previous) {
                if (previous == 1 && settled > 1) app.sources.selectDiscoverySources(currentDraft.toSet())
                if (replay) replayStep = settled else app.welcome.step(settled)
                previous = settled
                error = null
            }
        }
    }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val folder = DocumentFile.fromTreeUri(context, uri)
            check(folder?.canWrite() == true) { "Choose a writable folder." }
            app.preferences.update(app.preferences.state.value.copy(folder = uri.toString(), folderName = folder.name ?: "Audiobooks"))
            error = null
        }.onFailure { error = it.message ?: "Could not open this folder. Choose it again." }
    }
    fun close(skipped: Boolean, discover: Boolean = false) { if (!replay) app.welcome.finish(skipped); onClose(discover) }
    Dialog(onDismissRequest = { close(true) }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false)) {
        SheetSystemBars()
        BackHandler {
            when { libbyOpen -> libbyOpen = false; serverSetup -> serverSetup = false; page > 0 -> navigate(page - 1); else -> close(true) }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (page > 0 || serverSetup) TextButton(onClick = { if (serverSetup) serverSetup = false else navigate(page - 1) }) { Text("Back") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { close(true) }) { Text(if (replay) "Close setup" else "Skip setup") }
                }
                if (serverSetup) {
                    WelcomeTitle("Audiobookshelf", modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                    Box(Modifier.weight(1f)) {
                        app.nativeSourceUi["audiobookshelf"]?.Management(PaddingValues(0.dp), activeBookId, onPlayBook, onDownloadBook)
                    }
                    Button(onClick = { serverSetup = false }, modifier = Modifier.fillMaxWidth().padding(24.dp)) { Text("Back to sources") }
                } else {
                    HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !libbyOpen) { index ->
                        val scroll = rememberScrollState()
                        if (index == 3) WelcomeReadyContent(Modifier.fillMaxSize(), scroll)
                        else Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(if (index == 2) 12.dp else 16.dp)) {
                            when (index) {
                                0 -> {
                                    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(painterResource(R.drawable.ic_kvekk), null, Modifier.size(132.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.height(12.dp))
                                        WelcomeTitle("Welcome to Kvekk", centered = true)
                                        Text("Audiobook Library", modifier = Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium,
                                            color = Muted, textAlign = TextAlign.Center)
                                    }
                                    WelcomeBenefit(Icons.Rounded.TravelExplore, "Your listening library", "Play your Libby loans, Audible purchases and local audiobooks in Kvekk.")
                                    WelcomeBenefit(Icons.Rounded.FolderOpen, "Everything on device", "Keep your books and progress on this phone. Connect services only when you want them.")
                                    WelcomeBenefit(Icons.Rounded.Headphones, "Modern and simple player", "Make it yours with playback speed, sleep timers and comfortable controls.")
                                    if (DistributionChannel.supportsInAppUpdates) ToggleRow("Show app updates", "Show new releases at the top of Profile.", settings.showUpdateNotice) {
                                        app.preferences.update(app.preferences.state.value.copy(showUpdateNotice = it))
                                    }
                                }
                                1 -> {
                                    WelcomeTitle("Choose your sources")
                                    Text("Bring your audiobook sources together. You can change these anytime.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("${draft.count { id -> sources.any { it.id == id } }} selected", style = MaterialTheme.typography.labelMedium, color = Muted)
                                        TextButton(onClick = { updateDraft(sources.filter { it.id in recommendedSources }.map { it.id }) }) { Text("Start with free sources") }
                                    }
                                    Text("Audiobooks", style = MaterialTheme.typography.titleMedium)
                                    primarySources.forEach { id ->
                                        sources.firstOrNull { it.id == id }?.let { source ->
                                            WelcomeProvider(source, source.id in draft, sourceRole(source.id),
                                                onChecked = { checked -> toggleSource(source.id, checked) },
                                                connectionLabel = when (id) {
                                                    "audible" -> if (accounts.any { it.sourceId == "audible" && it.signedIn }) "Audible connected" else "Connect Audible"
                                                    "audiobookshelf" -> if (serverState.connection?.connected == true) "Manage server" else "Connect server"
                                                    "no.deichman.libby" -> if (app.sources.supportsLibbyLibrarySelection()) "Change library" else null
                                                    else -> null
                                                }, onConnect = {
                                                    when (id) { "audible" -> onAudible(); "no.deichman.libby" -> libbyOpen = true; else -> serverSetup = true }
                                                }, libraryName = (if (libbyLibraries.size > 1) "${libbyLibraries.size} libraries" else libbyLibraries.firstOrNull()?.name ?: library.name).takeIf { id == "no.deichman.libby" })
                                        }
                                    }
                                    sources.filter { it.id !in primarySources && !isWelcomeMetadata(it.id) }.forEach { source ->
                                        WelcomeCompactSource(source, source.id in draft, sourceRole(source.id)) { checked -> toggleSource(source.id, checked) }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                        Text("Book details & ratings", style = MaterialTheme.typography.titleMedium)
                                        Text("Add details, covers and ratings. These sources do not provide audio.", style = MaterialTheme.typography.bodySmall, color = Muted)
                                        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                                                sources.filter { isWelcomeMetadata(it.id) }.forEach { source ->
                                                    WelcomeCompactSource(source, source.id in draft, sourceRole(source.id)) { checked -> toggleSource(source.id, checked) }
                                                }
                                            }
                                        }
                                    }
                                }
                                2 -> {
                                    WelcomeFrogIllustration(WelcomeIllustrationKind.FOLDER, Modifier.fillMaxWidth().height(140.dp))
                                    WelcomeTitle("Your audio folder")
                                    Text("Choose where downloads are saved. Use an empty folder or one with audiobooks.", style = MaterialTheme.typography.bodyMedium)
                                    Text("Existing audio is added only after you review it. Files stay here.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                                    OutlinedButton(onClick = { picker.launch(app.preferences.destination) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.FolderOpen, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (settings.folder == null) "Choose folder" else settings.folderName, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    }
                                    if (settings.folder != null) FolderLibraryImportPanel(app, app.preferences.destination, settings.folderName,
                                        onChooseFolder = { picker.launch(app.preferences.destination) })
                                    Text("You can choose later.", color = Muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics { contentDescription = "Page ${page + 1} of 4" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(4) { dot ->
                                Box(Modifier.size(width = if (dot == page) 24.dp else 6.dp, height = 6.dp)
                                    .background(if (dot == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                            }
                        }
                        Button(onClick = { if (page == 3) close(false, discover = !replay) else navigate(page + 1) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(when (page) { 0 -> "Get started"; 3 -> if (replay) "Back to Help" else "Browse books"; else -> "Continue" })
                        }
                    }
                }
            }
        }
        termsSource?.let { id -> SourceTermsDialog(sources.firstOrNull { it.id == id }?.name ?: id, onDismiss = { termsSource = null }, onAccept = {
            app.sources.acceptSourceTerms(id); toggleSource(id, true); termsSource = null }) }
        if (libbyOpen) LibbyLibrarySheet(library, search = app.sources::searchLibbyLibraries,
            onSelect = { app.sources.selectLibbyLibrary(it); libbyOpen = false }, onDismiss = { libbyOpen = false })
    }
}

/** Finite viewport minimum anchors the note; overflowing content scrolls without weighted children. */
@Composable private fun WelcomeReadyContent(modifier: Modifier, scroll: androidx.compose.foundation.ScrollState) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val contentHeight = maxHeight
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = contentHeight).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                WelcomeFrogIllustration(WelcomeIllustrationKind.READY, Modifier.fillMaxWidth().height(240.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WelcomeTitle("All set.", centered = true, fontSize = 36.sp, lineHeight = 42.sp, color = MaterialTheme.colorScheme.primary)
                    Text("Go find your next listen!", modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center, color = Muted)
                }
            }
            Column(Modifier.padding(top = 24.dp)) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        WelcomeFrogIllustration(WelcomeIllustrationKind.LAB, Modifier.size(88.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Early access", style = MaterialTheme.typography.titleMedium)
                            Text("Thanks for trying Kvekk. Send feedback or report bugs in About & Help.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                    }
                }
            }
        }
    }
}

private val WelcomeDisplayWeight = FontWeight(650)
private val WelcomeDisplay = FontFamily(Font(R.font.fraunces_semibold, WelcomeDisplayWeight))
private val primarySources = listOf("audible", "audiobookbay", "audiobookshelf", "no.deichman.libby")
private val recommendedSources = setOf("org.archive.librivox", "org.openlibrary.metadata", "goodreads", "audiobookdb")
private fun isWelcomeMetadata(id: String) = id in setOf("org.openlibrary.metadata", "goodreads", "audiobookdb")
private fun sourceRole(id: String): String = when (id) {
    "org.archive.librivox" -> "Free public-domain recordings."
    "org.openlibrary.metadata" -> "Book details and covers"
    "audiobookdb" -> "Audiobook details and covers"
    "goodreads" -> "Book ratings and public shelves"
    "audible" -> "Browse book details without signing in. Connect your library to use your account’s region and find your owned books."
    "audiobookbay" -> "Search community torrent listings."
    "audiobookshelf" -> "Connect your own server and browse its library."
    "no.deichman.libby" -> "Download your library loans and listen in Kvekk."
    "hoopla" -> "Borrow instant and flex audiobooks with your public library card."
    "soulseek" -> "Peer-to-peer audiobook downloads with your Soulseek or Seeker account."
    else -> "Optional community source."
}
@Composable private fun WelcomeTitle(text: String, modifier: Modifier = Modifier, centered: Boolean = false,
    fontSize: TextUnit = 30.sp, lineHeight: TextUnit = 35.sp, color: Color = Color.Unspecified) {
    Text(text, modifier.fillMaxWidth(), fontFamily = WelcomeDisplay, fontWeight = WelcomeDisplayWeight,
        fontSize = fontSize, lineHeight = lineHeight, color = color, textAlign = if (centered) TextAlign.Center else TextAlign.Start)
}
@Composable private fun WelcomeProvider(source: SourceInfo, checked: Boolean, detail: String,
    onChecked: (Boolean) -> Unit, connectionLabel: String?, onConnect: () -> Unit, libraryName: String? = null) {
    val displayName = if (source.id == "no.deichman.libby") "Libby" else source.name
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (source.id == "audiobookshelf") Icon(Icons.Rounded.Storage, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                else SourceLogo(source.id, Modifier.size(28.dp))
                Text(displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked, onChecked, Modifier.semantics { contentDescription = "Use $displayName for discovery" })
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Muted)
            libraryName?.let { Text("Current library: $it", style = MaterialTheme.typography.bodySmall, color = Muted) }
            if (connectionLabel != null) TextButton(onClick = onConnect, contentPadding = PaddingValues(horizontal = 0.dp)) { Text(connectionLabel) }
        }
    }
}
@Composable private fun WelcomeCompactSource(source: SourceInfo, checked: Boolean, detail: String, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SourceLogo(source.id)
        Column(Modifier.weight(1f)) { Text(if (source.id == "no.deichman.libby") "Libby" else source.name, style = MaterialTheme.typography.titleSmall); Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted) }
        Switch(checked, onChecked, Modifier.semantics { contentDescription = "Use ${source.name} for discovery" })
    }
}
@Composable private fun WelcomeBenefit(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp), color = Muted)
        }
    }
}
