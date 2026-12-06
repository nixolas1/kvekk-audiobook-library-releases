@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.*
import app.mybooks.sources.*
import app.mybooks.support.SupportLinks
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.*
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Verification fixture for the player/library refinement batch (2026-11-14). Every case composes a whole native
 * screen with synthetic state (sample books, SAMPLE covers, injected sleep state, injected UriHandler). It is a
 * full-screen fixture, not app navigation, and nothing here plays audio.
 */
class PlayerLibraryRefinementsCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var app: AudiobookApp
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val density get() = app.resources.displayMetrics.density
    private var connection: PlaybackConnection? = null
    private val files = mutableListOf<File>()
    private var previousDisplay: Map<String, *>? = null
    private var previousReleases: String? = null
    private val fixtureCase = "player-library-refinements-20261114"
    private fun measure(name: String, json: JSONObject) = File(app.getExternalFilesDir(null), "design-captures").apply { mkdirs() }
        .resolve("$name-measure.json").writeText(json.toString(2))

    @Before fun setup() {
        app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa") { "Fixture requires the isolated QA package." }
        check(compose.activity.resources.configuration.fontScale == 1f)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val display = app.getSharedPreferences("library_display", 0)
        previousDisplay = display.all.toMap()
        display.edit().clear().putBoolean("series", true).putStringSet("excluded_source_ids", emptySet()).commit()
        val releases = app.getSharedPreferences("release-agenda-v1", 0)
        previousReleases = releases.getString("state", null)
        releases.edit().clear().commit()
    }

    @After fun cleanup() {
        if (app.packageName != "app.mybooks.redesignqa") return
        runCatching { compose.runOnUiThread { connection?.release() } }
        app.getSharedPreferences("release-agenda-v1", 0).edit().clear().apply { previousReleases?.let { putString("state", it) } }.commit()
        previousDisplay?.let { previous ->
            val editor = app.getSharedPreferences("library_display", 0).edit().clear()
            previous.forEach { (key, value) -> when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            } }
            editor.commit()
        }
        files.forEach { it.delete() }
    }

    // ---------------------------------------------------------------- player: active sleep stop marker

    private val chapterMs = 1_200_000L
    private val playerBook = Book(id = "refine-player", title = "The Gift of Loot: A Long Title for Listening", author = "Fixture Author",
        tracks = listOf(AudioTrack("file:///fixture/book.m4b", "book.m4b", durationMs = 3 * chapterMs)))
    private val chapters = listOf(AudioChapter("Chapter 1", 0, 0, chapterMs), AudioChapter("Chapter 2", 0, chapterMs, 2 * chapterMs), AudioChapter("Chapter 3", 0, 2 * chapterMs, 3 * chapterMs))
    // Thumb 300 s into chapter 2 (book 1,500 s). Seeded position, never played.
    private fun playerState(speed: Float = 1f) = PlaybackState(bookId = playerBook.id, title = playerBook.title, trackName = "book.m4b", positionMs = chapterMs + 300_000,
        durationMs = 3 * chapterMs, trackIndex = 0, chapters = chapters, currentChapterIndex = 1, seekable = true, speed = speed)

    @Suppress("UNCHECKED_CAST")
    private fun flows(): Pair<MutableStateFlow<PlaybackState>, MutableStateFlow<SleepState>> {
        val playback = PlaybackConnection::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(connection) as MutableStateFlow<PlaybackState>
        val sleep = SleepController::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(app.sleep) as MutableStateFlow<SleepState>
        return playback to sleep
    }

    private fun grab(): Bitmap {
        compose.waitForIdle()
        repeat(4) { instrumentation.waitForIdleSync(); Thread.sleep(120) }
        return requireNotNull(instrumentation.uiAutomation.takeScreenshot())
    }

    private fun lum(pixel: Int) = (0.2126 * AColor.red(pixel) + 0.7152 * AColor.green(pixel) + 0.0722 * AColor.blue(pixel))

    @Test fun sleepStopMarkOnPlayerTimeline() {
        compose.runOnUiThread { connection = PlaybackConnection(app, initialUiActive = false) }
        val (playback, sleep) = flows()
        val lastSession = LastSleepSession(playerBook.id, chapterMs + 60_000, chapterMs + 200_000, System.currentTimeMillis())
        compose.runOnIdle { playback.value = playerState(); sleep.value = SleepState() }
        val shownBook = mutableStateOf(playerBook)
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            PlayerPanel(app, requireNotNull(connection), playback.collectAsState().value, shownBook.value, 30, {}, {})
        } } } }
        val ready = hasContentDescription("Configure time display")
        DesignCapture.awaitDisplayed(compose, ready)
        val slider = compose.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.SetProgress)).onFirst()
        slider.assertIsDisplayed()
        val bounds = slider.fetchSemanticsNode().boundsInWindow
        val rowY = bounds.center.y.toInt()
        val baseline = grab()
        // Expected stop fraction inside chapter 2: thumb 300 s of 1,200 s => 0.25.
        class Case(val name: String, val speed: Float, val sleepState: SleepState, val expectDot: Float?, val expectFade: Boolean, val label: String, val state: PlaybackState? = null, val recoverEnd: Float? = null)
        val cases = listOf(
            Case("sleep-stop-minutes-1x", 1f, SleepState(remainingSeconds = 300, target = SleepTarget.Minutes(5)), 0.50f, true, "5 min left at 1x: stop 300 s ahead = 50% of chapter 2; opacity recovers over the next 60 s (5% of the chapter)", recoverEnd = 0.55f),
            Case("sleep-stop-minutes-2x", 2f, SleepState(remainingSeconds = 300, target = SleepTarget.Minutes(5)), 0.75f, true, "5 min left at 2x: 600 s of audio ahead = 75% of chapter 2; recovery spans 120 s of audio (10%)", recoverEnd = 0.85f),
            Case("sleep-stop-chapter-end", 1f, SleepState(remainingSeconds = 900, target = SleepTarget.ChapterEnd(2 * chapterMs), chapterEndPositionMs = 2 * chapterMs, chapterRemainingSeconds = 900), 1f, true, "End-of-chapter timer: stop at chapter 2 right edge; the recovery lies beyond the timeline and is clipped", recoverEnd = 1f),
            Case("sleep-stop-offscreen", 1f, SleepState(remainingSeconds = 1800, target = SleepTarget.Minutes(30)), null, true, "30 min at 1x: stop is past chapter 2, fade runs to the edge, no dot"),
            Case("sleep-stop-unknown-duration", 1f, SleepState(remainingSeconds = 300, target = SleepTarget.Minutes(5)), null, false, "Unknown file length: no marker can be projected",
                state = PlaybackState(bookId = "refine-unknown", title = "Unknown length", trackName = "stream", positionMs = 0, durationMs = 0, trackIndex = 0, seekable = false)),
            Case("sleep-ended-session", 1f, SleepState(expired = true, lastSession = lastSession), null, true, "Timer ended: played-segment fade remains, no stop dot"),
        )
        val results = JSONObject()
        cases.forEach { c ->
            val book = if (c.state != null) playerBook.copy(id = "refine-unknown", title = "Unknown length", tracks = listOf(AudioTrack("https://audio.example.org/x.m4b", "stream", durationMs = 0))) else playerBook
            compose.runOnIdle { shownBook.value = book; playback.value = c.state ?: playerState(c.speed); sleep.value = c.sleepState }
            val shot = grab()
            val width = bounds.width.toInt(); val left = bounds.left.toInt()
            var dotX = -1; var dotDelta = 0.0; var fadeMin = Int.MAX_VALUE; var fadeMax = -1
            // Mean luminance change against the no-timer baseline over a fraction window of the track (negative = faded).
            fun deltaAt(fraction: Float): Double { val x = (left + width * fraction).toInt().coerceIn(left, left + width - 1)
                return (-1..1).sumOf { dy -> lum(shot.getPixel(x, rowY + dy)) - lum(baseline.getPixel(x, rowY + dy)) } / 3 }
            if (c.state == null) for (x in left until left + width) {
                val delta = (-1..1).sumOf { dy -> lum(shot.getPixel(x, rowY + dy)) - lum(baseline.getPixel(x, rowY + dy)) } / 3
                if (delta > dotDelta) { dotDelta = delta; dotX = x }
                if (delta < -8) { fadeMin = minOf(fadeMin, x); fadeMax = maxOf(fadeMax, x) }
            }
            val probes = if (c.state == null && c.expectDot != null && c.recoverEnd != null && c.expectDot < 1f)
                Triple(deltaAt(c.expectDot + 0.012f), deltaAt((c.expectDot + c.recoverEnd) / 2), deltaAt(c.recoverEnd + 0.03f)) else null
            val measured = if (dotDelta >= 30) (dotX - left).toFloat() / width else null
            results.put(c.name, JSONObject().put("label", c.label).put("speed", c.speed)
                .put("dotFraction", measured?.toDouble() ?: JSONObject.NULL).put("dotLumaGain", dotDelta)
                .put("fadeFromFraction", if (fadeMax >= 0) (fadeMin - left).toDouble() / width else JSONObject.NULL)
                .put("fadeToFraction", if (fadeMax >= 0) (fadeMax - left).toDouble() / width else JSONObject.NULL))
            shot.recycle(); measure("sleep-stop-marks", results)
            DesignCapture.capture(compose, c.name, ready, "Synthetic player state (not playing). ${c.label}. Layout probe: dot=${measured ?: "none"}", ThemeMode.DARK, fixtureCase, "full-screen")
            if (c.state == null) {
                if (c.expectDot != null) {
                    Assert.assertNotNull("${c.name}: expected a stop dot", measured)
                    // Chapter-end dot is clamped 4dp inside the 100% edge.
                    val tolerance = if (c.expectDot >= 1f) 0.06f else 0.03f
                    Assert.assertEquals("${c.name} dot fraction", c.expectDot, measured!!, tolerance)
                } else Assert.assertNull("${c.name}: no dot expected, measured $measured", measured)
                Assert.assertEquals("${c.name} fade present", c.expectFade, fadeMax >= 0)
                if (probes != null && c.expectDot != null && c.recoverEnd != null) {
                    // Opacity is continuous across the stop: faded just after the dot, back to normal at the end of the minute.
                    val (after, mid, clear) = probes
                    results.getJSONObject(c.name).put("deltaJustAfterStop", after).put("deltaMidRecovery", mid).put("deltaAfterRecovery", clear)
                    Assert.assertTrue("${c.name}: far side must be faded right after the stop ($after)", after < -8)
                    Assert.assertTrue("${c.name}: opacity must be recovering ($after -> $mid)", mid > after + 2)
                    Assert.assertTrue("${c.name}: normal opacity after one minute ($clear)", clear > -4)
                    Assert.assertTrue("${c.name}: fade runs past the dot (to ${(fadeMax - left).toFloat() / width})", (fadeMax - left).toFloat() / width > c.expectDot + 0.015f)
                }
                if (c.name == "sleep-stop-chapter-end") Assert.assertTrue("chapter-end fade reaches the timeline edge", (fadeMax - left).toFloat() / width > 0.93f)
            }
        }
        measure("sleep-stop-marks", results)
        baseline.recycle()
    }

    // ---------------------------------------------------------------- library: mini player lift + continue listening

    private fun cover(name: String, color: Int): String {
        val file = File(app.cacheDir, "refine-cover-$name.png").also(files::add)
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(color)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = AColor.WHITE; textSize = 24f }
        canvas.drawText("SAMPLE", 24f, 48f, paint); canvas.drawText(name, 24f, 88f, paint)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file.toURI().toString()
    }

    private fun libraryBooks(): List<Book> {
        val a = cover("A", AColor.rgb(111, 81, 62)); val b = cover("B", AColor.rgb(83, 91, 75)); val c = cover("C", AColor.rgb(70, 80, 120))
        fun audio(id: String, title: String, position: Long, cover: String, played: Long = 0) = Book(id = id, title = title, author = "Fixture Author", coverUrl = cover, addedAt = 1000,
            lastPlayedAt = played, positionMs = position, tracks = listOf(AudioTrack("file:///fixture/$id.m4b", "$id.m4b", durationMs = 36_000_000, sizeBytes = 820_000_000)))
        return listOf(audio("current", "Currently listening to a long audiobook title", 9_000_000, a, 100), audio("other", "Another book in progress", 18_000_000, b, 90),
            audio("third", "A third book in progress", 3_000_000, c, 80)) +
            (1..14).map { audio("filler$it", "Sample library book number $it", 0, listOf(a, b, c)[it % 3]) }
    }

    private var miniBounds = androidx.compose.ui.geometry.Rect.Zero
    @Composable private fun LibraryShell(books: List<Book>) {
        var sort by remember { mutableStateOf(LibrarySort.ADDED) }
        var descending by remember { mutableStateOf(true) }
        val current = books.firstOrNull { it.hasAudio }
        Scaffold(topBar = { LibraryTopBar(false, {}, {}) }, bottomBar = {
            Column {
                if (current != null) MiniPlayer(PlaybackState(bookId = current.id, title = current.title, positionMs = current.positionMs, trackIndex = 0, durationMs = 36_000_000),
                    current, onClick = {}, onToggle = {}, onContainerBounds = { miniBounds = it })
                NavigationBar {
                    listOf("Library" to Icons.AutoMirrored.Rounded.MenuBook, "Discover" to Icons.Rounded.Explore, "Profile" to Icons.Rounded.PersonOutline).forEach { (label, icon) ->
                        NavigationBarItem(selected = label == "Library", onClick = {}, icon = { Icon(icon, null) }, label = { Text(label) })
                    }
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                LibraryFilters(false, 0, "All", {}, {})
                LibraryScreen(books = books, follows = emptyList(), sort = sort, onSort = { sort = it; descending = it.defaultDescending }, onBook = {}, onPlay = {},
                    filter = "All", query = "", onClearQuery = {}, onShowAll = {}, onDiscover = {}, onUnfollow = {}, onBrowseFollow = {}, onBrowseSeries = { _, _ -> },
                    onLibraryAction = { _, _ -> }, currentBookId = current?.id, descending = descending, onDirection = { descending = it })
            }
        }
    }

    @Test fun miniPlayerLiftAndContinueListeningScrollsAway() {
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", false).commit()
        val books = libraryBooks()
        val theme = mutableStateOf(ThemeMode.BLACK)
        compose.setContent { AppTheme(theme.value) { Surface(Modifier.fillMaxSize()) { LibraryShell(books) } } }
        val label = "Synthetic library (3 in progress + 14 filler, SAMPLE covers) with a paused MiniPlayer in a fixture shell using native Library/navigation components"
        DesignCapture.awaitDisplayed(compose, hasText("Continue listening"))
        compose.onNodeWithText("Continue listening").assertIsDisplayed()
        val miniProbe = JSONObject()
        listOf(ThemeMode.BLACK to "black", ThemeMode.DARK to "dark").forEach { (mode, suffix) ->
            compose.runOnIdle { theme.value = mode }
            DesignCapture.awaitDisplayed(compose, hasText("Continue listening"))
            DesignCapture.capture(compose, "library-top-$suffix", hasText("Continue listening"), "$label; theme $mode; list at top", mode, fixtureCase, "full-screen")
            val shot = grab()
            val box = miniBounds
            val inset = (6 * density).toInt()
            val mini = shot.getPixel((box.left + inset).toInt(), (box.top + box.height / 2).toInt())
            val above = shot.getPixel((box.left + inset).toInt(), (box.top - 6 * density).toInt().coerceAtLeast(0))
            val below = shot.getPixel((box.left + inset).toInt(), (box.bottom + 6 * density).toInt().coerceAtMost(shot.height - 1))
            miniProbe.put(suffix, JSONObject().put("miniRgb", "%d,%d,%d".format(AColor.red(mini), AColor.green(mini), AColor.blue(mini)))
                .put("aboveRgb", "%d,%d,%d".format(AColor.red(above), AColor.green(above), AColor.blue(above)))
                .put("belowRgb", "%d,%d,%d".format(AColor.red(below), AColor.green(below), AColor.blue(below)))
                .put("miniBoundsDp", "%.0f,%.0f %.0fx%.0f".format(box.left / density, box.top / density, box.width / density, box.height / density)))
            if (mode == ThemeMode.BLACK) {
                Assert.assertNotEquals("Mini player must not be pure black in OLED", AColor.BLACK, mini)
                Assert.assertEquals("Library background above the mini stays pure black", 0, above and 0xFFFFFF)
                Assert.assertTrue("Mini lift must be visible: luma ${lum(mini)}", lum(mini) >= 12)
            }
            shot.recycle()
        }
        measure("mini-player-lift", miniProbe)
        compose.runOnIdle { theme.value = ThemeMode.BLACK }
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(18)
        compose.waitForIdle()
        compose.onAllNodesWithText("Continue listening").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Continue Currently listening to a long audiobook title").assertCountEquals(0)
        
        DesignCapture.capture(compose, "library-scrolled-black", hasText("Sample library book number", substring = true), "$label; theme BLACK; scrolled to the end — Continue listening has scrolled off (no pinned header)", ThemeMode.BLACK, fixtureCase, "full-screen")
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(0)
        compose.onNodeWithText("Continue listening").assertIsDisplayed()
    }

    @Test fun freshEmptyLibraryBlack() {
        compose.setContent { AppTheme(ThemeMode.BLACK) { Surface(Modifier.fillMaxSize()) { LibraryShell(emptyList()) } } }
        DesignCapture.capture(compose, "library-fresh-black", hasText("Browse books"), "Fresh/empty synthetic library in the fixture shell (no mini player, no Continue shelf)", ThemeMode.BLACK, fixtureCase, "full-screen")
        compose.onAllNodesWithText("Continue listening").assertCountEquals(0)
    }

    // ---------------------------------------------------------------- Later upcoming cards

    private fun art(name: String): String {
        val file = File(app.cacheDir, "refine-release-$name").also(files::add)
        instrumentation.context.assets.open("release-fixtures/$name").use { input -> file.outputStream().use(input::copyTo) }
        return file.toURI().toString()
    }

    /** The cover fallback also draws the title; the real title is the rightmost match. */
    private fun titleBounds(title: String) = compose.onAllNodesWithText(title, useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.boundsInRoot.left }.boundsInRoot

    private fun showAgenda(candidates: List<CatalogBook>) {
        val discoveryState = DiscoveryHomeState()
        compose.setContent {
            AppTheme(ThemeMode.DARK) {
                CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                    Scaffold(topBar = { if (!discoveryState.agendaVisible) TopAppBar(title = { Text("Discover") }) }, bottomBar = {
                        NavigationBar { listOf("Library", "Discover", "Profile").forEach { l -> NavigationBarItem(l == "Discover", {}, icon = { Text(l) }) } }
                    }) { padding ->
                        Column(Modifier.fillMaxSize().padding(padding)) {
                            Text("Sample titles, dates and artwork · offline fixture", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.labelSmall)
                            DiscoveryHome(app, listOf(SourceInfo("audible", "Audible", "Fixture", true)), emptyList(), listOf(Follow("author", "Sample Author")),
                                retainedState = discoveryState, onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                                loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(candidates, System.currentTimeMillis()) },
                                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
                        }
                    }
                }
            }
        }
        val entry = hasText("See agenda") and hasClickAction()
        DesignCapture.awaitDisplayed(compose, entry)
        compose.onNode(entry).performClick()
        candidates.take(2).forEach { DesignCapture.awaitDisplayed(compose, hasContentDescription("Remind me about ${it.title}")) }
    }

    @Test fun laterUpcomingCardsAreCompactAndMatchFeatured() {
        val today = LocalDate.now()
        val wave = art("wave.jpg"); val almond = art("almond.jpg")
        val candidates = listOf(
            CatalogBook("audible", "r1", "A Harbour of Stars", "Sample Author", series = "The Lantern Coast #4", releaseDate = today.plusDays(4).toString(), coverUrl = wave, sourceUrl = "https://www.audible.com/pd/r1"),
            CatalogBook("audible", "r2", "The Glass Orchard", "Sample Author", releaseDate = today.plusDays(11).toString(), coverUrl = almond, sourceUrl = "https://www.audible.com/pd/r2"),
            CatalogBook("audible", "r3", "The Lantern Coast: A Harbour of Stars Beyond the Last Familiar Shore and Further", "Sample Author", series = "The Lantern Coast #5", releaseDate = today.plusDays(40).toString(), coverUrl = wave, sourceUrl = "https://www.audible.com/pd/r3"),
            CatalogBook("audible", "r4", "Winter Without End", "Sample Author", releaseDate = today.plusMonths(7).toString(), coverUrl = almond, sourceUrl = "https://www.audible.com/pd/r4"),
        )
        showAgenda(candidates)
        fun heightDp(title: String) = compose.onNodeWithContentDescription("Open details for $title").fetchSemanticsNode().boundsInRoot.height / density
        val featured = heightDp("A Harbour of Stars"); val later = heightDp("The Glass Orchard")
        val bell = compose.onNodeWithContentDescription("Remind me about The Glass Orchard").fetchSemanticsNode().boundsInRoot
        val result = JSONObject().put("featuredHeightDp", featured.toDouble()).put("laterHeightDp", later.toDouble()).put("ratio", (later / featured).toDouble())
            .put("laterBellTargetDp", "%.0fx%.0f".format(bell.width / density, bell.height / density))
        compose.onNodeWithContentDescription("Open details for The Glass Orchard").assertHasClickAction()
        // Featured: countdown left, "Nov 18th" centred beside the bell. Compact keeps one "11 days · Nov 25th" line.
        val locale = java.util.Locale.getDefault()
        val featuredDate = releaseShortDate(today.plusDays(4), today, locale)
        val expectCompact = "11 days · " + releaseShortDate(today.plusDays(11), today, locale)
        result.put("featuredDate", featuredDate).put("compactDateLine", expectCompact)
        val leadNode = compose.onNodeWithText("4 days", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val dateNode = compose.onNodeWithText(featuredDate, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText(expectCompact, useUnmergedTree = true).assertIsDisplayed()
        val titleNode = titleBounds("A Harbour of Stars")
        val seriesNode = compose.onNodeWithText("The Lantern Coast #4", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val authorNode = compose.onAllNodesWithText("Sample Author", useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot
        val bellNode = compose.onNodeWithContentDescription("Remind me about A Harbour of Stars").fetchSemanticsNode().boundsInRoot
        Assert.assertTrue("date sits left of the bell on its row: date=$dateNode bell=$bellNode", dateNode.center.y in bellNode.top..bellNode.bottom && dateNode.right <= bellNode.left)
        Assert.assertTrue("at least 12dp between date and bell", (bellNode.left - dateNode.right) / density >= 11.5f)
        Assert.assertTrue("countdown stays left of the date on one row", leadNode.right < dateNode.left && kotlin.math.abs(leadNode.bottom - dateNode.bottom) / density < 12f)
        result.put("dateToBellGapDp", ((bellNode.left - dateNode.right) / density).toDouble())
        Assert.assertTrue("title sits below the date/bell row", titleNode.top >= bellNode.bottom - 1f)
        Assert.assertTrue("series above author on separate lines", seriesNode.bottom <= authorNode.top + 1f && titleNode.bottom <= seriesNode.top + 1f)
        compose.onAllNodesWithText("The Lantern Coast #4 · Sample Author", useUnmergedTree = true).assertCountEquals(0)
        // Bells sit in the top-right corner of every upcoming card (12dp from the top, 16dp from the right), never centred.
        fun cornerOf(title: String): Pair<Float, Float> {
            val card = compose.onNodeWithContentDescription("Open details for $title").fetchSemanticsNode().boundsInRoot
            val b = compose.onNodeWithContentDescription("Remind me about $title").fetchSemanticsNode().boundsInRoot
            return (b.top - card.top) / density to (card.right - b.right) / density
        }
        val (featuredTop, featuredRight) = cornerOf("A Harbour of Stars"); val (laterTop, laterRight) = cornerOf("The Glass Orchard")
        result.put("featuredBellInsetTopRightDp", "%.1f,%.1f".format(featuredTop, featuredRight)).put("laterBellInsetTopRightDp", "%.1f,%.1f".format(laterTop, laterRight))
        listOf(featuredTop, laterTop).forEach { Assert.assertEquals("bell top inset", 12f, it, 1f) }
        listOf(featuredRight, laterRight).forEach { Assert.assertEquals("bell right inset", 16f, it, 1f) }
        compose.onAllNodesWithContentDescription("Options for A Harbour of Stars").assertCountEquals(1)
        val featuredCard = compose.onNodeWithContentDescription("Open details for A Harbour of Stars").fetchSemanticsNode().boundsInRoot
        val featuredMenu = compose.onNodeWithContentDescription("Options for A Harbour of Stars").fetchSemanticsNode().boundsInRoot
        val reason = compose.onNodeWithText("Following", substring = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        result.put("featuredOverflowFromCardBottomDp", (featuredCard.bottom - featuredMenu.bottom) / density.toDouble())
            .put("featuredReasonBottomMinusOverflowDotsBottomDp", ((reason.bottom) - (featuredMenu.top + featuredMenu.height * (32f / 48f))) / density.toDouble())
        Assert.assertTrue("Overflow stays at the lower right", featuredMenu.center.x > featuredCard.center.x && featuredMenu.center.y > featuredCard.center.y + featuredCard.height * 0.3f)
        Assert.assertTrue("Reason sits at the bottom, not centred on the overflow target", reason.bottom > featuredMenu.center.y)
        Assert.assertTrue("Later card ($later dp) should stay clearly more compact than featured ($featured dp)", later in featured * 0.4f..featured * 0.75f)
        Assert.assertTrue("Reminder target keeps >= 48dp", bell.width / density >= 47.5f && bell.height / density >= 47.5f)
        DesignCapture.capture(compose, "releases-later-compact-dark", hasContentDescription("Open details for The Glass Orchard"),
            "Synthetic Releases agenda via the real Discover entry in a fixture shell: featured card + compact Later cards (sample titles/dates/artwork, offline). featured=%.0fdp later=%.0fdp".format(featured, later), ThemeMode.DARK, fixtureCase, "full-screen")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Winter Without End"))
        val longTitle = "The Lantern Coast: A Harbour of Stars Beyond the Last Familiar Shore and Further"
        val longHeight = runCatching { heightDp(longTitle) }.getOrNull()
        result.put("longTitleCardHeightDp", longHeight?.toDouble() ?: JSONObject.NULL)
        measure("releases-card-heights", result)
        DesignCapture.capture(compose, "releases-later-long-title-dark", hasContentDescription("Open details for Winter Without End"),
            "Same fixture scrolled to later cards incl. a long 3-line-title card and a months-away card; long-title card height=${longHeight ?: "offscreen"}dp", ThemeMode.DARK, fixtureCase, "full-screen")
    }

    // ---------------------------------------------------------------- Sources end CTA

    @Test fun sourcesEndCtaOpensSourceRequestIssues() {
        val sources = listOf(SourceInfo("goodreads", "Goodreads", "Syncs ratings and shelves", true), SourceInfo("audible", "Audible", "Audiobooks from Audible", true),
            SourceInfo("no.deichman.libby", "Libby · Fixture Library", "Borrow audiobooks from your library", false))
        val opened = mutableListOf<String>()
        var fail by mutableStateOf(false)
        val handler = object : UriHandler { override fun openUri(uri: String) { opened += uri; if (fail) error("no browser") } }
        compose.setContent { AppTheme(ThemeMode.BLACK) { CompositionLocalProvider(LocalUriHandler provides handler) { Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = { TopAppBar(title = { Text("Sources") }) }, bottomBar = {
                NavigationBar { listOf("Library", "Discover", "Profile").forEach { l -> NavigationBarItem(l == "Profile", {}, icon = { Text(l) }) } }
            }) { padding -> Box(Modifier.padding(padding)) {
                SourcesScreen(sources, emptyList(), enabledSources = sources.map { it.id }.toSet(), onEnabled = { _, _ -> }, nativeUi = emptyMap(), sourceKinds = emptyMap(), onManage = {},
                    canChooseLibbyLibrary = true, onChooseLibbyLibrary = {}, onLibbyLoans = {}, libbyConnected = false, onSignIn = {}, onSignOut = {}, onSyncAudible = {},
                    publicLibrarySources = emptySet(), onPublicLibrary = {}, onMarketplace = {}, onInstall = {}, onRemove = {})
            } }
        } } } }
        val cta = hasContentDescription("Request a source on GitHub") and hasClickAction()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(cta)
        compose.onNodeWithText("Missing a source?").assertIsDisplayed()
        compose.onNodeWithText("See or add requests on GitHub.").assertIsDisplayed()
        compose.onAllNodesWithText("passwords", substring = true).assertCountEquals(0)
        val node = compose.onNode(cta).fetchSemanticsNode(); val box = node.touchBoundsInRoot; val visual = node.boundsInRoot
        measure("sources-cta", JSONObject().put("ctaTouchTargetDp", "%.0fx%.0f".format(box.width / density, box.height / density)).put("ctaVisualDp", "%.0fx%.0f".format(visual.width / density, visual.height / density)).put("expectedUri", SupportLinks.SOURCE_REQUESTS_URL))
        Assert.assertTrue("CTA target >= 48dp tall", box.height / density >= 47.5f)
        DesignCapture.capture(compose, "sources-request-cta-black", cta, "Synthetic Sources list (3 fixture sources, not signed in) in a fixture shell with the native SourcesScreen scrolled to its end; UriHandler is recorded, no browser opens", ThemeMode.BLACK, fixtureCase, "full-screen")
        compose.onNode(cta).performClick()
        compose.runOnIdle { Assert.assertEquals(listOf(SupportLinks.SOURCE_REQUESTS_URL), opened) }
        val uri = android.net.Uri.parse(opened.single())
        Assert.assertEquals("https", uri.scheme); Assert.assertEquals("github.com", uri.host)
        Assert.assertEquals("/nixolas1/kvekk-audiobook-library-releases/issues", uri.path)
        Assert.assertEquals("is:issue label:source-request", uri.getQueryParameter("q"))
        compose.onAllNodesWithText("Couldn't open a browser", substring = true).assertCountEquals(0)
        fail = true
        compose.onNode(cta).performClick()
        compose.onNodeWithText("Couldn't open a browser", substring = true).assertIsDisplayed()
        DesignCapture.capture(compose, "sources-request-cta-failure-black", hasText("Couldn't open a browser", substring = true), "Same fixture after the injected UriHandler throws: inline fallback shows the public repository URL", ThemeMode.BLACK, fixtureCase, "full-screen")
    }

    @Test fun featuredLongTitleKeepsDateBellAndBylineSeparate() {
        val today = LocalDate.now()
        val wave = art("wave.jpg"); val almond = art("almond.jpg")
        val title = "The Lantern Coast: A Harbour of Stars Beyond the Last Familiar Shore and Further"
        showAgenda(listOf(
            CatalogBook("audible", "l1", title, "Sample Author", series = "The Lantern Coast #5", releaseDate = today.plusDays(4).toString(), coverUrl = wave, sourceUrl = "https://www.audible.com/pd/l1"),
            CatalogBook("audible", "l2", "The Glass Orchard", "Sample Author", releaseDate = today.plusDays(11).toString(), coverUrl = almond, sourceUrl = "https://www.audible.com/pd/l2")))
        val card = compose.onNodeWithContentDescription("Open details for $title").fetchSemanticsNode().boundsInRoot
        val bell = compose.onNodeWithContentDescription("Remind me about $title").fetchSemanticsNode().boundsInRoot
        val titleBox = titleBounds(title)
        val menu = compose.onNodeWithContentDescription("Options for $title").fetchSemanticsNode().boundsInRoot
        val reason = compose.onNodeWithText("Following", substring = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        Assert.assertTrue("long title stays below bell row and above footer: title=$titleBox bell=$bell menu=$menu card=$card", titleBox.top >= bell.bottom - 1f && titleBox.bottom <= menu.top + 1f)
        Assert.assertTrue("bell/overflow stay at their inset corners", (card.right - bell.right) / density in 15f..17f && menu.center.y > card.center.y)
        Assert.assertTrue("reason stays bottom-left", reason.left < card.center.x && reason.bottom > menu.center.y)
        measure("releases-featured-long-title", JSONObject().put("cardHeightDp", card.height / density.toDouble()).put("titleLines", titleBox.height / density.toDouble()))
        DesignCapture.capture(compose, "releases-featured-long-title-dark", hasContentDescription("Open details for $title"),
            "Synthetic Releases agenda: featured selected-B card with a long title (sample titles/dates/artwork, offline).", ThemeMode.DARK, fixtureCase, "full-screen")
    }
}
