@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.downloads.*
import app.mybooks.sources.*
import app.mybooks.sources.audiobookshelf.*
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Offline synthetic states rendered by real Compose surfaces; no server is contacted. */
class ReviewUploadDiscoverDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var previous: AudiobookshelfState? = null
    private val book = Book(id = "review-upload-fixture", title = "The Gift of Loot: A Very Long Audiobook Title for the Upload Review", author = "Fixture Author",
        acquisitionId = "review-download", tracks = listOf(AudioTrack("file:///fixture/chapter-01.mp3", "Chapter 01 — Arrival.mp3", managed = true, sizeBytes = 430_000_000), AudioTrack("file:///fixture/chapter-02.mp3", "Chapter 02 — A New Beginning.mp3", managed = true, sizeBytes = 390_000_000)))
    private val connection = AudiobookshelfConnection(id = "review-server", endpoint = "https://fixture.invalid/", accountId = "review-account", username = "Fixture listener", libraryId = "library", libraryName = "MyAudiobooks")
    private val upload = AudiobookshelfUploadJob(id = "00000000-0000-0000-0000-000000000001", connectionId = connection.id, accountId = connection.accountId, libraryId = "library", libraryName = "MyAudiobooks", folderId = "folder", book = book)
    private val serverLibrary = AudiobookshelfLibrary("library", "MyAudiobooks", "book", listOf(AudiobookshelfFolder("folder", "/fixture")))
    private fun setup(receipt: String? = null): AudiobookshelfRepository {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        check(compose.activity.resources.configuration.fontScale == 1f)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val store = AudiobookshelfStore(app)
        previous = store.read()
        store.write(AudiobookshelfState(connection = connection, uploadJobs = listOf(upload), uploads = receipt?.let { listOf(AudiobookshelfUploadReceipt(connection.id, connection.accountId, "library", book.id, book.title, it)) }.orEmpty()))
        return AudiobookshelfRepository(app, app.library)
    }
    @After fun restore() { previous?.let { saved -> AudiobookshelfStore(app).write(saved) }; compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }

    @Composable private fun Shell(title: String, content: @Composable () -> Unit) {
        Scaffold(topBar = { TopAppBar(title = { Text(title) }) }, bottomBar = {
            NavigationBar { listOf("Library", "Discover", "Profile").forEach { TextButton(onClick = {}) { Text(it) } } }
        }) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { content() } }
    }
    private fun themes(name: String, ready: SemanticsMatcher, content: @Composable (ThemeMode) -> Unit) {
        val theme = mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { AppTheme(theme.value) { Surface(Modifier.fillMaxSize()) { content(theme.value) } } }
        DesignCapture.reviewThemes().forEach { (mode, suffix) ->
            compose.runOnIdle { theme.value = mode }
            val orientation = if (compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) "-landscape" else ""
            DesignCapture.capture(compose, "$name$orientation-$suffix", ready,
                "Offline synthetic review fixture on real native composables; surrounding scaffold is fixture context", mode, "review-20261108", captureScope = "full-screen")
        }
    }
    @Test fun uploadReadyThemes() {
        val repository = setup()
        themes("review-upload-ready", hasText("Total · 782 MB")) {
            Shell("Downloads") { AudiobookshelfUploadScreen(repository, book, {}, loadLibraries = { listOf(serverLibrary) }, transferJobs = emptyList()) }
        }
    }
    @Test fun uploadProgressThemes() {
        val repository = setup()
        val job = TransferJob("review-upload", book.title, "abs-upload:${upload.id}", TransferKind.UPLOAD, TransferStates.DOWNLOADING,
            progress = .25f, downloadedBytes = 205_000_000, totalBytes = 820_000_000, detail = "Uploading file 1")
        themes("review-upload-progress", hasText("Uploading file 1 · You can leave this screen")) {
            Shell("Downloads") { AudiobookshelfUploadScreen(repository, book, {}, loadLibraries = { listOf(serverLibrary) }, transferJobs = listOf(job)) }
        }
    }
    @Test fun downloadsAcceptedReceiptThemes() = downloads("accepted", "Sent to MyAudiobooks · Open library")
    @Test fun downloadsUncertainReceiptThemes() = downloads("uncertain", "MyAudiobooks didn't confirm the upload · Check server")
    private fun downloads(status: String, text: String) {
        val repository = setup(status)
        val job = TransferJob("review-download", book.title, "fixture:book", TransferKind.HTTP_SET, TransferStates.READY)
        themes("review-downloads-$status", hasText(text)) {
            AudiobookshelfUploadHost(repository) { Shell("Downloads") {
                DownloadsScreen(listOf(job), listOf(book), {}, {}, {}, {}, {}, { _, _ -> },
                    bookActions = { selected, dismiss -> AudiobookshelfUploadMenuItem(repository, selected, dismiss) },
                    bookStatus = { AudiobookshelfUploadStatus(repository, it) })
            } }
        }
    }
    @Test fun sourcesThemes() {
        setup()
        val sources = listOf(SourceInfo("goodreads", "Goodreads", "Syncs ratings and shelves", true), SourceInfo("audible", "Audible", "Audiobooks from Audible", true), SourceInfo("no.deichman.libby", "Libby · Fixture Library", "Borrow audiobooks from your library", false))
        themes("review-sources", hasText("Syncs your library and downloads")) {
            Shell("Sources") { SourcesScreen(sources, emptyList(), enabledSources = sources.map { it.id }.toSet(), onEnabled = { _, _ -> }, nativeUi = emptyMap(), sourceKinds = emptyMap(), onManage = {}, canChooseLibbyLibrary = true, onChooseLibbyLibrary = {}, onLibbyLoans = {}, libbyConnected = false,
                onSignIn = {}, onSignOut = {}, onSyncAudible = {}, publicLibrarySources = emptySet(), onPublicLibrary = {}, onMarketplace = {}, onInstall = {}, onRemove = {}) }
        }
    }
    @Test fun searchAndSeriesThemes() {
        setup()
        val session = ExploreSearchSession()
        val books = listOf(CatalogBook("audible", "one", "Faceless Hunter", "Fixture Author", series = "Faceless Hunter #1"), CatalogBook("audible", "two", "Rebel Witch", "Fixture Author", series = "Faceless Hunter #2"), CatalogBook("audible", "three", "Next recording", "Fixture Author", series = "Faceless Hunter #3"))
        themes("review-discover-search", hasText("Browse 3 books")) {
            Scaffold(topBar = { DiscoverSearchTopBar(session) }, bottomBar = {
                NavigationBar {
                    listOf("Library", "Discover", "Profile").forEach { label ->
                        TextButton(onClick = {}) { Text(label) }
                    }
                }
            }) { padding ->
                Box(Modifier.padding(padding)) { DiscoverScreen(app, listOf(SourceInfo("audible", "Audible", "", true), SourceInfo("audiobookbay", "AudiobookBay", "", false)), emptyList(), emptyList(), {}, {}, {}, requestedSearch = "faceless hunter", searchSession = session,
                    loadTopics = { BrowseTopicsBatch(emptyList(), emptyMap()) }, loadExploreMetadata = { emptyList() }, loadCatalog = { _, _, _, _ -> CatalogSearchBatch(books, mapOf("audiobookbay" to "Source unavailable"), 0) }) }
            }
        }
    }
    @Test fun searchAndSeriesLandscapeThemes() {
        compose.runOnUiThread { compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(5_000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        searchAndSeriesThemes()
    }
    @Test fun seriesEditionThemes() {
        setup()
        val books = listOf(CatalogBook("fixture", "one", "A Long First Book Title with a Subtitle and More Words", "Fixture Author", series = "Fixture Series #1", language = "de", durationMs = 30_000_000), CatalogBook("fixture", "one-alt", "First book alternative recording", "Fixture Author", series = "Fixture Series #1", language = "en", durationMs = 28_000_000), CatalogBook("fixture", "two", "Second book", "Fixture Author", series = "Fixture Series #2", language = "en"))
        themes("review-series-editions", hasText("2 editions")) { Shell("Discover") { RelatedBooksSheetContent(DiscoveryTarget("series", "Fixture Series"), books, false, null, false, {}, {}, {}) } }
    }
}
