@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.playback.*
import app.mybooks.sources.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import java.io.File
import java.time.LocalDate

/** Marketing captures of current native composables. All listener/account state is synthetic.
 * Deliberately uses a task-specific package, never a real installation or account. */
class WebsiteGalleryCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private lateinit var connection: PlaybackConnection
    private lateinit var catalog: List<CatalogBook>
    private lateinit var books: List<Book>
    /** Not in the sample library: the only books For you can recommend. */
    private lateinit var picks: List<CatalogBook>
    private val follows get() = listOf(Follow("author", "Matt Dinniman"), Follow("author", "Martha Wells"), Follow("author", "Brandon Sanderson"), Follow("series", "Dungeon Crawler Carl"), Follow("series", "The Murderbot Diaries"), Follow("series", "The Stormlight Archive"), Follow("author", "Tamsyn Muir"), Follow("series", "The Locked Tomb"), Follow("series", "Mistborn"))
    private val screen = mutableStateOf("library")
    private val theme = mutableStateOf(ThemeMode.LIGHT)
    private val sources get() = app.sources.sources.value

    @Before fun setup() {
        check(app.packageName in setOf("app.mybooks.screensqa", "app.mybooks.libbydesignqa"))
        check(app.resources.configuration.fontScale == 1f)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val data = JSONArray(assets.open("website-fixtures/books.json").bufferedReader().readText())
        catalog = (0 until data.length()).map { i -> val b = data.getJSONObject(i)
            val cover = File(app.filesDir, "website-cover-$i.jpg")
            assets.open("website-fixtures/${b.getString("cover")}").use { input -> cover.outputStream().use(input::copyTo) }
            CatalogBook("audible", "website-$i", b.getString("title"), b.getString("author"), coverUrl = cover.toURI().toString(), series = b.getString("series"), narrator = b.optString("narrator").takeIf { it.isNotEmpty() }, durationMs = (12L + i * 2) * 3_600_000, language = "en")
        }
        val pickData = JSONArray(assets.open("website-fixtures/recommendations.json").bufferedReader().readText())
        picks = (0 until pickData.length()).map { i -> val b = pickData.getJSONObject(i)
            val cover = File(app.filesDir, "website-pick-$i.jpg")
            assets.open("website-fixtures/${b.getString("cover")}").use { input -> cover.outputStream().use(input::copyTo) }
            CatalogBook("audible", "website-pick-$i", b.getString("title"), b.getString("author"), coverUrl = cover.toURI().toString(), series = b.getString("series").takeIf { it.isNotEmpty() }, narrator = b.optString("narrator").takeIf { it.isNotEmpty() }, durationMs = (10L + i * 3) * 3_600_000, language = "en")
        }
        books = catalog.mapIndexed { i, b -> Book(id = b.id, title = b.title, author = b.author, coverUrl = b.coverUrl, series = b.series, sourceId = listOf("audible", "audiobookbay", "no.deichman.libby", "kobo")[i % 4], sourceBookId = b.id,
            tracks = listOf(AudioTrack(if (i == 2) "https://fixture.invalid/cloud/${b.id}.m4b" else "file:///sample/${b.id}.m4b", "Chapter 1", durationMs = b.durationMs, sizeBytes = 520_000_000)), durationMs = b.durationMs,
            positionMs = if (i == 0) 14_400_000 else if (i == 3) 3_600_000 else 0, lastPlayedAt = if (i == 0) System.currentTimeMillis() else 0, addedAt = 10000L - i, finished = i in listOf(1, 4, 9)) }
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", false).commit()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app, initialUiActive = false) }
        val ledger = ListeningActivityRepository.get(app)
        runBlocking { ledger.clear(); books.forEach { app.library.dao.save(it) } }
        val now = System.currentTimeMillis()
        // Seeded timing exercises native presentation, never a playback measurement.
        (0..6).forEach { day -> repeat(180 + day * 12) { step -> ledger.recordInterval(books[day % books.size].id, 5000, now - day * 86_400_000L + step * 5000) } }
        ledger.recordCompletion(books[1], automatic = true); ledger.recordCompletion(books[4], automatic = true)
        runBlocking { ledger.checkpoint() }
        check(ledger.state.value.days.sumOf { it.durationMs } > 0 && ledger.state.value.sessions.isNotEmpty()) { "Fixture activity must be populated before rendering" }
        @Suppress("UNCHECKED_CAST")
        val playbackFlow = PlaybackConnection::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(connection) as MutableStateFlow<PlaybackState>
        compose.runOnIdle { playbackFlow.value = state() }
        compose.setContent { AppTheme(theme.value) { Surface(Modifier.fillMaxSize()) { Content() } } }
    }
    @After fun cleanup() { if (::connection.isInitialized) compose.runOnUiThread { connection.stop(); connection.release() } }
    @Composable private fun Nav(selected: String) {
        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 0.dp) {
            listOf("Library", "Discover", "Profile").forEach { label ->
                val chosen = label == selected
                NavigationBarItem(chosen, {}, icon = {
                    Box(Modifier.size(24.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        if (label == "Profile") FrogArtwork(Modifier.size(22.dp), tint = LocalContentColor.current, contentDescription = null, outlined = !chosen)
                        else Icon(if (label == "Library") { if (chosen) Icons.AutoMirrored.Rounded.MenuBook else Icons.AutoMirrored.Outlined.MenuBook }
                            else { if (chosen) Icons.Rounded.Explore else Icons.Outlined.Explore }, null)
                    }
                }, label = { Text(label) })
            }
        }
    }

    @Composable private fun Shell(title: String, selected: String, content: @Composable () -> Unit) {
        // The app's own bars: Library and Discover headers, and App.kt's background-coloured title bar elsewhere.
        Scaffold(topBar = { when (title) {
            "" -> Unit
            "Library" -> LibraryTopBar(false, {}, {})
            "Discover" -> DiscoverTopBar {}
            else -> TopAppBar(title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { if (title != "Profile") IconButton(onClick = {}) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        } }, bottomBar = { Nav(selected) }) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { content() } }
    }
    /** Forthcoming books, illustrative recording dates. No audiobook schedule is claimed. */
    private fun future(): List<CatalogBook> {
        val futureCover = File(app.filesDir, "floralinda.jpg").also { file -> InstrumentationRegistry.getInstrumentation().context.assets.open("website-fixtures/floralinda.jpg").use { input -> file.outputStream().use(input::copyTo) } }.toURI().toString()
        return listOf(
            CatalogBook("audible", "future-floralinda", "Floralinda", "Tamsyn Muir", coverUrl = futureCover, releaseDate = LocalDate.now().plusDays(4).toString()),
            CatalogBook("audible", "future-alecto", "Alecto the Ninth", "Tamsyn Muir", series = "The Locked Tomb #4", releaseDate = LocalDate.now().plusDays(12).toString()),
            CatalogBook("audible", "future-ghostbloods", "Ghostbloods 1", "Brandon Sanderson", series = "Mistborn #8", releaseDate = LocalDate.now().plusDays(32).toString()))
            .map { it.copy(sourceUrl = "https://www.audible.com/pd/${it.id}", language = "en") }
    }
    private fun state() = PlaybackState(bookId = books[0].id, title = books[0].title, trackName = "Chapter 8 · The Dungeon", positionMs = 14_400_000, durationMs = books[0].durationMs, trackIndex = 0, seekable = true, speed = 1.15f)
    @Composable private fun Content() {
        when (screen.value) {
            "library", "library-lists" -> Scaffold(topBar = { LibraryTopBar(false, {}, {}) }, bottomBar = { Column { MiniPlayer(state(), books[0], onClick = {}, onToggle = {}); Nav("Library") } }) { padding -> Column(Modifier.fillMaxSize().padding(padding)) {
                LibraryFilters(false, 0, "All", {}, {})
                LibraryScreen(books, follows, LibrarySort.ADDED, {}, {}, {}, "All", "", {}, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, currentBookId = books[0].id)
            } }
            "cover-editor" -> Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlayerPanel(app, connection, state(), books[0], 30, {}, {})
                PlayerCoverCutoutDialog("website-editor", picks.last().coverUrl!!, remember { PlayerCoverCutouts(app) }, {}, {})
            }
            "library-shelves" -> Scaffold(topBar = { LibraryTopBar(false, {}, {}) }, bottomBar = { Column { MiniPlayer(state(), books[0], onClick = {}, onToggle = {}); Nav("Library") } }) { padding -> Column(Modifier.fillMaxSize().padding(padding)) {
                LibraryFilters(false, 0, "All", {}, {})
                LibraryScreen(books, follows, LibrarySort.ADDED, {}, {}, {}, "All", "", {}, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, currentBookId = books[0].id)
            } }
            "for-you" -> Shell("Discover", "Discover") {
                val home = remember { DiscoveryHomeState() }
                val pool = catalog + picks + future()
                CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                    DiscoveryHome(app, sources, books, follows, retainedState = home, onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                        loadCached = { targets -> targets.associate { it.key to DiscoveryResult(pool) } }, load = { _, _, _ -> DiscoveryResult(pool) }, loadCatalog = { _, _, _, _ -> CatalogSearchBatch(pool, emptyMap(), 0) })
                }
            }
            "explore" -> Shell("Discover", "Discover") {
                // Explore's recommendation dial, with every catalog call stubbed: picks come only from the fixture pool.
                val session = remember { PickBooksSession().also { it.dial.distance = ExploreDistance.Close } }
                DiscoverScreen(app, sources, books, follows, {}, {}, {}, knownCatalog = catalog + picks, pickerSession = session,
                    loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) }, loadExploreMetadata = { emptyList() },
                    loadTopicCatalog = { _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }, loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
            }
            "following" -> Shell("Discover", "Discover") {
                val home = remember { DiscoveryHomeState() }
                CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                    DiscoveryHome(app, sources, books, follows, retainedState = home, onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                        loadCached = { targets -> targets.associate { it.key to DiscoveryResult(catalog) } }, load = { _, _, _ -> DiscoveryResult(catalog) }, loadCatalog = { _, _, _, _ -> CatalogSearchBatch(catalog, emptyMap(), 0) })
                }
            }
            "series" -> Shell("Discover", "Discover") { RelatedBooksSheetContent(DiscoveryTarget("series", "Dungeon Crawler Carl"), catalog.filter { it.author == "Matt Dinniman" }, false, null, true, {}, {}, {}, saved = books.take(1)) }
            "new-releases" -> Shell("", "Discover") {
                val entries = releaseEntries(future(), emptyList(), follows, "us", System.currentTimeMillis())
                check(entries.size == 3) { "All forthcoming fixture recordings need valid market provenance and a matching follow" }
                ReleaseAgenda(ReleaseState(entries = entries, reminders = entries.take(3).map { it.key }.toSet(), initialized = true), {}, {}, { _, _ -> }, {}, todayFor = { LocalDate.now() })
            }
            "player", "player-dark" -> Box(Modifier.fillMaxSize().safeDrawingPadding()) { PlayerPanel(app, connection, state(), books[0], 30, {}, {}) }
            "profile", "listening-history" -> Shell("Profile", "Profile") { ProfileScreen({}, {}, {}, books) }
            "search" -> {
                val session = remember { ExploreSearchSession() }
                Scaffold(topBar = { DiscoverSearchTopBar(session) }, bottomBar = { Nav("Discover") }) { padding -> Box(Modifier.padding(padding)) { DiscoverScreen(app, sources, books, follows, {}, {}, {}, requestedSearch = "Dungeon Crawler Carl", searchSession = session, loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) }, loadExploreMetadata = { emptyList() }, loadCatalog = { _, _, _, _ -> CatalogSearchBatch(catalog.filter { it.author == "Matt Dinniman" }, emptyMap(), 0) }) } }
            }
            "book-details" -> Shell("Library", "Library") { BookDetailSheet({}) { Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { BookDetailHeader(catalog[0], {}); Button({}, Modifier.fillMaxWidth()) { Text("Play") }; Text("In your library", style = MaterialTheme.typography.bodyMedium); Text("Carl and his cat Donut have one chance to survive the world's most dangerous game.") } } }
            "source-comparison", "source-comparison-more", "libby-libraries", "libby-libraries-dark" -> key(screen.value) {
                val recording = catalog[0].copy(sourceId = "no.deichman.libby", id = "oslo:7000001",
                    durationMs = 15_360_000, sizeBytes = 117_000_000, narrator = "Cynthia Farrell, Emily Woo Zeller",
                    availabilityLabel = "Not available now: place a hold · Oslo Public Library",
                    libbyAvailability = LibbyCatalogAvailability("oslo", "7000001", holdsCount = 12, estimatedWaitDays = 21))
                val offers = if (screen.value == "source-comparison-more") listOf(
                    catalog[0].copy(sourceId = "downpour", id = "website-downpour", sourceUrl = "https://example.invalid/downpour"),
                    catalog[0].copy(sourceId = "kobo", id = "website-kobo", sourceUrl = "https://example.invalid/kobo"),
                ) else listOf(recording, recording.copy(id = "queerlib:7000001",
                    availabilityLabel = "Not available now: place a hold · Queer Liberation Library",
                    libbyAvailability = LibbyCatalogAvailability("queerlib", "7000001", holdsCount = 3, estimatedWaitDays = 6)))
                CompositionLocalProvider(
                    LocalDetailRecordingLoader provides { it },
                    LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(offers, emptyMap(), 0) },
                    LocalDetailSourceAccessLoader provides { _, _, _ -> DetailSourceAccess() },
                    LocalDetailLibbyConnectedOverride provides true,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiscoverDetail(app, CatalogGroup("website-${screen.value}", offers.first(), offers), sources,
                            emptyList(), emptyList(), {}, onSave = {}, onFollow = {}, onDownload = {},
                            onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
                    }
                }
            }
            "sources" -> Shell("Sources", "Profile") { SourcesScreen(sources, emptyList(), enabledSources = sources.map { it.id }.toSet(), onEnabled = { _, _ -> }, nativeUi = app.nativeSourceUi, sourceKinds = emptyMap(), onManage = {}, canChooseLibbyLibrary = true, onChooseLibbyLibrary = {}, onLibbyLoans = {}, libbyConnected = true, libbyCardCount = 2, libbyLibraryCount = 2, onSignIn = {}, onSignOut = {}, onSyncAudible = {}, publicLibrarySources = emptySet(), onPublicLibrary = {}, onMarketplace = {}, onInstall = {}, onRemove = {}) }
        }
        if (screen.value == "library-lists") LibraryListSelectorSheet(books,
            listOf(LibraryList("classics", "Classics"), LibraryList("philosophy", "Philosophy")),
            listOf(LibraryListMembership("classics", books[0].id), LibraryListMembership("classics", books[2].id)),
            null, {}, {}, {}, { _, _ -> }, {})
    }
    private fun show(name: String, ready: SemanticsMatcher, mode: ThemeMode = ThemeMode.LIGHT) {
        compose.runOnIdle { theme.value = mode; screen.value = name }
        compose.waitUntil(20000) { runCatching { compose.onAllNodes(ready).onFirst().assertIsDisplayed() }.isSuccess }
    }
    private fun capture(name: String) {
        compose.waitForIdle(); InstrumentationRegistry.getInstrumentation().waitForIdleSync(); Thread.sleep(1200)
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir = File(app.getExternalFilesDir(null), "website-captures").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(dir, "$name.json").writeText(JSONObject().put("sampleData", true).put("fixtureDataId", "popular-sff-20261115-v1").put("packageName", app.packageName).put("widthPx", bitmap.width).put("heightPx", bitmap.height).put("theme", theme.value.name).put("captureScope", "full-window native composables in fixture shell").put("fixture", "WebsiteGalleryCaptureTest").put("disclosure", "Synthetic library, listening progress/activity, source availability/ownership and future dates/reminders. Real title and cover artwork. No source account or transfer verified.").toString(2))
        bitmap.recycle()
    }
    @Test fun captureGallery() {
        show("library", hasText("Continue listening")); capture("library")
        show("library-lists", hasText("All lists")); capture("library-lists")
        show("cover-editor", hasTestTag("cutout_editor_canvas"))
        if (compose.onAllNodesWithTag("cutout_touch_up").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithTag("cutout_touch_up").performClick()
        compose.onNodeWithTag("cutout_tool_keep").assertIsDisplayed()
        capture("cover-editor")
        show("following", hasText("Following") and hasClickAction()); compose.onNode(hasText("Following") and hasClickAction()).performClick()
        compose.waitUntil(20000) { runCatching { compose.onNodeWithText("Authors you follow").assertIsDisplayed() }.isSuccess }; capture("following")
        show("series", hasText("Dungeon Crawler Carl", substring = true)); capture("series")
        show("new-releases", hasContentDescription("Reminder set for Floralinda. Edit or remove reminder"))
        compose.onNodeWithContentDescription("Reminder set for Alecto the Ninth. Edit or remove reminder").assertExists()
        capture("new-releases")
        show("player", hasContentDescription("Configure time display")); check(connection.position.value == 14_400_000L) { "Player must show the seeded position" }; capture("player")
        show("player-dark", hasContentDescription("Configure time display"), ThemeMode.DARK); capture("player-dark")
        show("profile", hasText("last 7 days")); capture("profile")
        compose.onNodeWithText("History").performClick(); compose.waitUntil(10000) { runCatching { compose.onNodeWithText("Listening history").assertIsDisplayed() }.isSuccess }; capture("listening-history")
        show("search", hasText("Browse 3 books")); capture("search")
        show("source-comparison", hasText(catalog[0].title)); compose.onNodeWithTag("detail-source-card-no.deichman.libby").performScrollTo(); capture("source-comparison")
        show("source-comparison-more", hasText(catalog[0].title)); compose.onNodeWithTag("detail-source-card-downpour").performScrollTo(); capture("source-comparison-more")
        show("libby-libraries", hasText(catalog[0].title))
        capture("libby-libraries-top")
        compose.onNodeWithTag("detail-source-card-no.deichman.libby").performScrollTo()
        compose.onAllNodesWithText("Place hold").assertCountEquals(2)
        compose.onNodeWithText("12 waiting · About 3 weeks").assertIsDisplayed()
        compose.onNodeWithText("3 waiting · About 6 days").assertIsDisplayed()
        capture("libby-libraries")
        show("libby-libraries-dark", hasText(catalog[0].title), ThemeMode.DARK)
        capture("libby-libraries-top-dark")
        compose.onNodeWithTag("detail-source-card-no.deichman.libby").performScrollTo()
        capture("libby-libraries-dark")
        show("sources", hasText("Sources")); capture("sources")
        show("book-details", hasText("Play")); capture("book-details")
        // Series shelves: the large-cover view, one horizontal row per series.
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", true).commit()
        show("library-shelves", hasContentDescription("Options for Dungeon Crawler Carl"))
        // Start at the first series heading so two shelves share the frame.
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(2)
        compose.waitUntil(10000) { runCatching { compose.onNodeWithContentDescription("Options for The Murderbot Diaries").assertIsDisplayed() }.isSuccess }
        capture("library-shelves")
        show("for-you", hasText("Next in your series"))
        compose.waitUntil(20000) { runCatching { compose.onNodeWithText("Floralinda").assertIsDisplayed() }.isSuccess }
        capture("for-you")
        show("explore", hasText("Find your next listen"))
        compose.waitUntil(20000) { runCatching { compose.onNodeWithText("Rogue Protocol").assertIsDisplayed() }.isSuccess }
        capture("explore")
    }
}
