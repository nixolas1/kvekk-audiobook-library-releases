@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.companion.*
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CompanionViewerUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = compose.activity.application as AudiobookApp
    private var server: MockWebServer? = null

    @Before
    fun setUp() {
        assumeTrue("Run only in the isolated QA package", app.packageName == "app.mybooks.redesignqa")
        if (InstrumentationRegistry.getArguments().getString("liveCompanion") != "true") File(app.filesDir, "companion").deleteRecursively()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    @After
    fun tearDown() {
        runCatching { server?.shutdown() }
        server = null
        if (app.packageName == "app.mybooks.redesignqa") {
            if (InstrumentationRegistry.getArguments().getString("liveCompanion") != "true") File(app.filesDir, "companion").deleteRecursively()
        }
    }

    @Test
    fun readyStripImageOverviewAndFollowListening() {
        val epubBytes = syntheticIllustratedEpub()
        val mockServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return if (request.path?.startsWith("/get.php") == true) {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/epub+zip")
                            .setBody(Buffer().write(epubBytes))
                    } else {
                        MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
        server = mockServer

        val md5 = java.security.MessageDigest.getInstance("MD5").digest(epubBytes).joinToString("") { "%02x".format(it) }
        val mirror = mockServer.url("/")
        val fetcher = CompanionFetcher { url, _ ->
            if (url.encodedPath == "/ads.php") {
                """<html><body><a href="/get.php?md5=$md5&amp;key=testkey">GET</a></body></html>"""
            } else {
                libGenTableHtml(
                    listOf(
                        Triple("Alice's Adventures in Wonderland (Illustrated)", "epub", md5),
                    ),
                )
            }
        }
        val repository = CompanionRepository(
            client = LibGenClient(fetcher, listOf(mirror)),
            downloader = CompanionDownloader(OkHttpClient()),
            store = CompanionStore(File(app.filesDir, "companion")),
        )
        val book = Book(
            id = "companion-ui-wonderland",
            title = "Alice's Adventures in Wonderland",
            author = "Lewis Carroll",
        )
        val audioChapters = listOf("Chapter 1: The Rabbit", "Chapter 2: The Pool")
        var currentChapter by mutableStateOf("Chapter 1: The Rabbit")
        var activeTheme by mutableStateOf(ThemeMode.LIGHT)

        compose.setContent {
            DesignComponent(activeTheme) {
                CompanionViewer(
                    repository = repository,
                    book = book,
                    audioChapterTitles = audioChapters,
                    currentChapterTitle = currentChapter,
                    onDismiss = {},
                )
            }
        }

        val expectedSubtitle1 = "Chapter 1: The Rabbit · 1 illustration here · 4 nearby"
        DesignCapture.awaitDisplayed(compose, hasText(expectedSubtitle1))
        compose.onNodeWithTag("companion-strip").assertIsDisplayed()
        compose.onNodeWithContentDescription("Front matter, 2 images").assertIsDisplayed()
        compose.onNodeWithContentDescription("Illustration 1, Chapter 1: The Rabbit")
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current chapter"))

        waitForWebPageLoaded()
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-ready-parchment",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book Ready in Parchment showing chapter match, nearby strip, and rendered EPUB chapter",
            theme = ThemeMode.LIGHT,
            fixtureCase = "companion-book",
        )

        compose.onNodeWithTag("companion-strip")
            .performScrollToNode(hasContentDescription("End matter, 1 image"))
        compose.onNodeWithContentDescription("End matter, 1 image").performClick()
        compose.onNodeWithText("Original woodblock study from the 1865 manuscript").assertIsDisplayed()
        compose.onNodeWithTag("companion-image").performTouchInput { swipeRight() }
        compose.onNodeWithText("Creatures gathered along the edge of the Pool of Tears").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("companion-strip")
            .performScrollToNode(hasContentDescription("Front matter, 2 images"))
        compose.onNodeWithContentDescription("Front matter, 2 images").performClick()
        compose.onNodeWithText("Wonderland cover plate").assertIsDisplayed()
        compose.onNodeWithTag("companion-image").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Map of the Riverbank and the Rabbit-Hole").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()

        compose.onNodeWithContentDescription("Illustration overview").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Illustrations (5)"))
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-overview-parchment",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book illustration overview sheet in Parchment",
            theme = ThemeMode.LIGHT,
            fixtureCase = "companion-book",
        )
        compose.onNodeWithContentDescription("Map of the Riverbank and the Rabbit-Hole,", substring = true).performClick()
        compose.onNodeWithText("Map of the Riverbank and the Rabbit-Hole").assertIsDisplayed()
        compose.onNodeWithTag("companion-image").performTouchInput { swipeLeft() }
        compose.onNodeWithText("The White Rabbit checks his pocket watch by the hedge").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()

        compose.onNodeWithContentDescription("Illustration 1, Chapter 1: The Rabbit").performClick()
        DesignCapture.awaitDisplayed(compose, hasTestTag("companion-image"))
        compose.onNodeWithText("The White Rabbit checks his pocket watch by the hedge").assertIsDisplayed()
        compose.onNodeWithText("Show in chapter").assertIsDisplayed()
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-image-parchment",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book full-screen illustration zoom view in Parchment",
            theme = ThemeMode.LIGHT,
            fixtureCase = "companion-book",
        )
        compose.onNodeWithText("Close").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("companion-image").fetchSemanticsNodes().isEmpty() }

        // (b) Follow listening switches page document and selected thumbnail when currentChapterTitle changes.
        compose.runOnUiThread { currentChapter = "Chapter 2: The Pool" }
        val expectedSubtitle2 = "Chapter 2: The Pool · 1 illustration here · 4 nearby"
        DesignCapture.awaitDisplayed(compose, hasText(expectedSubtitle2))
        compose.onNodeWithTag("companion-chapter-bar-label").assertTextEquals("Chapter 2: The Pool")
        compose.onNodeWithContentDescription("Illustration 1, Chapter 2: The Pool")
            .assertIsDisplayed()
            .assertIsSelected()

        // Capture Walnut (DARK) counterparts.
        compose.runOnUiThread {
            currentChapter = "Chapter 1: The Rabbit"
            activeTheme = ThemeMode.DARK
        }
        DesignCapture.awaitDisplayed(compose, hasText(expectedSubtitle1))
        waitForWebPageLoaded()
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-ready-walnut",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book Ready in Walnut showing chapter match, nearby strip, and dark EPUB chapter",
            theme = ThemeMode.DARK,
            fixtureCase = "companion-book",
        )

        compose.onNodeWithContentDescription("Illustration overview").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Illustrations (5)"))
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-overview-walnut",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book illustration overview sheet in Walnut",
            theme = ThemeMode.DARK,
            fixtureCase = "companion-book",
        )
        compose.onNodeWithContentDescription("Close illustrations").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Illustrations (5)").fetchSemanticsNodes().isEmpty() }

        compose.onNodeWithContentDescription("Illustration 1, Chapter 1: The Rabbit").performClick()
        DesignCapture.awaitDisplayed(compose, hasTestTag("companion-image"))
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-image-walnut",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book full-screen illustration zoom view in Walnut",
            theme = ThemeMode.DARK,
            fixtureCase = "companion-book",
        )
    }

    @Test
    fun notFoundDisplaysMessageAlternativesAndRetry() {
        val mockServer = MockWebServer().apply { start() }
        server = mockServer
        val fetcher = CompanionFetcher { _, _ ->
            libGenTableHtml(
                listOf(
                    Triple("Alice's Adventures in Wonderland", "pdf", "11111111111111111111111111111111"),
                    Triple("Alice's Adventures in Wonderland Scans", "djvu", "22222222222222222222222222222222"),
                ),
            )
        }
        val repository = CompanionRepository(
            client = LibGenClient(fetcher, listOf(mockServer.url("/"))),
            downloader = CompanionDownloader(OkHttpClient()),
            store = CompanionStore(File(app.filesDir, "companion")),
        )
        val book = Book(
            id = "companion-ui-notfound",
            title = "Alice's Adventures in Wonderland",
            author = "Lewis Carroll",
        )
        var activeTheme by mutableStateOf(ThemeMode.LIGHT)

        compose.setContent {
            DesignComponent(activeTheme) {
                CompanionViewer(
                    repository = repository,
                    book = book,
                    audioChapterTitles = listOf("Chapter 1"),
                    currentChapterTitle = "Chapter 1",
                    onDismiss = {},
                )
            }
        }

        DesignCapture.awaitDisplayed(compose, hasText("No EPUB edition found on Library Genesis"))
        compose.onNodeWithText("Only other formats were found: pdf, djvu").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed()
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-notfound-parchment",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book NotFound state in Parchment with non-EPUB format hint and Try again",
            theme = ThemeMode.LIGHT,
            fixtureCase = "companion-book",
        )

        compose.runOnUiThread { activeTheme = ThemeMode.DARK }
        waitForSettledUi()
        DesignCapture.capture(
            rule = compose,
            name = "companion-notfound-walnut",
            ready = hasTestTag("companion-viewer"),
            readyState = "Companion book NotFound state in Walnut with non-EPUB format hint and Try again",
            theme = ThemeMode.DARK,
            fixtureCase = "companion-book",
        )
    }

    @Test
    fun downloadingDisplaysCandidateTitleAndProgress() {
        val mockServer = MockWebServer().apply { start() }
        server = mockServer
        val md5 = "abcdef0123456789abcdef0123456789"
        val candidateTitle = "Alice's Adventures in Wonderland (Deluxe Illustrated Edition)"
        val fetcher = CompanionFetcher { url, _ ->
            if (url.encodedPath == "/ads.php") {
                """<html><body><a href="/get.php?md5=$md5&amp;key=testkey">GET</a></body></html>"""
            } else {
                libGenTableHtml(listOf(Triple(candidateTitle, "epub", md5)))
            }
        }
        val started = CompletableDeferred<Unit>()
        val downloader = object : CompanionDownloader(OkHttpClient()) {
            override suspend fun download(url: HttpUrl, referer: HttpUrl?, into: File, onProgress: (Long, Long?) -> Unit) {
                onProgress(5_400_000L, 14_800_000L)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val repository = CompanionRepository(
            client = LibGenClient(fetcher, listOf(mockServer.url("/"))),
            downloader = downloader,
            store = CompanionStore(File(app.filesDir, "companion")),
        )
        val book = Book(
            id = "companion-ui-downloading",
            title = "Alice's Adventures in Wonderland",
            author = "Lewis Carroll",
        )
        var activeTheme by mutableStateOf(ThemeMode.LIGHT)

        try {
            compose.setContent {
                DesignComponent(activeTheme) {
                    CompanionViewer(
                        repository = repository,
                        book = book,
                        audioChapterTitles = listOf("Chapter 1"),
                        currentChapterTitle = "Chapter 1",
                        onDismiss = {},
                    )
                }
            }

            DesignCapture.awaitDisplayed(compose, hasText(candidateTitle))
            compose.onNodeWithText("5.4 MB of 14.8 MB").assertIsDisplayed()
            compose.onNodeWithText("Library Genesis can be slow (minutes for illustrated editions).").assertIsDisplayed()
            waitForSettledUi()
            DesignCapture.capture(
                rule = compose,
                name = "companion-downloading-parchment",
                ready = hasTestTag("companion-viewer"),
                readyState = "Companion book Downloading state in Parchment showing edition title and MB progress",
                theme = ThemeMode.LIGHT,
                fixtureCase = "companion-book",
            )

            compose.runOnUiThread { activeTheme = ThemeMode.DARK }
            waitForSettledUi()
            DesignCapture.capture(
                rule = compose,
                name = "companion-downloading-walnut",
                ready = hasTestTag("companion-viewer"),
                readyState = "Companion book Downloading state in Walnut showing edition title and MB progress",
                theme = ThemeMode.DARK,
                fixtureCase = "companion-book",
            )
        } finally {
            repository.clear(book.id)
        }
    }

    @Test
    fun playerToolbarOverflowExposesThreeItemsAndOpensCompanionViewer() = toolbarCompanion(false)

    @Test
    fun liveEmptyCachePlayerCompanion() {
        assumeTrue("Explicit live-provider probe only", InstrumentationRegistry.getArguments().getString("liveCompanion") == "true")
        toolbarCompanion(true)
    }

    private fun toolbarCompanion(live: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = app.preferences.state.value
        val audio = File(app.cacheDir, "companion-toolbar-${UUID.randomUUID()}.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input ->
            audio.outputStream().use { input.copyTo(it) }
        }
        val book = Book(
            id = if (live) "companion-toolbar-live-${UUID.randomUUID()}" else "companion-toolbar-book",
            title = if (live) InstrumentationRegistry.getArguments().getString("companionTitle") ?: "Alice's Adventures in Wonderland" else "Alice's Adventures in Wonderland",
            author = if (live) InstrumentationRegistry.getArguments().getString("companionAuthor") ?: "Lewis Carroll" else "Lewis Carroll",
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "Chapter 1: The Rabbit", 4_000)),
        )
        if (!live) {
        // Pre-seed cached companion model + EPUB so opening from the real player does not hit live LibGen.
        val epubBytes = syntheticIllustratedEpub()
        val store = CompanionStore(File(app.filesDir, "companion"))
        val dir = store.directory(book.id)
        val epubFile = File(dir, "book.epub").apply { writeBytes(epubBytes) }
        val analyzed = EpubAnalyzer.analyze(epubFile)
        val candidate = CompanionCandidate(
            title = "Alice's Adventures in Wonderland (Illustrated)",
            author = "Lewis Carroll",
            year = 2020,
            language = "English",
            extension = "epub",
            sizeBytes = epubBytes.size.toLong(),
            sizeText = "12 MB",
            md5 = "0123456789abcdef0123456789abcdef",
            illustratedQuery = true,
            score = 10,
        )
        store.save(
            book.id,
            CompanionModel(
                bookId = book.id,
                candidate = candidate,
                epub = analyzed,
                chapters = ChapterMatcher.match(listOf("Chapter 1: The Rabbit"), analyzed),
                alternatives = emptyList(),
            ),
        )

        }

        runBlocking { app.library.dao.save(book) }
        lateinit var connection: PlaybackConnection
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        compose.runOnUiThread {
            app.preferences.update(original.copy(autoSleep = false, shakeSnooze = false))
            app.sleep.cancel()
            app.sleep.setSleepMode(false)
            app.sleep.setSpeed(1f)
            connection = PlaybackConnection(app)
            future = MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync()
        }
        val controller = future.get(10, TimeUnit.SECONDS)
        try {
            compose.runOnUiThread {
                controller.repeatMode = Player.REPEAT_MODE_ALL
                connection.play(book)
            }
            compose.setContent {
                val state by connection.stable.collectAsState()
                var sheetOpen by remember { mutableStateOf(true) }
                AppTheme(ThemeMode.DARK) {
                    PlayerSheet(sheetOpen, { sheetOpen = false }, null) { motion, handle ->
                        PlayerPanel(
                            app = app,
                            connection = connection,
                            state = state,
                            book = book,
                            defaultSleepMinutes = 20,
                            onClose = { sheetOpen = false },
                            onMessage = {},
                            sheetMotion = motion,
                            dragHandle = handle,
                        )
                    }
                }
            }
            compose.waitUntil(10_000) {
                var ready = false
                compose.runOnUiThread { ready = controller.isPlaying && controller.currentPosition > 100 }
                ready
            }

            compose.onNodeWithTag("player-overflow").assertIsDisplayed()
            compose.onNodeWithContentDescription("More player options").performClick()
            compose.onNodeWithText("Companion book").assertIsDisplayed()
            compose.onNodeWithText("Listening history").assertIsDisplayed()
            compose.onNodeWithText("Player settings").assertIsDisplayed()

            compose.onNodeWithText("Companion book").performClick()
            DesignCapture.awaitDisplayed(compose, hasTestTag("companion-viewer"))
            compose.runOnUiThread { assertTrue("Playback continues underneath companion viewer", controller.isPlaying) }
            if (live) {
                compose.waitUntil(240_000) {
                    val state = app.companion.state(book.id)
                    state is CompanionState.Ready || state is CompanionState.Error || state is CompanionState.Unreachable || state is CompanionState.NotFound
                }
                val state = app.companion.state(book.id)
                if (state is CompanionState.Ready) waitForWebPageLoaded()
                println("LIVE_COMPANION_RESULT: ${book.title}: ${if (state is CompanionState.Ready) "Ready: ${state.model.candidate.title} / ${state.model.candidate.author} / ${state.model.candidate.md5}; documents=${state.model.epub.documents.size}; illustrations=${state.model.epub.illustrations.size}" else state}")
                DesignCapture.capture(compose, InstrumentationRegistry.getArguments().getString("companionCapture") ?: "companion-live-empty-cache", hasTestTag("companion-viewer"), "Live LibGen opened through player overflow with empty companion cache: ${state::class.simpleName}", ThemeMode.DARK, "companion-live")
                assertTrue("Live companion result: $state", state is CompanionState.Ready)
            } else {
                // Open the chapter plate from its nearby thumbnail during actual Media3 playback.
                val rabbit = "Illustration 1, Chapter 1: The Rabbit"
                DesignCapture.awaitDisplayed(compose, hasContentDescription(rabbit))
                compose.onNodeWithContentDescription(rabbit).performClick()
                val gallery = compose.onNodeWithTag("companion-image")
                gallery.performTouchInput { swipeLeft() }
                compose.onNodeWithText("Creatures gathered along the edge of the Pool of Tears").assertIsDisplayed()
                compose.onNodeWithText("Show in chapter").performClick()
                waitForWebPageLoaded()
                compose.onNodeWithTag("companion-chapter-bar-label").assertTextEquals("Chapter 2: The Pool")
                compose.runOnUiThread {
                    assertTrue("Playback continues after browsing illustrations", controller.isPlaying)
                }
            }
        } finally {
            app.companion.clear(book.id)
            compose.runOnUiThread {
                app.sleep.cancel()
                app.sleep.setSleepMode(false)
                app.sleep.setSpeed(1f)
                controller.repeatMode = Player.REPEAT_MODE_OFF
                connection.stop()
                connection.release()
                MediaController.releaseFuture(future)
                app.preferences.update(original)
            }
            runBlocking { app.library.dao.removeBook(book) }
            audio.delete()
        }
    }

    @Test
    fun sameDocumentFragmentsAndLinkedImagePreserveReaderPosition() = checkLinkedIllustrationGallery(multiple = false)

    @Test
    fun swipesFromRepeatedInlinePlateRespectReadingOrderBoundariesAndZoom() = checkLinkedIllustrationGallery(multiple = true)

    private fun checkLinkedIllustrationGallery(multiple: Boolean) {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val store = CompanionStore(File(app.filesDir, "companion"))
        val book = Book(id = "fragment-reader-fixture", title = "Reader fixture", author = "Fixture Author")
        val image = EpubIllustration("plate.png", "A linked plate", 0, if (multiple) 2 else 0,
            200, 200, IllustrationKind.ILLUSTRATION)
        val images = if (multiple) listOf(
            image.copy(alt = "First printing", orderInDoc = 0),
            image.copy(alt = "Printer ornament", orderInDoc = 1, kind = IllustrationKind.DECORATION),
            image,
            image.copy(href = "map.svg", alt = "River map", orderInDoc = 3),
        ) else listOf(image)
        val epub = EpubBook(book.title, book.author, null,
            listOf(EpubDocument("chapter.xhtml", "Reader fixture", 1000, false, false, images.map { it.href })),
            images, listOf(TocEntry("First", "chapter.xhtml", 0, "first"),
                TocEntry("Second", "chapter.xhtml", 0, "second")), true,
            mapOf("chapter.xhtml" to "application/xhtml+xml", "plate.png" to "image/png", "map.svg" to "image/svg+xml"))
        val file = File(store.directory(book.id), "book.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            val frontPlates = if (multiple) "<img src='plate.png' alt='First printing'><img src='plate.png' alt='Printer ornament'>" else ""
            val map = if (multiple) "<img src='map.svg' alt='River map'>" else ""
            entry("chapter.xhtml", ("<html><body><h1 id='first'>First</h1>$frontPlates" +
                "<p>Reader fixture text</p>".repeat(100) +
                "<h1 id='second'>Second</h1><a href='chapter.xhtml#first'><img src='plate.png' alt='A linked plate'></a>$map" +
                "<p>More reader fixture text</p>".repeat(100) + "</body></html>").toByteArray())
            val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            bitmap.recycle()
            entry("plate.png", bytes)
            if (multiple) entry("map.svg", """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200"><circle cx="100" cy="100" r="80" fill="blue"/></svg>""".toByteArray())
        }
        val candidate = CompanionCandidate(book.title, book.author, null, "en", "epub", file.length(), "", "fixture", false, 1)
        val chapters = listOf("First", "Second")
        store.save(CompanionModel(book.id, candidate, epub, ChapterMatcher.match(chapters, epub), emptyList()))
        val repository = CompanionRepository(LibGenClient(CompanionFetcher { _, _ -> error("Cached fixture must not search") }, emptyList()),
            CompanionDownloader(OkHttpClient()), store)
        var chapterIndex by mutableStateOf(0)
        compose.setContent {
            DesignComponent(ThemeMode.LIGHT) {
                CompanionViewer(repository, book, chapters, chapters[chapterIndex], chapterIndex, onDismiss = {})
            }
        }
        waitForWebPageLoaded()
        fun findWebView(view: android.view.View): android.webkit.WebView? {
            if (view is android.webkit.WebView) return view
            if (view is android.view.ViewGroup) for (index in 0 until view.childCount) {
                findWebView(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        lateinit var reader: android.webkit.WebView
        compose.runOnUiThread {
            reader = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOf { findWebView(it) }
        }
        fun script(expression: String): String {
            val result = java.util.concurrent.ArrayBlockingQueue<String>(1)
            compose.runOnUiThread { reader.evaluateJavascript(expression) { result.offer(it) } }
            return requireNotNull(result.poll(5, TimeUnit.SECONDS)) { "WebView expression did not complete" }
        }
        assertTrue(script("window.scrollY").toDouble() < 100)
        compose.runOnUiThread { chapterIndex = 1 }
        compose.waitUntil(10_000) { script("document.body.getAttribute('data-kvekk-scroll')") == "\"second\"" }
        waitForWebPageLoaded()
        compose.waitUntil(5_000) { script("window.scrollY").toDouble() > 500 }
        val before = script("window.scrollY").toDouble()
        // Generate a real touch at the rendered linked illustration's DOM bounds.
        val point = org.json.JSONArray(script("(function(){var r=document.querySelector('a img').getBoundingClientRect();return [r.left+r.width/2,r.top+r.height/2];})()"))
        compose.runOnUiThread {
            val scale = reader.resources.displayMetrics.density
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(now, now + if (action == android.view.MotionEvent.ACTION_UP) 50 else 0,
                    action, point.getDouble(0).toFloat() * scale, point.getDouble(1).toFloat() * scale, 0)
                reader.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        DesignCapture.awaitDisplayed(compose, hasTestTag("companion-image"))
        val gallery = compose.onNodeWithTag("companion-image")
        compose.onNodeWithText("A linked plate").assertIsDisplayed()
        gallery.performTouchInput { swipeRight() }
        if (multiple) {
            compose.onNodeWithText("First printing").assertIsDisplayed()
            gallery.performTouchInput { swipeRight() }
            compose.onNodeWithText("First printing").assertIsDisplayed()
            gallery.performTouchInput { swipeLeft() }
            compose.onNodeWithText("A linked plate").assertIsDisplayed()
            gallery.performTouchInput {
                down(0, center - Offset(width * 0.06f, 0f))
                down(1, center + Offset(width * 0.06f, 0f))
                for (step in 1..8) {
                    val delta = Offset(width * (0.06f + 0.02f * step), 0f)
                    updatePointerTo(0, center - delta)
                    updatePointerTo(1, center + delta)
                    move()
                }
                up(0)
                up(1)
            }
            gallery.performTouchInput { swipeLeft() }
            compose.onNodeWithText("A linked plate").assertIsDisplayed()
            gallery.performTouchInput { doubleClick(center) }
            gallery.performTouchInput { swipeLeft() }
            compose.onNodeWithText("River map").assertIsDisplayed()
            gallery.performTouchInput { swipeLeft() }
            compose.onNodeWithText("River map").assertIsDisplayed()
            gallery.performTouchInput { swipeRight() }
        } else {
            gallery.performTouchInput { swipeLeft() }
        }
        compose.onNodeWithText("A linked plate").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("companion-image").fetchSemanticsNodes().isEmpty() }
        assertTrue("Closing image preserves scroll", kotlin.math.abs(script("window.scrollY").toDouble() - before) <= 2)
        compose.runOnUiThread {
            assertTrue("Reader remains mounted", reader.isAttachedToWindow)
        }
    }

    private fun waitForWebPageLoaded() {
        compose.waitUntil(10_000) {
            compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Page loaded"))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForSettledUi() {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(350, 3_500)
    }

    private fun libGenTableHtml(rows: List<Triple<String, String, String>>): String {
        val body = rows.mapIndexed { index, (title, ext, md5) ->
            val id = 1000 + index
            """
            <tr>
                <td><a href="edition.php?id=$id" title="ID: $id">$title</a></td>
                <td>Lewis Carroll</td>
                <td></td>
                <td>2020</td>
                <td>English</td>
                <td>240</td>
                <td><a href="/file.php?id=$id">14.8 MB</a></td>
                <td>$ext</td>
                <td><a title="libgen" href="/ads.php?md5=$md5">Libgen</a></td>
            </tr>
            """.trimIndent()
        }.joinToString("\n")
        return "<html><body><table id=\"tablelibgen\">$body</table></body></html>"
    }

    private fun syntheticIllustratedEpub(): ByteArray {
        val coverPng = generatePlatePng(400, 600, 0xFFE9D8BE.toInt(), 0xFF7D3E1D.toInt(), motif = 0)
        val mapPng = generatePlatePng(600, 400, 0xFFEFE3CE.toInt(), 0xFF4F5D48.toInt(), motif = 1)
        val rabbitPng = generatePlatePng(500, 350, 0xFFF2E6D4.toInt(), 0xFF8A4B27.toInt(), motif = 2)
        val poolPng = generatePlatePng(500, 350, 0xFFE5EAE8.toInt(), 0xFF365B6D.toInt(), motif = 3)
        val appendixPng = generatePlatePng(500, 350, 0xFFECE0CC.toInt(), 0xFF5D4635.toInt(), motif = 4)

        val entries = linkedMapOf<String, ByteArray>(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                    <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0">
                    <metadata>
                        <dc:title>Alice's Adventures in Wonderland</dc:title>
                        <dc:creator>Lewis Carroll</dc:creator>
                    </metadata>
                    <manifest>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="cover-img" href="images/cover.png" media-type="image/png" properties="cover-image"/>
                        <item id="map-img" href="images/map.png" media-type="image/png"/>
                        <item id="ch1-img" href="images/rabbit.png" media-type="image/png"/>
                        <item id="ch2-img" href="images/pool.png" media-type="image/png"/>
                        <item id="app-img" href="images/appendix.png" media-type="image/png"/>
                        <item id="doc-cover" href="text/cover.xhtml" media-type="application/xhtml+xml"/>
                        <item id="doc-map" href="text/map.xhtml" media-type="application/xhtml+xml"/>
                        <item id="doc-ch1" href="text/chapter1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="doc-ch2" href="text/chapter2.xhtml" media-type="application/xhtml+xml"/>
                        <item id="doc-app" href="text/appendix.xhtml" media-type="application/xhtml+xml"/>
                    </manifest>
                    <spine>
                        <itemref idref="doc-cover"/>
                        <itemref idref="doc-map"/>
                        <itemref idref="doc-ch1"/>
                        <itemref idref="doc-ch2"/>
                        <itemref idref="doc-app"/>
                    </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/nav.xhtml" to """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <body>
                    <nav epub:type="toc" role="doc-toc">
                        <ol>
                            <li><a href="text/cover.xhtml">Cover</a></li>
                            <li><a href="text/map.xhtml">Map</a></li>
                            <li><a href="text/chapter1.xhtml">Chapter 1: The Rabbit</a></li>
                            <li><a href="text/chapter2.xhtml">Chapter 2: The Pool</a></li>
                            <li><a href="text/appendix.xhtml">Appendix</a></li>
                        </ol>
                    </nav>
                </body>
                </html>
            """.trimIndent().toByteArray(),
            "OEBPS/text/cover.xhtml" to """
                <html><head><title>Cover</title></head>
                <body><figure><img src="../images/cover.png" alt="Wonderland cover plate"/></figure></body></html>
            """.trimIndent().toByteArray(),
            "OEBPS/text/map.xhtml" to """
                <html><head><title>Map</title></head>
                <body>
                    <h1>Map</h1>
                    <figure>
                        <img src="../images/map.png" alt="Map of the Riverbank"/>
                        <figcaption>Map of the Riverbank and the Rabbit-Hole</figcaption>
                    </figure>
                </body></html>
            """.trimIndent().toByteArray(),
            "OEBPS/text/chapter1.xhtml" to """
                <html><head><title>Chapter 1: The Rabbit</title></head>
                <body>
                    <h1>Chapter 1: The Rabbit</h1>
                    <p>Alice was beginning to get very tired of sitting by her sister on the bank, and of having nothing to do: once or twice she had peeped into the book her sister was reading.</p>
                    <figure>
                        <img src="../images/rabbit.png" alt="The White Rabbit with a watch"/>
                        <figcaption>The White Rabbit checks his pocket watch by the hedge</figcaption>
                    </figure>
                    <p>There was nothing so very remarkable in that; nor did Alice think it so very much out of the way to hear the Rabbit say to itself, “Oh dear! Oh dear! I shall be late!”</p>
                </body></html>
            """.trimIndent().toByteArray(),
            "OEBPS/text/chapter2.xhtml" to """
                <html><head><title>Chapter 2: The Pool</title></head>
                <body>
                    <h1>Chapter 2: The Pool</h1>
                    <p>“Curiouser and curiouser!” cried Alice; now she was opening out like the largest telescope that ever was.</p>
                    <figure>
                        <img src="../images/pool.png" alt="The Pool of Tears"/>
                        <figcaption>Creatures gathered along the edge of the Pool of Tears</figcaption>
                    </figure>
                    <p>Soon her eye fell on a little glass box that was lying under the table: she opened it, and found in it a very small cake.</p>
                </body></html>
            """.trimIndent().toByteArray(),
            "OEBPS/text/appendix.xhtml" to """
                <html><head><title>Appendix</title></head>
                <body>
                    <h1>Appendix</h1>
                    <p>Notes on the original woodblock engravings prepared for the first illustrated printing.</p>
                    <figure>
                        <img src="../images/appendix.png" alt="Original woodblock study"/>
                        <figcaption>Original woodblock study from the 1865 manuscript</figcaption>
                    </figure>
                </body></html>
            """.trimIndent().toByteArray(),
            "OEBPS/images/cover.png" to coverPng,
            "OEBPS/images/map.png" to mapPng,
            "OEBPS/images/rabbit.png" to rabbitPng,
            "OEBPS/images/pool.png" to poolPng,
            "OEBPS/images/appendix.png" to appendixPng,
        )

        val mimetypeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        return ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zip ->
                val mimeEntry = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetypeBytes.size.toLong()
                    compressedSize = mimetypeBytes.size.toLong()
                    crc = CRC32().apply { update(mimetypeBytes) }.value
                }
                zip.putNextEntry(mimeEntry)
                zip.write(mimetypeBytes)
                zip.closeEntry()

                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            out.toByteArray()
        }
    }

    private fun generatePlatePng(width: Int, height: Int, paperArgb: Int, inkArgb: Int, motif: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(paperArgb)

        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkArgb
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkArgb
            style = Paint.Style.FILL
            alpha = 48
        }
        val inset = 24f
        canvas.drawRect(inset, inset, width - inset, height - inset, stroke)
        stroke.strokeWidth = 2.5f
        canvas.drawRect(inset + 12f, inset + 12f, width - inset - 12f, height - inset - 12f, stroke)

        val cx = width / 2f
        val cy = height / 2f
        when (motif) {
            0 -> {
                canvas.drawOval(RectF(cx - 110f, cy - 160f, cx + 110f, cy + 160f), fill)
                stroke.strokeWidth = 5f
                canvas.drawOval(RectF(cx - 110f, cy - 160f, cx + 110f, cy + 160f), stroke)
                canvas.drawCircle(cx, cy, 52f, stroke)
            }
            1 -> {
                stroke.strokeWidth = 4f
                canvas.drawLine(inset + 40f, cy + 40f, cx - 30f, cy - 20f, stroke)
                canvas.drawLine(cx - 30f, cy - 20f, cx + 80f, cy + 30f, stroke)
                canvas.drawLine(cx + 80f, cy + 30f, width - inset - 40f, cy - 45f, stroke)
                canvas.drawCircle(width - 110f, 110f, 36f, stroke)
                canvas.drawLine(width - 110f, 64f, width - 110f, 156f, stroke)
                canvas.drawLine(width - 156f, 110f, width - 64f, 110f, stroke)
            }
            2 -> {
                canvas.drawCircle(cx, cy, 88f, fill)
                stroke.strokeWidth = 5f
                canvas.drawCircle(cx, cy, 88f, stroke)
                canvas.drawLine(cx, cy, cx, cy - 54f, stroke)
                canvas.drawLine(cx, cy, cx + 38f, cy + 18f, stroke)
            }
            3 -> {
                for (r in listOf(42f, 78f, 116f, 154f)) {
                    canvas.drawOval(RectF(cx - r * 1.3f, cy - r * 0.65f, cx + r * 1.3f, cy + r * 0.65f), stroke)
                }
            }
            else -> {
                canvas.drawRect(cx - 120f, cy - 80f, cx + 120f, cy + 80f, fill)
                canvas.drawRect(cx - 120f, cy - 80f, cx + 120f, cy + 80f, stroke)
                canvas.drawLine(cx - 90f, cy - 30f, cx + 90f, cy - 30f, stroke)
                canvas.drawLine(cx - 90f, cy, cx + 90f, cy, stroke)
                canvas.drawLine(cx - 90f, cy + 30f, cx + 50f, cy + 30f, stroke)
            }
        }

        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }
}
