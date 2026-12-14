package app.mybooks

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.playback.*
import app.mybooks.downloads.audible.NativeAudiblePreference
import app.mybooks.sources.CatalogSource
import app.mybooks.sources.SourceStore
import app.mybooks.sources.auth.SecretStore
import app.mybooks.sources.audible.AudibleSource
import app.mybooks.ui.readableBookSummary
import app.mybooks.ui.formatReleaseDate
import app.mybooks.ui.LibraryBookRow
import app.mybooks.ui.MyAudiobooks
import app.mybooks.ui.AppTheme
import app.mybooks.ui.BackupScreen
import app.mybooks.design.DesignCapture
import app.mybooks.ui.FolderLibraryImportDialog
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Runs only against this task's isolated package. Never touches the real app or account data. */
class ListenerRedesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private lateinit var connection: PlaybackConnection
    private val files = mutableListOf<File>()
    private var launched = false

    @Before fun setup() {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa", "app.mybooks.coverqa", "app.mybooks.workshopqa"))
        app.welcome.finish(skipped = true) // Listener fixtures begin after onboarding; do not capture its overlay.
        app.sources.selectDiscoverySources(app.sources.sources.value.map { it.id }.toSet())
        NativeAudiblePreference.get(app).setEnabled(false)
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it); ListeningHistory.get(app).removeBook(it.id) } }
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", true).commit()
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.BLACK, playbackSpeed = 1f))
        SeekPreference.get(app).update(SeekIntervals())
        ResumeRewindPreference.get(app).profile = ResumeRewindProfile()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); app.sleep.setSpeed(1f); connection = PlaybackConnection(app) }
    }
    @After fun cleanup() {
        if (app.packageName !in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa", "app.mybooks.coverqa", "app.mybooks.workshopqa")) return
        if (::connection.isInitialized) compose.runOnUiThread { connection.stop(); connection.release() }
        app.stopService(Intent(app, AudioService::class.java))
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it); ListeningHistory.get(app).removeBook(it.id) } }
        files.forEach { it.delete() }
    }
    private fun launch() { if (!launched) { DesignCapture.launchListener(compose, app, connection); launched = true } }
    private fun save(book: Book) = runBlocking { app.library.dao.save(book); book }
    private fun waitForBookDetail() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription("Refresh book sources").fetchSemanticsNodes().isNotEmpty()
    }
    private fun waitText(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(350) // Let the Android window compositor present the settled Compose frame.
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun fixture(name: String): File = File(app.filesDir, name).also { file ->
        files += file
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> file.outputStream().use(input::copyTo) }
    }
    private fun click(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()

    /** Copy is part of layout: catch a wall of prose even when every line technically fits. */
    private fun assertCopyBudget(maxWords: Int, maxParagraphWords: Int, inDialog: Boolean = false) {
        val scope = if (inDialog) hasAnyAncestor(isDialog()) else SemanticsMatcher("Any screen") { true }
        val blocks = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and scope, useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }
            .map { it.text.trim() }.filter { it.isNotEmpty() }
        assertTrue("Copy budget must inspect visible fixture text", blocks.isNotEmpty())
        val counts = blocks.map { it.split(Regex("\\s+")).size }
        assertTrue("Collapsed screen has ${counts.sum()} words; move secondary explanations into disclosure", counts.sum() <= maxWords)
        assertTrue("An explanatory block exceeds $maxParagraphWords words", counts.all { it <= maxParagraphWords })
        assertEquals("Repeated text blocks add noise", blocks.size, blocks.distinct().size)
    }

    private fun designScreenshot(name: String, readyText: String, fixtureCase: String) = DesignCapture.capture(
        compose, name, hasText(readyText), readyText, app.preferences.state.value.theme, fixtureCase)

    @Test fun libbyConnectionInActualSourcesContext() {
        launch()
        DesignCapture.openProfileSection(compose, "Sources")
        compose.onNodeWithText(app.sources.sources.value.first { it.id == "no.deichman.libby" }.name).performScrollTo()
        compose.onNode(hasText("Connect to listen") and hasClickAction()).performScrollTo().performClick()
        waitText("Generate setup code")
        compose.onNodeWithText("Generate setup code").assertIsDisplayed()
        screenshot("libby-connect-fixture-black")
    }

    @Test fun libbyGeneratesDisposableSetupCode() {
        launch()
        DesignCapture.openProfileSection(compose, "Sources")
        compose.onNodeWithText(app.sources.sources.value.first { it.id == "no.deichman.libby" }.name).performScrollTo()
        compose.onNode(hasText("Connect to listen") and hasClickAction()).performScrollTo().performClick()
        waitText("Generate setup code")
        compose.onNodeWithText("Generate setup code").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Check connection").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .any { node -> node.config[SemanticsProperties.Text].any { Regex("[0-9]{8}").matches(it.text.filterNot(Char::isWhitespace)) } })
        // Never capture or log the disposable active setup code.
        app.libby.disconnect()
    }

    @Test fun backupKeepsActionsVisibleAndSecondaryCopyDisclosed() {
        launch()
        DesignCapture.openProfileSection(compose, "Backup & restore")
        DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.backup_save)))
        compose.onNodeWithText(app.getString(R.string.backup_open)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.backup_restore_details)).assertDoesNotExist()
        assertCopyBudget(maxWords = 75, maxParagraphWords = 18)
        designScreenshot("redesign-backup-compact-black", app.getString(R.string.backup_save), "backup")
        compose.onNodeWithText(app.getString(R.string.backup_restore_help)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.backup_restore_details)).assertExists()
        compose.onNodeWithText(app.getString(R.string.backup_restore_help)).performClick()
        compose.onNodeWithText(app.getString(R.string.backup_restore_details)).assertDoesNotExist()
    }

    @Test fun restoredBackupKeepsReconnectVisibleWithoutRecoveryWall() {
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        // Substitute only the system picker result with an app-readable, empty portable backup.
        val backup = File(app.cacheDir, "design-restore.json").also { files += it }
        backup.writeText(BackupCodec.encode(runBlocking { BackupRepository(app).create() }))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter = android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*")
        }
        val monitor = instrumentation.addMonitor(filter, android.app.Instrumentation.ActivityResult(
            android.app.Activity.RESULT_OK, Intent().setData(Uri.fromFile(backup))), true)
        try {
            launch()
            DesignCapture.openProfileSection(compose, "Backup & restore")
            click(app.getString(R.string.backup_open))
            DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.backup_restore)))
            click(app.getString(R.string.backup_restore))
            DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.backup_choose_audio)))
            compose.onNodeWithText(app.getString(R.string.backup_save)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.backup_open)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.backup_restore_details)).assertDoesNotExist()
            assertCopyBudget(maxWords = 105, maxParagraphWords = 22)
            designScreenshot("redesign-backup-restored-dark", app.getString(R.string.backup_choose_audio), "backup")
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun folderScanExplainsScopeWithoutChangingDownloadDestination() {
        val original = app.preferences.state.value
        app.preferences.update(original.copy(theme = ThemeMode.DARK, folder = "content://fixture/audio", folderName = "Sample audiobooks"))
        val destination = app.preferences.destination
        try {
            launch()
            DesignCapture.openProfileSection(compose, "Sources")
            click("Import folder")
            DesignCapture.awaitDisplayed(compose, hasText("Preview books"))
            compose.onNodeWithText("Scan this folder once. Your download folder stays the same.").assertIsDisplayed()
            assertCopyBudget(maxWords = 50, maxParagraphWords = 15, inDialog = true)
            designScreenshot("redesign-folder-scan-scope-dark", "Preview books", "folder-import")
            click("Close")
            compose.onNodeWithText("Add from a folder").assertDoesNotExist()
            assertEquals(destination, app.preferences.destination)
        } finally { app.preferences.update(original) }
    }

    @Test fun audibleChoicesInActualBookDetailContext() {
        // Test-only provider transport: synthetic registration and metadata; never contacts Audible.
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                okhttp3.mockwebserver.MockResponse().setBody(if (request.path.orEmpty().contains("/library"))
                    """{"items":[{"asin":"B000000001","title":"The Lantern Keeper","release_date":"2026-09-15"}],"total_results":1}"""
                    else if (request.path.orEmpty().contains("/metadata"))
                    """{"content_metadata":{"content_reference":{"asin":"B000000001","codec":"${if (request.requestUrl?.queryParameter("drm_type") == "Adrm") "AAX_44_128" else "mp4a.40.42"}","content_size_in_bytes":567000000}}}"""
                    else """{"products":[{"asin":"B000000001","title":"The Lantern Keeper","authors":[{"name":"Mira Vale"}],"narrators":[{"name":"Jon Bell"}],"runtime_length_min":720,"release_date":"2026-09-15","rating":{"overall_distribution":{"average_rating":4.8,"num_ratings":1234}}}]}""")
        }
        server.start()
        val pair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val encoded = java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded.drop(26).toByteArray())
        val registration = org.json.JSONObject().put("market", "us").put("adp", "fixture")
            .put("key", "-----BEGIN RSA PRIVATE KEY-----\n$encoded\n-----END RSA PRIVATE KEY-----")
            .put("access", "fixture").put("refresh", "fixture").put("exp", 4102444800L).toString()
        val secrets = object : SecretStore {
            override fun read(key: String) = if (key == "audible.registration.v1") registration else null
            override fun write(key: String, value: String) {}
            override fun delete(key: String) {}
        }
        val client = AudibleSource(secrets, okhttp3.OkHttpClient(), { server.url("/") }, { java.time.Instant.now() })
        val registry = app.sources
        val field = registry.javaClass.getDeclaredField("audible").apply { isAccessible = true }
        val original = field.get(registry)
        val originalEnabled = registry.sources.value.filter { registry.discoveryEnabled(it.id) }.map { it.id }.toSet()
        val originalEnhanced = NativeAudiblePreference.get(app).enabled
        val store = registry.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(registry)
        val builtIns = store.javaClass.getDeclaredField("builtIns").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val originalBuiltIns = builtIns.get(store) as Map<String, CatalogSource>
        try {
            field.set(registry, client)
            runBlocking { client.library() }
            assertEquals(567000000L, runBlocking { client.downloadInfo("B000000001", true).estimatedBytes })
            builtIns.set(store, originalBuiltIns + ("audible" to client))
            registry.selectDiscoverySources(setOf("audible"))
            NativeAudiblePreference.get(app).setEnabled(true)
            app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
            save(Book(id = "audible-context-fixture", title = "The Lantern Keeper", author = "Mira Vale",
                sourceId = "audible.owned", sourceBookId = "B000000001", narrator = "Jon Bell",
                durationMs = 43_200_000, releaseDate = "2026-09-15"))
            launch(); waitText("The Lantern Keeper")
            compose.onNodeWithText("The Lantern Keeper").performClick()
            waitForBookDetail()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Download HQ · 541 MB").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(hasText("Download HQ · 541 MB") and hasClickAction()).assertCountEquals(1)
            compose.onAllNodes(hasText("Download M4B · 541 MB") and hasClickAction()).assertCountEquals(1)
            compose.onNodeWithText("HQ preferred").assertDoesNotExist()
            compose.onNodeWithText("Preferred").assertDoesNotExist()
            compose.onNodeWithText("541 MB").assertDoesNotExist()
            compose.onNodeWithText("Download HQ · 541 MB").assertIsDisplayed()
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("1234 ratings on Audible").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("1234 ratings on Audible").assertIsDisplayed()
            designScreenshot("audible-centered-detail-top-dark", "Download HQ · 541 MB", "book-details")
            compose.onNodeWithText("About file types and DRM").performScrollTo().performClick()
            compose.onNodeWithText("HQ is protected audio", substring = true).assertIsDisplayed()
            designScreenshot("audible-format-help-dark", "File types and DRM", "book-details")
            compose.onNodeWithText("Got it").performClick()
            compose.onNode(hasText("Sources") and hasClickAction()).performScrollTo()
            compose.onNodeWithContentDescription("Like").performScrollTo()
            // Only Audible is enabled. Exercise its matched card instead of an
            // unmatched source's generic "More results" row.
            compose.onNodeWithContentDescription("More Audible options").performScrollTo().performClick()
            compose.onNodeWithText("More Audible results").assertIsDisplayed()
            compose.onNodeWithText("Open in Audible").assertIsDisplayed()
            compose.onNodeWithText("More Audible results").performClick()
            compose.onNodeWithContentDescription("Search Audible").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back to book details").performClick()
            compose.onNodeWithText("Search Soulseek").assertDoesNotExist()
            compose.onAllNodes(hasText("Download HQ · 541 MB") and hasClickAction()).assertCountEquals(1)
            compose.onAllNodes(hasText("Download M4B · 541 MB") and hasClickAction()).assertCountEquals(1)
            compose.onNodeWithText("Added to library").assertIsDisplayed().assertIsNotEnabled()
            compose.onNodeWithContentDescription("More book actions").performClick()
            compose.onNodeWithText("Mark as finished").assertIsDisplayed()
            compose.onNodeWithText("Remove from library").assertIsDisplayed()
            DesignCapture.pressBack()
            compose.onNodeWithContentDescription("More Audible options").performScrollTo().assertIsDisplayed()
            DesignCapture.capture(compose, "audible-centered-detail-sources-dark", hasContentDescription("More Audible options"),
                "Actual book detail with only Audible enabled; matched Audible recording and independent source actions",
                ThemeMode.DARK, "book-details")
        } finally {
            // Close the queried screen before restoring providers to avoid starting real requests.
            runCatching { DesignCapture.pressBack(); compose.waitForIdle() }
            field.set(registry, original)
            builtIns.set(store, originalBuiltIns)
            registry.selectDiscoverySources(originalEnabled)
            NativeAudiblePreference.get(app).setEnabled(originalEnhanced)
            registry.javaClass.getDeclaredMethod("refreshAccounts").apply { isAccessible = true }.invoke(registry)
            server.shutdown()
        }
    }
    @Test fun upcomingUnownedSavedAudibleHasReleaseDateWithoutDownload() {
        // Test-only provider transport: synthetic registration and metadata; never contacts Audible.
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                okhttp3.mockwebserver.MockResponse().setBody(if (request.path.orEmpty().contains("/library"))
                    """{"items":[],"total_results":0}"""
                    else """{"products":[{"asin":"B000000001","title":"The Coming Adventure","authors":[{"name":"Mira Vale"}],"runtime_length_min":720,"release_date":"${java.time.LocalDate.now().plusDays(8)}"}]}""")
        }
        server.start()
        val pair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val encoded = java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded.drop(26).toByteArray())
        val registration = org.json.JSONObject().put("market", "us").put("adp", "fixture")
            .put("key", "-----BEGIN RSA PRIVATE KEY-----\n$encoded\n-----END RSA PRIVATE KEY-----")
            .put("access", "fixture").put("refresh", "fixture").put("exp", 4102444800L).toString()
        val secrets = object : SecretStore {
            override fun read(key: String) = if (key == "audible.registration.v1") registration else null
            override fun write(key: String, value: String) {}
            override fun delete(key: String) {}
        }
        val client = AudibleSource(secrets, okhttp3.OkHttpClient(), { server.url("/") }, { java.time.Instant.now() })
        val registry = app.sources
        val field = registry.javaClass.getDeclaredField("audible").apply { isAccessible = true }
        val original = field.get(registry)
        val originalEnabled = registry.sources.value.filter { registry.discoveryEnabled(it.id) }.map { it.id }.toSet()
        val originalEnhanced = NativeAudiblePreference.get(app).enabled
        val store = registry.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(registry)
        val builtIns = store.javaClass.getDeclaredField("builtIns").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val originalBuiltIns = builtIns.get(store) as Map<String, CatalogSource>
        try {
            field.set(registry, client)
            builtIns.set(store, originalBuiltIns + ("audible" to client))
            registry.selectDiscoverySources(setOf("audible"))
            runBlocking { registry.audibleLibrary() }
            app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
            val date = java.time.LocalDate.now().plusDays(8).toString()
            save(Book(id = "upcoming-saved-fixture", title = "The Coming Adventure", author = "Mira Vale",
                sourceId = "audible", sourceBookId = "B000000001", durationMs = 43_200_000,
                sizeBytes = 567000000, releaseDate = date))
            launch(); waitText("The Coming Adventure")
            compose.onNodeWithText("The Coming Adventure").performClick(); waitForBookDetail()
            compose.onNodeWithText("Releases").assertIsDisplayed()
            compose.onNodeWithText(requireNotNull(formatReleaseDate(date))).assertIsDisplayed()
            compose.onAllNodesWithText("Download HQ", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("Download M4B", substring = true).assertCountEquals(0)
            compose.onNodeWithText("541 MB").assertDoesNotExist()
            designScreenshot("listener-review-upcoming-detail-light", "Releases", "listener-review")
            compose.onNodeWithText("Sources").performScrollTo().performClick()
            compose.onNodeWithText("Not in Audible library").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Open in Audible").assertIsDisplayed()
            compose.onAllNodesWithText("Download HQ", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("Download M4B", substring = true).assertCountEquals(0)
            designScreenshot("listener-review-upcoming-sources-light", "Not in Audible library", "listener-review")
        } finally {
            // Close the queried screen before restoring providers to avoid starting real requests.
            runCatching { DesignCapture.pressBack(); compose.waitForIdle() }
            field.set(registry, original)
            builtIns.set(store, originalBuiltIns)
            registry.selectDiscoverySources(originalEnabled)
            NativeAudiblePreference.get(app).setEnabled(originalEnhanced)
            registry.javaClass.getDeclaredMethod("refreshAccounts").apply { isAccessible = true }.invoke(registry)
            server.shutdown()
        }
    }

    @Test fun sourcesUseBriefRowsWithLibraryPresent() {
        // ABB is optional on fresh installs; this case explicitly exercises an installed row.
        val addedAbb = app.sources.sources.value.none { it.id == "audiobookbay" }
        val enabledBefore = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        if (addedAbb) runBlocking {
            val bundled = app.assets.open("plugins/audiobookbay.source.json").bufferedReader().use { it.readText() }
            app.sources.install(bundled, SourceStore.ORIGIN_BUNDLED)
        }
        try {
            save(Book(id = "source-copy-fixture", title = "A book already in your library", author = "A. Reader"))
            launch(); waitText("A book already in your library")
            compose.onNode(hasText("Profile") and hasClickAction()).performClick()
            click("Sources")
            waitText("Marketplace")
            compose.onNodeWithText("Marketplace").assertIsDisplayed()
            compose.onAllNodesWithText("Audiobook Guild", substring = true).assertCountEquals(0)
            designScreenshot("redesign-sources-populated-black", "Marketplace", "sources")
            compose.onNode(hasText("Audible") and hasClickAction()).performClick()
            waitText("Search & discovery")
            compose.onNodeWithText("Search & discovery").assertIsDisplayed()
            compose.onNode(hasContentDescription("Use Audible for discovery") and hasAnyAncestor(isDialog())).assertIsOn()
            DesignCapture.pressBack()
            waitText("Marketplace")
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("AudiobookBay"))
            compose.onNodeWithText("AudiobookBay").performScrollTo().assertIsDisplayed()
            screenshot("redesign-sources-abb-black")
            val libbyName = app.sources.sources.value.first { it.id == "no.deichman.libby" }.name
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(libbyName))
            compose.onNodeWithText(libbyName).performScrollTo().assertIsDisplayed()
            screenshot("redesign-sources-libby-black")
        } finally {
            if (addedAbb) runBlocking {
                app.sources.remove("audiobookbay")
                app.sources.selectDiscoverySources(enabledBefore)
            }
        }
    }

    @Test fun freshLibraryIsEmptyAndOledBackgroundIsBlack() {
        launch(); waitText("Find your first listen")
        compose.onNodeWithText("Browse books").assertIsDisplayed()
        screenshot("redesign-fresh-black")
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val black = (0 until bitmap.height step 10).sumOf { y -> (0 until bitmap.width step 10).count { x -> bitmap.getPixel(x, y) == android.graphics.Color.BLACK } }
        assertTrue("OLED page should be predominantly pure black", black > (bitmap.width / 10) * (bitmap.height / 10) / 2)
        bitmap.recycle()
    }

    @Test fun longPressDeleteFilesCancelsThenPermanentlyDeletesOnlySelectedDisposableAudio() {
        val downloaded = fixture("delete-files-managed.wav")
        val imported = fixture("delete-files-imported-original.wav")
        val unrelated = fixture("delete-files-unrelated.wav")
        val other = save(Book(id = "delete-files-other", title = "Sample · Other local book", author = "Sample Reader",
            tracks = listOf(AudioTrack(Uri.fromFile(unrelated).toString(), "Other audio", 4000, managed = false)), positionMs = 999, lastPlayedAt = 20))
        val book = save(Book(id = "delete-files-selected", title = "Sample · Disposable mixed audio", author = "Sample Reader",
            tracks = listOf(AudioTrack(Uri.fromFile(downloaded).toString(), "Downloaded audio", 4000, managed = true),
                AudioTrack(Uri.fromFile(imported).toString(), "Imported original", 4000, managed = false)), positionMs = 1234, lastPlayedAt = 10))
        ListeningHistory.get(app).append(ListeningEvent(bookId = book.id, action = "Paused", trackIndex = 0, positionMs = 1234, chapter = "Sample chapter", remainingMs = 6766))
        val eventsBefore = ListeningHistory.get(app).events.value.filter { it.bookId == book.id }
        launch()
        runCatching { compose.waitUntil(2_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty() } }
        if (compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithContentDescription("Close player").performClick()
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Continue ${book.title}"))
        compose.onNodeWithContentDescription("Continue ${book.title}").performTouchInput { longClick() }
        DesignCapture.awaitDisplayed(compose, hasText("Delete files") and hasClickAction())
        DesignCapture.capture(compose, "library-long-press-delete-files", hasText("Delete files") and hasClickAction(),
            "actual Library long press; task-owned disposable downloaded and imported audio", ThemeMode.BLACK, "delete-files")
        click("Delete files")
        DesignCapture.awaitDisplayed(compose, hasText("Delete audio files permanently?"))
        DesignCapture.capture(compose, "library-delete-files-confirmation", hasText("Delete audio files permanently?"),
            "permanent deletion confirmation; only task-owned fixture files", ThemeMode.BLACK, "delete-files")
        click("Cancel")
        assertTrue(downloaded.exists()); assertTrue(imported.exists()); assertTrue(unrelated.exists())
        assertEquals(book.tracks, runBlocking { app.library.dao.book(book.id) }!!.tracks)
        compose.onNodeWithContentDescription("Continue ${book.title}").performTouchInput { longClick() }
        click("Delete files")
        DesignCapture.awaitDisplayed(compose, hasText("Delete audio files permanently?"))
        click("Delete files permanently")
        compose.waitUntil(10_000) { !downloaded.exists() && !imported.exists() }
        assertTrue(unrelated.exists())
        val kept = runBlocking { app.library.dao.book(book.id) }!!
        assertEquals(book.tracks.size, kept.tracks.size)
        assertTrue(kept.tracks.all { it.uri.startsWith("missing:") })
        DesignCapture.awaitDisplayed(compose, hasText("File deletion results"))
        DesignCapture.capture(compose, "library-delete-files-results", hasText("File deletion results"),
            "confirmed deletion of disposable audio; library and progress retained", ThemeMode.BLACK, "delete-files")
        click("Done")
        assertEquals(1234L, kept.positionMs)
        assertFalse(kept.finished)
        assertEquals(book.id, kept.id)
        assertEquals(eventsBefore, ListeningHistory.get(app).events.value.filter { it.bookId == book.id })
        assertEquals(other.tracks, runBlocking { app.library.dao.book(other.id) }!!.tracks)
    }

    @Test fun readOnlyDocumentAccessCancelDenialAndGrantAlwaysRequireReconfirmation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val control = Uri.parse("content://${instrumentation.context.packageName}.deletecontrol")
        val id = "fixture-legacy-readonly.wav"
        fun operation(method: String) = requireNotNull(app.contentResolver.call(control, method, id, null))
        val original = requireNotNull(operation("create").getString("uri"))
        val book = save(Book(id = "delete-readonly-document", title = "Sample · Legacy read-only import", positionMs = 777, lastPlayedAt = 10,
            tracks = listOf(AudioTrack(original, "Legacy original", 4000))))
        fun exists() = operation("exists").getBoolean("exists")
        fun openReview() {
            compose.onNodeWithContentDescription("Continue ${book.title}").performTouchInput { longClick() }
            click("Delete files")
            DesignCapture.awaitDisplayed(compose, hasText("Delete audio files permanently?"))
        }
        fun pickerResult(resultCode: Int, writable: Boolean) {
            val filter = android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*") }
            val result = Intent().setData(Uri.parse(original)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (writable) { operation("write"); result.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            val monitor = instrumentation.addMonitor(filter, android.app.Instrumentation.ActivityResult(resultCode, result), true)
            try {
                compose.onNodeWithText("Allow access to $id").performScrollTo().performClick()
                click("Choose original file")
                compose.waitUntil(5_000) { monitor.hits > 0 }
            } finally { instrumentation.removeMonitor(monitor) }
        }
        try {
            launch()
            runCatching { compose.waitUntil(2_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty() } }
            if (compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithContentDescription("Close player").performClick()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Continue ${book.title}"))
            openReview()
            compose.onNodeWithText("Write access needed. This file will be kept unless access is granted.").assertExists()
            compose.onNodeWithText("Delete accessible files").assertIsNotEnabled()
            pickerResult(android.app.Activity.RESULT_CANCELED, writable = false)
            DesignCapture.awaitDisplayed(compose, hasText("Access unchanged. No files were deleted."))
            assertTrue(exists())
            pickerResult(android.app.Activity.RESULT_OK, writable = false)
            DesignCapture.awaitDisplayed(compose, hasText("This selection does not provide writable access to the original file. No files were deleted."))
            assertTrue(exists())
            pickerResult(android.app.Activity.RESULT_OK, writable = true)
            DesignCapture.awaitDisplayed(compose, hasText("Access updated. Review the files and confirm deletion."))
            assertTrue("Granting access must not delete", exists())
            click("Cancel")
            assertTrue("Cancel after granting access must not delete", exists())
            assertEquals(original, runBlocking { app.library.dao.book(book.id) }!!.tracks.single().uri)
            openReview()
            click("Delete files permanently")
            compose.waitUntil(10_000) { !exists() }
            DesignCapture.awaitDisplayed(compose, hasText("File deletion results"))
            val kept = runBlocking { app.library.dao.book(book.id) }!!
            assertEquals(777L, kept.positionMs)
            assertTrue(kept.tracks.single().uri.startsWith("missing:"))
        } finally { operation("cleanup") }
    }

    @Test fun confirmedMixedDeletionKeepsSharedReadOnlyAndUnrelatedFiles() {
        val removable = fixture("delete-mixed-owned-import.wav")
        val shared = fixture("delete-mixed-shared.wav")
        val readOnly = fixture("delete-mixed-readonly.wav")
        val unrelated = fixture("delete-mixed-unrelated.wav")
        assertTrue(readOnly.setWritable(false, false))
        try {
            val selected = save(Book(id = "delete-mixed-selected", title = "Sample · Mixed permissions", positionMs = 1234,
                tracks = listOf(AudioTrack(Uri.fromFile(removable).toString(), "Disposable import", 4000),
                    AudioTrack(Uri.fromFile(shared).toString(), "Shared original", 4000),
                    AudioTrack(Uri.fromFile(readOnly).toString(), "Read-only original", 4000),
                    AudioTrack("content://media/external/audio/media", "Corrupt collection reference", 4000))))
            val other = save(Book(id = "delete-mixed-other", title = "Sample · Other reference", positionMs = 2345,
                tracks = listOf(AudioTrack(Uri.fromFile(shared).toString(), "Shared reference", 4000))))
            val engine = AudioFileDeletionEngine(app, app.library)
            val plan = runBlocking { engine.preview(setOf(selected.id)) }
            assertEquals(AudioFileDeleteAccess.Ready, plan.files.single { it.uri == selected.tracks[0].uri }.access)
            assertEquals(AudioFileDeleteAccess.Shared, plan.files.single { it.uri == selected.tracks[1].uri }.access)
            assertEquals(AudioFileDeleteAccess.NeedsWriteAccess, plan.files.single { it.uri == selected.tracks[2].uri }.access)
            assertEquals(AudioFileDeleteAccess.Unsupported, plan.files.single { it.uri == selected.tracks[3].uri }.access)
            // A preview is read-only; every exact disposable file must still exist.
            assertTrue(removable.exists() && shared.exists() && readOnly.exists() && unrelated.exists())
            val result = runBlocking { engine.delete(plan) }
            assertEquals(1, result.items.count { it.status == AudioFileDeleteStatus.Deleted })
            assertFalse(removable.exists())
            assertTrue(shared.exists() && readOnly.exists() && unrelated.exists())
            val kept = runBlocking { app.library.dao.book(selected.id) }!!
            assertEquals(1234L, kept.positionMs)
            assertTrue(kept.tracks[0].uri.startsWith("missing:"))
            assertEquals(selected.tracks.drop(1), kept.tracks.drop(1))
            val otherKept = runBlocking { app.library.dao.book(other.id) }!!
            assertEquals(other.tracks, otherKept.tracks)
            assertEquals(2345L, otherKept.positionMs)
        } finally { readOnly.setWritable(true, false) }
    }

    @Test fun seriesActionsDeleteConfirmedAudioAndKeepHistoryUntilLibraryRemoval() {
        val downloaded = fixture("managed-series.wav"); val imported = fixture("imported-series.wav")
        val one = save(Book(id = "series-one", title = "The First Journey", author = "A. Reader", series = "The Journey #1",
            tracks = listOf(AudioTrack(Uri.fromFile(downloaded).toString(), "First", 4000, managed = true))))
        val two = save(Book(id = "series-two", title = "The Second Journey", author = "A. Reader", series = "The Journey #2",
            tracks = listOf(AudioTrack(Uri.fromFile(imported).toString(), "Second", 4000))))
        ListeningHistory.get(app).beginPlayback(one.id)
        ListeningHistory.get(app).append(ListeningEvent(bookId = one.id, action = "Paused", trackIndex = 0, positionMs = 1000, chapter = "First", remainingMs = 3000))
        launch(); waitText("The First Journey"); screenshot("redesign-series-black")
        compose.onNodeWithText(one.title).performTouchInput { longClick() }
        click("Mark as finished")
        compose.waitUntil(10_000) { runBlocking { app.library.dao.book(one.id)?.finished } == true }
        compose.onNodeWithContentDescription("Options for The Journey").performClick()
        click("Delete series files"); DesignCapture.awaitDisplayed(compose, hasText("Delete audio files permanently?")); click("Delete files permanently")
        compose.waitUntil(10_000) { !downloaded.exists() }
        assertFalse(imported.exists())
        assertTrue(runBlocking { app.library.dao.book(one.id)!!.tracks.all { it.uri.startsWith("missing:") } })
        assertTrue(runBlocking { app.library.dao.book(two.id)!!.tracks.all { it.uri.startsWith("missing:") } })
        DesignCapture.awaitDisplayed(compose, hasText("File deletion results")); click("Done")
        assertEquals(1, ListeningHistory.get(app).events.value.count { it.bookId == one.id })
        compose.onNodeWithContentDescription("Options for The Journey").performClick()
        click("Remove series from library")
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allBooks().isEmpty() } }
        assertFalse(imported.exists())
        assertFalse(ListeningHistory.get(app).events.value.any { it.bookId == one.id })
    }

    @Test fun mixedSourceSeriesCreditsShareShelfAndBulkActionsKeepOtherAuthorsSeparate() {
        val credits = listOf(
            "Rick Scar", "Rick Scar - author", "Rick Scar, Dark Matter - translator",
            "Rick Scar, Valeria Kornosenko - introduction by",
            "Rick Scar - author, Dark Matter - translator, Valeria Kornosenko - introduction by",
        )
        val imported = fixture("mixed-series-imported.wav")
        val books = (1..11).map { number ->
            save(Book(id = "mixed-series-$number", title = "Player Reached the Top $number",
                author = if (number == 11) credits.last() else credits[(number - 1) % credits.size], series = "Player Reached the Top Series #$number",
                sourceId = if (number % 2 == 0) "audiobookbay" else "audible", addedAt = 100L + number,
                positionMs = number * 100L,
                tracks = if (number == 11) listOf(AudioTrack(Uri.fromFile(imported).toString(), "Imported", 4000)) else emptyList()))
        }
        val other = save(Book(id = "different-series-author", title = "Another Author's Player",
            author = "Other Writer", series = "Player Reached the Top Series #1", addedAt = 1))
        val history = ListeningHistory.get(app)
        // This fixed synthetic ID may have been removed by an earlier isolated QA run.
        history.removeBook(books.last().id)
        history.beginPlayback(books.last().id)
        history.append(ListeningEvent(bookId = books.last().id, action = "Paused",
            trackIndex = 0, positionMs = 1100, chapter = "Imported", remainingMs = 2900))
        assertEquals("The preservation assertion needs one seeded event before the bulk action", 1,
            history.events.value.count { it.bookId == books.last().id })
        app.preferences.update(app.preferences.state.value.copy(librarySort = LibrarySort.ADDED))
        app.getSharedPreferences("library_display", 0).edit().remove("source_filter").remove("excluded_source_ids").commit()
        launch(); waitText(books.first().title)
        screenshot("mixed-source-series-shelf")
        compose.onAllNodesWithContentDescription("Options for Player Reached the Top Series").onFirst().performClick()
        waitText("Applies to all 11 books in this series, including books hidden by filters.")
        screenshot("mixed-source-series-actions")
        click("Mark series as finished")
        compose.waitUntil(10_000) { runBlocking { books.all { app.library.dao.book(it.id)?.finished == true } } }
        assertFalse(runBlocking { app.library.dao.book(other.id)!!.finished })
        books.forEach { expected ->
            val actual = runBlocking { app.library.dao.book(expected.id)!! }
            assertEquals(expected.author, actual.author)
            assertEquals(expected.sourceId, actual.sourceId)
            assertEquals(expected.positionMs, actual.positionMs)
            assertEquals(expected.tracks, actual.tracks)
        }
        assertEquals(12, runBlocking { app.library.dao.allBooks().size })
        assertTrue(imported.exists())
        assertEquals(1, ListeningHistory.get(app).events.value.count { it.bookId == books.last().id })
        screenshot("mixed-source-series-finished")
    }

    @Test fun goodreadsRatingIsVisibleForMatchedBook() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveSources") == "true")
        val metadata = runBlocking { app.sources.search("All Systems Red Martha Wells", "goodreads").first { it.title == "All Systems Red" && it.author == "Martha Wells" } }
        save(Book(title = metadata.title, author = metadata.author, coverUrl = metadata.coverUrl, description = metadata.description))
        launch(); waitText("All Systems Red")
        compose.onNodeWithText("All Systems Red").performClick()
        waitForBookDetail()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("on Goodreads", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("on Goodreads", substring = true).assertIsDisplayed()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Searching other sources…").fetchSemanticsNodes().isEmpty() }
        screenshot("goodreads-book-details")
    }

    @Test fun detailSwipesAwayAndContributorBrowsingPreservesBookAndTab() {
        save(Book(title = "A long title with enough room to breathe", author = "Ursula Example", series = "Example #1", narrator = "Reader Example"))
        launch(); waitText("A long title with enough room to breathe")
        compose.onNodeWithText("A long title with enough room to breathe").performClick()
        waitForBookDetail()
        compose.onNodeWithText("By").assertIsDisplayed()
        compose.onNodeWithText("Narrated by").assertIsDisplayed()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Searching other sources…").fetchSemanticsNodes().isEmpty() }
        screenshot("redesign-book-header-black")
        compose.onNodeWithText("Locate audio files").assertDoesNotExist()
        compose.onNodeWithText("Unknown").assertDoesNotExist()
        compose.onNodeWithText("More by this author").assertDoesNotExist()
        compose.onNodeWithText("Mark as finished").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Like").performScrollTo()
        screenshot("redesign-book-actions-black")
        compose.onNodeWithText("Ursula Example").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back to book details").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to book details").performClick()
        compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed()
        compose.onNodeWithText("Reader Example").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back to book details").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to book details").performClick()
        compose.onNodeWithContentDescription("Drag handle").assertIsDisplayed()
        val pull = 220 * compose.activity.resources.displayMetrics.density
        compose.onNodeWithContentDescription("Drag handle").performTouchInput {
            swipe(center, center + androidx.compose.ui.geometry.Offset(0f, pull), durationMillis = 400)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Refresh book sources").fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText("Library") and hasClickAction()).assertIsSelected()
    }

    @Test fun nextSeriesBookLoadsWithoutTappingSearch() {
        val one = save(Book(title = "Next test one", author = "Series Writer", series = "Next test #1"))
        val two = save(Book(title = "Next test two", author = "Series Writer", series = "Next test #2"))
        launch(); waitText(one.title)
        compose.onNodeWithText(one.title).performClick(); waitForBookDetail()
        compose.onNodeWithText("Next up in series").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Similar books").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Next up in series").performScrollTo().performClick()
        waitText("Follow series")
        compose.onNodeWithText("Follow series").performClick()
        waitText("Unfollow series")
        assertTrue(runBlocking { app.library.dao.allFollows().any { it.kind == "series" && it.name == "Next test" } })
        compose.onNodeWithText("Unfollow series").performClick()
        waitText("Follow series")
        compose.onNodeWithContentDescription("Back to book details").performClick()
        compose.onNode(hasText("Sources") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("Similar books").performScrollTo()
        screenshot("details-next-series-and-similar")
        compose.onAllNodesWithText(two.title).onLast().performScrollTo().performClick()
        compose.onAllNodesWithContentDescription("Drag handle").onLast().assertIsDisplayed()
        compose.onAllNodesWithText(two.title).onLast().assertExists()
    }

    @Test fun savedDetailCompactActionsSourcesAndNoSeriesSimilar() {
        runBlocking { app.library.dao.allFeedback().forEach { app.library.dao.clearFeedback(it.workKey) } }
        val book = save(Book(id = "compact-detail", title = "Compact detail fixture", author = "Fixture Author", narrator = "Fixture Narrator", positionMs = 900))
        launch(); waitText(book.title)
        compose.onNodeWithText(book.title).performClick(); waitForBookDetail()
        val sources = compose.onNode(hasText("Sources") and hasClickAction())
        sources.performScrollTo().performClick()
        sources.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithContentDescription("Refresh book sources").assertExists()
        compose.onNodeWithText("Mark as finished").performScrollTo()
        val finish = compose.onNode(hasText("Mark as finished") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val liked = compose.onNodeWithContentDescription("Like").fetchSemanticsNode().boundsInRoot
        val disliked = compose.onNodeWithContentDescription("Not for me").fetchSemanticsNode().boundsInRoot
        assertTrue("All compact controls share one row", finish.top < liked.bottom && liked.top < finish.bottom && disliked.top < finish.bottom)
        screenshot("details-compact-actions")
        compose.onNodeWithContentDescription("Like").assertIsOff().performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback().any { it.verdict == "liked" } } }
        compose.onNodeWithContentDescription("Like").assertIsOn().performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback().isEmpty() } }
        compose.onNodeWithContentDescription("Not for me").performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.allFeedback().any { it.verdict == "disliked" } } }
        compose.onNodeWithContentDescription("Not for me").assertIsOn()
        click("Mark as finished"); waitText("Mark as not finished")
        assertTrue(runBlocking { app.library.dao.book(book.id)!!.finished })
        assertEquals(900L, runBlocking { app.library.dao.book(book.id)!!.positionMs })
        screenshot("details-finished-disliked-actions")
        click("Mark as not finished"); waitText("Mark as finished")
        compose.onNodeWithText("Follow author").assertDoesNotExist()
        compose.onNodeWithText("Follow series").assertDoesNotExist()
        compose.onNodeWithText("View series").assertDoesNotExist()
        compose.onNodeWithText("Next up in series").assertDoesNotExist()
        compose.onNodeWithText("Similar books").performScrollTo().assertIsDisplayed()
        sources.performScrollTo().performClick()
        sources.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Expanded"))
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription("Refresh book sources") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Refresh book sources").performClick()
        sources.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Expanded"))
        sources.performClick()
        compose.onNodeWithText("Similar books").performScrollTo().performClick()
        waitText("Similar to ${book.title}")
        runBlocking { app.library.dao.allFeedback().forEach { app.library.dao.clearFeedback(it.workKey) } }
    }

    @Test fun sourceCardsOmitUnknownFactsAndPaidTitleCopy() {
        val book = save(Book(title = "Recording comparison fixture", author = "Source Writer", sourceId = "audible", sourceBookId = "B0RECORDING",
            durationMs = 28 * 3_600_000L, narrator = "Recording Reader"))
        launch(); waitText(book.title)
        compose.onNodeWithText(book.title).performClick(); waitForBookDetail()
        compose.onNodeWithText("Open in Audible").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unknown").assertDoesNotExist()
        compose.onNodeWithText("Paid title", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Check my Audible library").assertDoesNotExist()
        compose.onNodeWithText("Sign in to check Audible library").assertIsDisplayed()
        screenshot("redesign-compact-source-black")
    }

    @Test fun dynamicRewindIsLoggedAndExplicitSeekSuppressesIt() {
        val audio = fixture("rewind.wav")
        // Two 4 s tracks ensure post-seek playback has > 2.93 s remaining so API 36 AudioTrack stays PLAYING rather than draining immediately.
        val book = save(Book(id = "rewind", title = "Rewind fixture", tracks = listOf(
            AudioTrack(Uri.fromFile(audio).toString(), "Chapter one", 4000),
            AudioTrack(Uri.fromFile(audio).toString(), "Chapter two", 4000),
        )))
        val preference = ResumeRewindPreference.get(app)
        preference.profile = ResumeRewindProfile(enabled = true)
        launch(); waitText(book.title)
        compose.onNodeWithContentDescription("Play ${book.title}").performClick()
        compose.waitUntil(15_000) { connection.state.value.playing && connection.position.value > 500 }
        compose.runOnUiThread { connection.pause() }
        compose.waitUntil { !connection.state.value.playing }
        val pausePrefs = app.getSharedPreferences("resume_pause", 0)
        compose.waitUntil(10_000) { pausePrefs.getString("book", null) == book.id }
        // Age the actual service snapshot; controller position estimates can differ by milliseconds.
        pausePrefs.edit().putLong("at", System.currentTimeMillis() - 3_600_100).commit()
        val pauseSnapshot = pausePrefs.all.toString()
        lateinit var observerFuture: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>
        compose.runOnUiThread {
            observerFuture = androidx.media3.session.MediaController.Builder(app,
                androidx.media3.session.SessionToken(app, android.content.ComponentName(app, AudioService::class.java))).buildAsync()
        }
        val observer = observerFuture.get(10, java.util.concurrent.TimeUnit.SECONDS)
        val firstPlayingPosition = java.util.concurrent.atomic.AtomicLong(-1)
        compose.runOnUiThread {
            observer.addListener(object : androidx.media3.common.Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) firstPlayingPosition.compareAndSet(-1, observer.currentPosition)
                }
            })
            connection.toggle()
        }
        try {
            compose.waitUntil(10_000) { ListeningHistory.get(app).events.value.any { it.bookId == book.id && it.action == "Automatic rewind" } }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Pause=$pauseSnapshot profile=${preference.profile} events=${ListeningHistory.get(app).events.value.filter { it.bookId == book.id }} position=${connection.state.value.positionMs}", e)
        }
        assertEquals(0L, ListeningHistory.get(app).events.value.last { it.bookId == book.id && it.action == "Automatic rewind" }.positionMs)
        compose.waitUntil(10_000) { firstPlayingPosition.get() >= 0 }
        assertTrue("First actual isPlaying must follow rewind, position=${firstPlayingPosition.get()}", firstPlayingPosition.get() < 250)
        compose.runOnUiThread { observer.release() }
        compose.waitUntil(10_000) { connection.state.value.playing }
        compose.runOnUiThread { connection.pause() }
        compose.waitUntil(10_000) {
            !connection.state.value.playing && ListeningHistory.get(app).events.value.count { it.bookId == book.id && it.action == "Paused" } >= 2
        }
        compose.runOnUiThread { connection.seek(1500) }
        compose.waitUntil(10_000) { connection.position.value >= 1500 }
        compose.runOnUiThread { connection.toggle() }
        try {
            compose.waitUntil(10_000) { connection.state.value.playing && connection.position.value >= 1500 }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "Post-seek resume timed out: state=${connection.state.value} pos=${connection.position.value} events=${ListeningHistory.get(app).events.value.filter { it.bookId == book.id }}",
                e,
            )
        }
        assertEquals(1, ListeningHistory.get(app).events.value.count { it.bookId == book.id && it.action == "Automatic rewind" })
        compose.runOnUiThread { connection.pause() }
        compose.onNodeWithContentDescription("More player options").performClick()
        compose.onNodeWithText("Player settings").performClick()
        compose.onNodeWithContentDescription("Manual rewind: Back 20 s").performScrollTo().performClick()
        click("Back 30 s")
        assertEquals(30, SeekPreference.get(app).current.backSeconds)
        compose.onNodeWithContentDescription("Rewind on resume").performScrollTo().assertIsOn()
        compose.onNodeWithContentDescription("Maximum automatic rewind").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(15f) }
        compose.onNodeWithContentDescription("Pause duration for maximum automatic rewind").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(45f) }
        assertEquals(45, ResumeRewindPreference.get(app).profile.maxPauseMinutes)
        assertEquals(15, preference.profile.maxSeconds)
        screenshot("redesign-player-settings-black")
        compose.onNodeWithContentDescription("Close player settings").performClick()
        compose.onNodeWithContentDescription("Close player").performClick()
        click("Profile"); click("Playback")
        compose.onNodeWithContentDescription("Maximum automatic rewind").performScrollTo()
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
                androidx.compose.ui.semantics.ProgressBarRangeInfo(15f, 0f..60f, 59)))
        compose.onNodeWithContentDescription("Pause duration for maximum automatic rewind").performScrollTo()
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
                androidx.compose.ui.semantics.ProgressBarRangeInfo(45f, 15f..720f, 46)))
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "45 min"))
        compose.onNodeWithText("Reach maximum after").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("12 h").performScrollTo().assertIsDisplayed()
        screenshot("audio-profile-resume-black")
        compose.onNodeWithContentDescription("Rewind on resume").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Maximum automatic rewind").assertDoesNotExist()
        screenshot("audio-profile-resume-disabled-black")
        compose.onNodeWithContentDescription("Rewind on resume").performClick()
        SeekPreference.get(app).update(SeekIntervals())
        preference.profile = ResumeRewindProfile()
    }

    @Test fun legacyHistoryClearlyReturnsToRecordedPositionInWalnutTheme() {
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        val audio = fixture("legacy-timeline.wav")
        val chapter = "Chapter 150: And It All Comes Crashing Down"
        val book = save(Book(id = "legacy-timeline", title = "The Maelstrom", author = "Fixture Author",
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), chapter, 4000))))
        launch(); waitText(book.title)
        compose.onNodeWithContentDescription("Play ${book.title}").performClick()
        compose.waitUntil(15_000) { connection.state.value.playing && connection.position.value > 100 }
        compose.runOnUiThread { connection.pause(); connection.seek(2500) }
        val history = ListeningHistory.get(app)
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.positionMs == 2500L } }
        history.append(ListeningEvent(bookId = book.id, action = "Seek", trackIndex = 0, positionMs = 1500,
            chapter = chapter, remainingMs = 2500))
        compose.waitUntil(10_000) { connection.state.value.chapters.size == 1 }
        compose.onNodeWithContentDescription("More player options").performClick()
        compose.onNodeWithText("Listening history").performClick()
        waitText("Recorded at 0:01")
        compose.onAllNodesWithContentDescription("Go to −1s").onFirst().assertIsDisplayed()
        compose.onNodeWithText("Newest first").assertDoesNotExist()
        compose.onNodeWithText("remaining in book", substring = true).assertDoesNotExist()
        screenshot("timeline-legacy-walnut")
        compose.onAllNodes(hasContentDescription("Go to −1s") and hasClickAction()).onFirst().performClick()
        compose.waitUntil(10_000) { connection.position.value in 1450..1550 }
        assertFalse(connection.state.value.playing)
    }

    @Test fun manualActionsHaveDistinctHistoryTypesAndKeepTheirBeforePositions() {
        val audio = fixture("action-types.wav")
        val book = save(Book(id = "action-types", title = "Action types", author = "Fixture Author",
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Chapter 150: Departure", 4000),
                AudioTrack(Uri.fromFile(audio).toString(), "Chapter 151: Arrival", 4000))))
        launch(); waitText(book.title)
        compose.onNodeWithContentDescription("Play ${book.title}").performClick()
        compose.waitUntil(15_000) { connection.state.value.playing && connection.position.value > 100 }
        compose.runOnUiThread { connection.pause(); connection.seek(1000) }
        compose.waitUntil(10_000) { !connection.state.value.playing && connection.position.value in 950..1050 }
        val history = ListeningHistory.get(app)
        compose.runOnUiThread { connection.skip(1000) }
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.action == "Skip forward" } }
        val forward = history.events.value.last { it.bookId == book.id && it.action == "Skip forward" }
        assertEquals(1000L, forward.before!!.positionMs)
        assertEquals(2000L, forward.positionMs)
        compose.runOnUiThread { connection.skip(-500) }
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.action == "Skip back" } }
        val back = history.events.value.last { it.bookId == book.id && it.action == "Skip back" }
        assertEquals(2000L, back.before!!.positionMs)
        assertEquals(1500L, back.positionMs)
        compose.waitUntil(10_000) { connection.state.value.chapters.size == 2 }
        compose.runOnUiThread { connection.seekChapter(1) }
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.action == "Chapter selected" } }
        val chapter = history.events.value.last { it.bookId == book.id && it.action == "Chapter selected" }
        assertEquals(0, chapter.before!!.trackIndex)
        assertEquals(1500L, chapter.before.positionMs)
        assertEquals(1, chapter.trackIndex)
        assertEquals(0L, chapter.positionMs)
        compose.runOnUiThread { connection.returnToHistory(chapter) }
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.action == "Restored from history" } }
        val restored = history.events.value.last { it.bookId == book.id && it.action == "Restored from history" }
        assertEquals(1, restored.before!!.trackIndex)
        assertEquals(0L, restored.before.positionMs)
        assertEquals(1500L, restored.positionMs)
        assertFalse(connection.state.value.playing)
        // A no-op skip at the start must not relabel the next ordinary scrub.
        compose.runOnUiThread { connection.seek(0) }
        compose.waitUntil(10_000) { connection.position.value == 0L }
        compose.runOnUiThread { connection.skip(-500); connection.seek(750) }
        compose.waitUntil(10_000) { history.events.value.lastOrNull { it.bookId == book.id }?.positionMs == 750L }
        assertEquals("Seek", history.events.value.last { it.bookId == book.id }.action)
        // The final microsecond rounds to 3999 ms. Seeking beyond it must not log a false skip.
        compose.runOnUiThread { connection.seek(3999) }
        compose.waitUntil(10_000) { history.events.value.lastOrNull { it.bookId == book.id }?.positionMs == 3999L }
        val count = history.events.value.count { it.bookId == book.id }
        compose.runOnUiThread { connection.skip(1000); connection.skip(-500) }
        compose.waitUntil(10_000) { history.events.value.lastOrNull { it.bookId == book.id }?.positionMs == 3499L }
        val endpointEvents = history.events.value.filter { it.bookId == book.id }.drop(count)
        assertEquals(listOf("Skip back"), endpointEvents.map { it.action })
    }

    @Test fun timelineReturnsBeforeCrossFileSeekWithoutStartingPausedPlayback() {
        val audio = fixture("timeline.wav")
        val book = save(Book(id = "timeline", title = "A journey in two chapters", author = "Fixture Author",
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "The departure", 4000),
                AudioTrack(Uri.fromFile(audio).toString(), "The arrival", 4000))))
        val history = ListeningHistory.get(app)
        history.removeBook(book.id)
        assertTrue("This synthetic timeline must start without saved events", history.events.value.none { it.bookId == book.id })
        launch(); waitText(book.title)
        compose.onNodeWithContentDescription("Play ${book.title}").performClick()
        compose.waitUntil(15_000) { connection.state.value.playing && connection.position.value > 100 }
        val servicePlayerField = SleepController::class.java.getDeclaredField("player").apply { isAccessible = true }
        var rawService = ""
        fun servicePausedAtFirstFile(positioned: Boolean): Boolean {
            var matches = false
            compose.runOnUiThread {
                val player = servicePlayerField.get(app.sleep) as? androidx.media3.common.Player
                rawService = "position=${player?.currentPosition} index=${player?.currentMediaItemIndex} ready=${player?.playWhenReady} playing=${player?.isPlaying} state=${player?.playbackState}"
                matches = player != null && !player.playWhenReady && !player.isPlaying &&
                    (!positioned || player.currentMediaItemIndex == 0 && player.currentPosition in 950..1050)
            }
            return matches
        }
        compose.runOnUiThread { connection.pause() }
        compose.waitUntil(10_000) {
            servicePausedAtFirstFile(positioned = false) && !connection.state.value.playing &&
                history.events.value.any { it.bookId == book.id && it.action == "Paused" }
        }
        compose.runOnUiThread { connection.seekTrack(0, 1000) }
        compose.waitUntil(10_000) {
            servicePausedAtFirstFile(positioned = true) && !connection.state.value.playing &&
                connection.state.value.trackIndex == 0 && connection.position.value in 950..1050
        }
        val serviceBeforeCrossFile = rawService
        compose.runOnUiThread { connection.seekTrack(1, 2500) }
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.action == "Seek" && it.trackIndex == 1 } }
        val seek = history.events.value.last { it.bookId == book.id && it.action == "Seek" && it.trackIndex == 1 }
        assertEquals(0, seek.before!!.trackIndex)
        assertTrue("Paused cross-file seek must keep its actual prior position: seek=$seek; rawBefore=$serviceBeforeCrossFile; fixtureEvents=${history.events.value.filter { it.bookId == book.id }}; playback=${connection.state.value}",
            seek.before.positionMs in 950..1050)
        assertEquals(2500L, seek.positionMs)
        compose.waitUntil(10_000) { connection.state.value.chapters.size == 2 }
        compose.onNodeWithContentDescription("More player options").performClick()
        compose.onNodeWithText("Listening history").performClick()
        waitText("Listening history")
        compose.onNodeWithText("Latest").assertIsDisplayed()
        screenshot("timeline-before-return-black")
        compose.onAllNodes(hasContentDescription("Go to The departure · 0:01") and hasClickAction()).onFirst().performClick()
        compose.waitUntil(10_000) { connection.state.value.trackIndex == 0 && connection.position.value in 950..1050 }
        assertFalse("Returning must keep paused playback paused", connection.state.value.playing)
        compose.waitUntil(10_000) { history.events.value.any { it.bookId == book.id && it.action == "Restored from history" } }
        compose.onNodeWithContentDescription("Close listening history").assertDoesNotExist()
        // A stale event from another book cannot move this loaded playlist.
        compose.runOnUiThread { connection.returnToHistory(seek.copy(bookId = "another-book")) }
        assertEquals(0, connection.state.value.trackIndex)
        // The same return during active listening must keep the engine playing.
        compose.runOnUiThread { connection.toggle() }
        compose.waitUntil(10_000) { connection.state.value.playing }
        compose.runOnUiThread { connection.returnToHistory(seek) }
        compose.waitUntil(10_000) { connection.state.value.playing && connection.state.value.trackIndex == 0 && connection.position.value in 950..2000 }
        compose.waitUntil(12_000) { connection.state.value.playing && connection.state.value.trackIndex == 1 && connection.position.value > 100 }
        assertFalse(history.events.value.any { it.bookId == book.id && it.action == "Chapter changed" && it.trackIndex == 1 })
        compose.runOnUiThread { connection.pause() }
        compose.waitUntil(10_000) { !connection.state.value.playing && connection.state.value.trackIndex == 1 }
    }

    @Test fun retainedSavedAndDownloadedRowsRenderOneLibraryBook() {
        val saved = save(Book(id = "old-audible-save", title = "All These Worlds: Bobiverse, Book 3", author = "Dennis E. Taylor",
            sourceId = "audible", sourceBookId = "B000000003", series = "Bobiverse #3"))
        val downloaded = save(saved.copy(id = "old-abb-download", title = "All These Worlds", sourceId = "audiobookbay", sourceBookId = "fixture-abb-3",
            tracks = listOf(AudioTrack(Uri.fromFile(fixture("identity-library.wav")).toString(), "Book audio", 4000)), positionMs = 1200))
        launch(); waitText(downloaded.title)
        compose.onAllNodes(hasContentDescription(downloaded.title) and hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText(saved.title).assertDoesNotExist()
        compose.onNodeWithContentDescription("Play ${downloaded.title}").assertExists()
        assertEquals("Both old records remain stored", 2, runBlocking { app.library.dao.allBooks().size })
        screenshot("library-retained-identity-one-row-black")
    }

    @Test fun longFlattenedSummaryReadsAsParagraphsInActualBookDetails() {
        val original = "Mara follows the river toward home, carrying the map her father left behind. " +
            "Every village remembers a different ending to the story, and each new clue brings her closer to the truth. " +
            "Beyond the old bridge, a missing letter changes everything she thought she knew. "
        val summary = original.repeat(4).trim()
        val book = save(Book(id = "summary-paragraphs", title = "The River Home", author = "Fixture Author", description = summary))
        launch(); waitText(book.title)
        compose.onNodeWithText(book.title).performClick(); waitForBookDetail()
        val expected = readableBookSummary(summary)
        assertTrue(expected.contains("\n\n"))
        assertEquals(summary, expected.replace("\n\n", " "))
        compose.onNodeWithText(expected).performScrollTo().assertIsDisplayed()
        screenshot("book-summary-existing-flattened-black")
    }

    @Test fun realPlaybackLogsActionsAndFinalCompletionOpensFinishedDetailsOnce() {
        val audio = fixture("completion.wav")
        val book = save(Book(id = "completion", title = "A completed listen", author = "Fixture Author",
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Opening chapter", 4000))))
        launch(); waitText(book.title)
        compose.onNodeWithContentDescription("Play ${book.title}").performClick()
        compose.waitUntil(15_000) { connection.state.value.playing && connection.position.value > 100 }
        compose.onNodeWithText("Now playing").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back 20 seconds").assertExists()
        compose.runOnUiThread { connection.pause() }
        compose.waitUntil(10_000) { ListeningHistory.get(app).events.value.any { it.bookId == book.id && it.action == "Paused" } }
        compose.onNodeWithContentDescription("More player options").performClick()
        compose.onNodeWithText("Listening history").performClick()
        waitText("Listening history"); screenshot("redesign-history-black")
        compose.onAllNodes(hasText("Rewind", substring = true) or
            hasText("Forward", substring = true) or hasContentDescription("Already here")).onFirst().assertExists()
        compose.onNodeWithContentDescription("Close listening history").performClick()
        compose.runOnUiThread { connection.toggle() }
        compose.waitUntil(20_000) { runBlocking { app.library.dao.book(book.id)?.finished } == true }
        waitForBookDetail()
        compose.waitUntil(10_000) { !connection.state.value.loading && !connection.state.value.playing }
        assertTrue("Completion retains the final position instead of a stale startup anchor", connection.state.value.positionMs >= 3900L)
        compose.onAllNodesWithText("Finished").onLast().assertIsDisplayed()
        assertEquals(1, ListeningHistory.get(app).events.value.count { it.bookId == book.id && it.action == "Finished" })
        assertEquals(0L, ListeningHistory.get(app).events.value.last { it.bookId == book.id }.remainingMs)
        assertTrue(ListeningHistory.get(app).events.value.last { it.bookId == book.id && it.action == "Finished" }.before!!.positionMs in 2900..3100)
        screenshot("redesign-finished-black")
        DesignCapture.pressBack()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Refresh book sources").fetchSemanticsNodes().isEmpty() }
        assertNull(connection.completedBookId.value)
        assertFalse(connection.state.value.loading)
        assertFalse(connection.state.value.playing)
        compose.onNodeWithTag("mini-player-caption", useUnmergedTree = true).assertTextEquals("Finished")
        assertTrue("Terminal caption uses the actual Media3 end state", connection.state.value.ended)
        screenshot("redesign-terminal-mini-player-black")
    }
    @Test fun compactLibraryRowsKeepLongTitlesWarningsAndPlayBeforeOptions() {
        val longTitle = "The Extremely Long Audiobook Title That Must Remain Readable Across Two Lines"
        val missing = Book(id = "missing-row", title = longTitle, author = "A long author credit",
            tracks = listOf(AudioTrack("missing:original", "Missing")))
        val finished = Book(id = "finished-row", title = "Finished fixture", author = "Author", finished = true,
            tracks = listOf(AudioTrack("file:///fixture.wav", "Audio", durationMs = 120_000)))
        compose.setContent { AppTheme(ThemeMode.BLACK) { Surface {
            androidx.compose.foundation.layout.Column {
                LibraryBookRow(missing, {}, {}, {})
                LibraryBookRow(finished, {}, {}, {})
            }
        } } }
        compose.onNodeWithText(longTitle).assertIsDisplayed()
        compose.onNodeWithText("Audio missing").assertIsDisplayed()
        compose.onNodeWithText("Finished").assertIsDisplayed()
        val play = compose.onNodeWithContentDescription("Play Finished fixture").fetchSemanticsNode().boundsInRoot
        val menu = compose.onNodeWithContentDescription("Options for Finished fixture").fetchSemanticsNode().boundsInRoot
        assertTrue("Play precedes options", play.right <= menu.left)
        assertEquals(1, compose.onAllNodesWithContentDescription("Full book progress", useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
