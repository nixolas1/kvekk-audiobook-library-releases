@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.MainActivity
import app.mybooks.sources.audible.AudibleMarkets
import app.mybooks.releases.ReleaseAlarmReceiver
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import java.io.File
import java.time.LocalDate
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.ConcurrentLinkedQueue
import android.view.accessibility.AccessibilityEvent

/** Synthetic recording evidence + public-domain artwork, through the real Discover entry and detail. */
class ReleaseAgendaJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var previousState: String? = null
    private var initialized = false
    private val today = LocalDate.now()
    private val fixtureFollow = Follow("author", "Sample Author")
    private fun copyArt(name: String): String {
        val file = File(app.cacheDir, "release-fixture-$name")
        InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/$name").use { input -> file.outputStream().use(input::copyTo) }
        return file.toURI().toString()
    }
    private fun books() = listOf(
        CatalogBook("audible", "sample-harbour", "A Harbour of Stars", "Sample Author", series = "The Lantern Coast #4", releaseDate = today.plusDays(4).toString(), coverUrl = copyArt("wave.jpg"), sourceUrl = "https://www.audible.com/pd/sample-harbour"),
        CatalogBook("audible", "sample-orchard", "The Glass Orchard", "Sample Author", releaseDate = today.plusDays(11).toString(), coverUrl = copyArt("almond.jpg"), sourceUrl = "https://www.audible.com/pd/sample-orchard"),
        CatalogBook("audible", "sample-past", "The Previous Voyage", "Sample Author", releaseDate = today.minusDays(3).toString(), sourceUrl = "https://www.audible.com/pd/sample-past"),
    )
    private fun setup(): List<CatalogBook> {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.libbydesignqa", "app.mybooks.dialqa"))
        val prefs = app.getSharedPreferences("release-agenda-v1", 0)
        previousState = prefs.getString("state", null)
        initialized = true
        prefs.edit().clear().commit()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        return books()
    }
    @After fun restore() {
        if (initialized) app.getSharedPreferences("release-agenda-v1", 0).edit().clear().apply { previousState?.let { putString("state", it) } }.commit()
    }
    @Composable private fun Fixture(mode: ThemeMode, candidates: List<CatalogBook>) {
        val discoveryState = remember { DiscoveryHomeState() }
        AppTheme(mode) {
            CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(emptyList(), emptyMap(), 0) }) {
                Scaffold(topBar = { if (!discoveryState.agendaVisible) TopAppBar(title = { Text("Discover") }) }, bottomBar = {
                    NavigationBar { listOf("Library", "Discover", "Profile").forEach { label -> NavigationBarItem(label == "Discover", {}, icon = { Text(label) }) } }
                }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        Text("Sample titles, dates and artwork · offline fixture", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.labelSmall)
                        DiscoveryHome(app, listOf(SourceInfo("audible", "Audible", "Fixture", true)), emptyList(), listOf(fixtureFollow),
                            retainedState = discoveryState, onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                            loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(candidates, System.currentTimeMillis()) },
                            loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
                    }
                }
            }
        }
    }
    private fun openAgenda() {
        val entry = hasText("See agenda") and hasClickAction()
        DesignCapture.awaitDisplayed(compose, entry)
        compose.onNode(entry).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Releases"))
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Remind me about A Harbour of Stars"))
    }
    private fun recordCompactCard(title: String, name: String) {
        val bounds = compose.onNodeWithContentDescription("Open details for $title").fetchSemanticsNode().boundsInRoot
        val heightDp = bounds.height / app.resources.displayMetrics.density
        assertTrue("Featured card must stay compact at normal text size: $heightDp dp", heightDp <= 300f)
        File(app.getExternalFilesDir(null), "$name-layout.json").writeText(org.json.JSONObject().put("heightDp", heightDp).put("heightPx", bounds.height).put("widthPx", bounds.width).toString(2))
    }
    @Test fun featuredUpcomingKeepsNotificationSeparateFromDetailsAndConfirmsOnlyActivation() {
        val candidates = setup().take(2)
        val events = ConcurrentLinkedQueue<String>()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        automation.serviceInfo = automation.serviceInfo.apply { eventTypes = AccessibilityEvent.TYPES_ALL_MASK }
        automation.setOnAccessibilityEventListener { event ->
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) events.addAll(event.text.map { it.toString() })
        }
        try {
            compose.setContent { Fixture(ThemeMode.LIGHT, candidates) }
            val action = "Remind me about A Harbour of Stars"
            DesignCapture.awaitDisplayed(compose, hasContentDescription(action))
            recordCompactCard("A Harbour of Stars", "coming-up-featured-light")
            DesignCapture.capture(compose, "coming-up-featured-light", hasText("Coming up"), "upcoming card, sample recording and artwork", ThemeMode.LIGHT, "coming-up-featured")
            compose.onNodeWithContentDescription(action).performClick()
            compose.onNodeWithText("Cancel").performClick()
            compose.waitForIdle()
            assertEquals(emptySet<String>(), ReleaseRepository(app).state.value.reminders)
            assertTrue(events.none { it == "Notification created!" })
            compose.onNodeWithContentDescription("Open details for A Harbour of Stars").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("A Harbour of Stars") and !hasClickAction())
            DesignCapture.pressBack()
            compose.onNodeWithContentDescription(action).performClick()
            automation.setOnAccessibilityEventListener { event ->
                if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) events.addAll(event.text.map { it.toString() })
            }
            compose.onNodeWithText("On release day", substring = false).performClick()
            compose.waitUntil(10_000) { ReleaseRepository(app).state.value.reminders.size == 1 }
            compose.waitUntil(5_000) { events.any { it == "Notification created!" } }
            assertEquals(1, events.count { it == "Notification created!" })
            val saved = "Reminder set for A Harbour of Stars. Edit or remove reminder"
            DesignCapture.awaitDisplayed(compose, hasContentDescription(saved))
            compose.onNodeWithContentDescription(saved).performClick()
            compose.onNodeWithText("Remove", substring = false).performClick()
            compose.waitUntil(5_000) { ReleaseRepository(app).state.value.reminders.isEmpty() }
            assertEquals(1, events.count { it == "Notification created!" })
        } finally { automation.setOnAccessibilityEventListener(null) }
    }
    @Test fun featuredUnknownDateAndMissingArtworkKeepDetailsButDisableReminder() {
        val book = setup().first().copy(coverUrl = null, releaseDate = null)
        val entry = ReleaseEntry("sample-unknown", "sample-unknown", book, "us", null, releasePrecision(null), "Following Sample Author", true, 1, false)
        var opened = false
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.padding(24.dp)) {
                Text("Sample recording · unknown date and artwork fixture")
                ReleaseCard(entry, true, true, false, today, { opened = true }, {}, {})
            }
        } }
        compose.onNodeWithText("Date to be announced").assertIsDisplayed()
        compose.onNodeWithContentDescription("A day reminder for ${book.title} needs a confirmed date").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Open details for ${book.title}").performClick()
        assertTrue(opened)
    }
    @Test fun featuredUpcomingLongTitleKeepsControlsReachableInDarkTheme() {
        val title = "The Lantern Coast: A Harbour of Stars Beyond the Last Familiar Shore"
        val candidates = setup().take(2).mapIndexed { index, book -> if (index == 0) book.copy(title = title) else book }
        compose.setContent { Fixture(ThemeMode.DARK, candidates) }
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Remind me about $title"))
        compose.onNodeWithContentDescription("Open details for $title").assertHasClickAction()
        recordCompactCard(title, "coming-up-featured-long-dark")
        DesignCapture.capture(compose, "coming-up-featured-long-dark", hasText("Coming up"), "long title, sample recording and artwork", ThemeMode.DARK, "coming-up-featured")
    }
    @Test fun forYouCausalAndNewAudibleShelvesUseSampleRecordingFacts() {
        val samples = setup()
        val seed = samples.first().copy(id = "finished-sample", title = "Sample · The First Voyage", releaseDate = null)
        val recent = samples.last().copy(title = "Sample · A New Voyage")
        val saved = Book(id = "sample-finished", title = seed.title, author = seed.author, finished = true)
        compose.setContent { FixtureWithSaved(samples.take(2) + recent, saved) }
        DesignCapture.awaitDisplayed(compose, hasText("Because you finished ${seed.title}"))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("New from Audible"))
        compose.onNodeWithText("New from Audible").assertIsDisplayed()
        DesignCapture.capture(compose, "dial-for-you-shelves-sample", hasText("New from Audible"), "causal and recent Audible shelves, sample data", ThemeMode.LIGHT, "explore-dial")
    }
    @Composable private fun FixtureWithSaved(candidates: List<CatalogBook>, saved: Book) {
        AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) { Column {
            Text("Sample catalog, dates and artwork · offline fixture", Modifier.padding(horizontal = 24.dp))
            DiscoveryHome(app, listOf(SourceInfo("audible", "Audible", "Fixture", true)), listOf(saved), listOf(fixtureFollow),
                onSave = {}, onFollow = {}, onFollowSeries = {}, onUnfollow = {}, onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {},
                loadCached = { emptyMap() }, load = { _, _, _ -> DiscoveryResult(candidates, System.currentTimeMillis()) },
                loadCatalog = { _, _, _, _ -> CatalogSearchBatch(emptyList(), emptyMap(), 0) })
        } } }
    }
    @Test fun normalDiscoverEntryReminderAndDetailBack() {
        val candidates = setup()
        compose.setContent { Fixture(ThemeMode.LIGHT, candidates) }
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Remind me about A Harbour of Stars"))
        compose.waitForIdle()
        if (compose.onAllNodesWithText("Dismiss").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Dismiss").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Recent releases · last 7 days").fetchSemanticsNodes().isEmpty() }
        DesignCapture.capture(compose, "dial-for-you-upcoming-sample", hasText("Coming up"), "inline upcoming sample recording", ThemeMode.LIGHT, "explore-dial")
        openAgenda()
        compose.onNodeWithContentDescription("Remind me about A Harbour of Stars").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Remind me about A Harbour of Stars").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open details for A Harbour of Stars").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("A Harbour of Stars") and !hasClickAction())
        DesignCapture.pressBack()
        compose.onNodeWithContentDescription("Remind me about A Harbour of Stars").assertIsDisplayed()
        compose.onNodeWithText("Released", substring = false).performClick()
        compose.onNodeWithText("The Previous Voyage").assertIsDisplayed()
        compose.onNodeWithText("Availability unconfirmed").assertIsDisplayed()
        DesignCapture.capture(compose, "releases-released-light", hasText("Availability unconfirmed"), "Released filter: sample recording, abbreviated ordinal date", ThemeMode.LIGHT, "releases-released", "full-screen")
        assertEquals(emptySet<String>(), ReleaseRepository(app).state.value.reminders)
    }
    @Test fun reminderSavePersistsAndRemove() {
        val candidates = setup()
        compose.setContent { Fixture(ThemeMode.LIGHT, candidates) }
        openAgenda()
        compose.onNodeWithContentDescription("Remind me about A Harbour of Stars").performClick()
        compose.onNodeWithText("On release day", substring = false).performClick()
        val saved = "Reminder set for A Harbour of Stars. Edit or remove reminder"
        DesignCapture.awaitDisplayed(compose, hasContentDescription(saved))
        val reloaded = ReleaseRepository(app)
        assertEquals(1, reloaded.state.value.reminders.size)
        compose.onNodeWithContentDescription(saved).performClick()
        compose.onNodeWithText("Remove", substring = false).performClick()
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Remind me about A Harbour of Stars"))
        assertEquals(emptySet<String>(), ReleaseRepository(app).state.value.reminders)
    }
    @Test fun emptyAgendaKeepsNavigationVisible() {
        setup()
        compose.setContent { Fixture(ThemeMode.LIGHT, emptyList()) }
        DesignCapture.awaitDisplayed(compose, hasText("See agenda") and hasClickAction())
        compose.onNode(hasText("See agenda") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("No known upcoming releases"))
        DesignCapture.capture(compose, "release-agenda-empty-light", hasText("No known upcoming releases"),
            "Real Discover entry with empty offline catalog; fixture app scaffold", ThemeMode.LIGHT, "release-agenda-empty", "full-screen")
        DesignCapture.pressBack()
        compose.onNode(hasText("See agenda") and hasClickAction()).assertIsDisplayed()
    }
    @Test fun releaseAgendaThemes() {
        val candidates = setup()
        val mode = mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { Fixture(mode.value, candidates) }
        openAgenda()
        listOf(ThemeMode.LIGHT to "light", ThemeMode.DARK to "dark", ThemeMode.BLACK to "oled").forEach { (theme, suffix) ->
            compose.runOnIdle { mode.value = theme }
            DesignCapture.capture(compose, "release-agenda-$suffix", hasContentDescription("Remind me about A Harbour of Stars"),
                "Real Discover entry and Releases destination; synthetic titles/dates and public-domain illustrative artwork; fixture app scaffold", theme, "release-agenda", "full-screen")
        }
    }
}

/** Actual MainActivity navigation; all titles and cached release dates are synthetic QA data. */
class ReleaseMainActivityContextTest {
    @get:Rule val compose = createAndroidComposeRule<app.mybooks.MainActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private fun tab(name: String) = compose.onNode(hasText(name) and hasClickAction())
    @Test fun actualEmptyAndPopulatedDestinations() {
        check(app.packageName == "app.mybooks.redesignqa")
        app.getSharedPreferences("release-agenda-v1", 0).edit().clear().commit()
        kotlinx.coroutines.runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
        app.welcome.finish(skipped = true)
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
        compose.activityRule.scenario.recreate()
        DesignCapture.awaitDisplayed(compose, hasText("Profile") and hasClickAction())
        tab("Discover").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("See agenda") and hasClickAction())
        compose.onNode(hasText("See agenda") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("No known upcoming releases"))
        DesignCapture.capture(compose, "actual-release-empty", hasText("No known upcoming releases"),
            "Actual MainActivity and real navigation; empty fresh QA library and release cache", ThemeMode.LIGHT, "actual-listener")
        DesignCapture.pressBack()
        // Explicit synthetic jackets exercise the production full-cover fallback, without key-art override.
        fun sampleJacket(portrait: Boolean): String {
            val bitmap = android.graphics.Bitmap.createBitmap(480, if (portrait) 640 else 480, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.rgb(35, 69, 76))
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(255, 248, 239); textSize = 30f }
            canvas.drawText("SAMPLE JACKET", 28f, 48f, paint)
            canvas.drawText(if (portrait) "Portrait edition" else "Square edition", 28f, bitmap.height - 32f, paint)
            val art = InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/wave.jpg").use { android.graphics.BitmapFactory.decodeStream(it) }
            val height = 424f * art.height / art.width
            canvas.drawBitmap(art, null, android.graphics.RectF(28f, (bitmap.height - height) / 2f, 452f, (bitmap.height + height) / 2f), paint)
            val file = File(app.cacheDir, if (portrait) "sample-portrait.jpg" else "sample-square.jpg")
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            art.recycle(); bitmap.recycle()
            return file.toURI().toString()
        }
        val jackets = listOf(sampleJacket(false), sampleJacket(true))
        val candidates = (1..3).map { n -> CatalogBook("audible", "B0SAMPLE0$n", "Sample Lantern Voyage $n", "Sample Author",
            series = "Sample Lantern Saga #$n", coverUrl = jackets[(n - 1) % 2], releaseDate = LocalDate.now().plusDays(n * 4L).toString(),
            sourceUrl = "https://www.audible.com/pd/B0SAMPLE0$n") }
        kotlinx.coroutines.runBlocking {
            candidates.take(2).forEach { candidate -> app.library.dao.save(Book(id = "context-${candidate.id}", title = candidate.title,
                author = candidate.author, series = candidate.series, sourceId = candidate.sourceId, sourceBookId = candidate.id,
                coverUrl = candidate.coverUrl, finished = candidate.id.endsWith("1"))) }
            app.library.dao.follow(Follow("author", "Sample Author"))
        }
        val releases = ReleaseRepository(app)
        releases.observe(candidates, emptyList(), listOf(Follow("author", "Sample Author")), "us")
        releases.state.value.entries.forEach { releases.setReminder(it.key, true) }
        compose.onNode(hasText("See agenda") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Reminder set for Sample Lantern Voyage 1. Edit or remove reminder"))
        DesignCapture.capture(compose, "actual-release-populated", hasContentDescription("Reminder set for Sample Lantern Voyage 1. Edit or remove reminder"),
            "Actual MainActivity and real navigation; synthetic square/portrait jackets using public-domain art, sample titles and cached dates; normal production full-cover path with no wide-art override", ThemeMode.LIGHT, "actual-listener")
        DesignCapture.pressBack()
        tab("Library").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Sample Lantern Saga"))
        DesignCapture.capture(compose, "actual-library-cover-wall", hasText("Sample Lantern Saga"),
            "Actual MainActivity Library; two synthetic saved sample books, no playable audio", ThemeMode.LIGHT, "actual-listener")
        compose.onNodeWithText("Sample Lantern Saga").performClick()
        DesignCapture.awaitDisplayed(compose, hasContentDescription("Series options"))
        DesignCapture.capture(compose, "actual-series-overview", hasContentDescription("Series options"),
            "Actual MainActivity series destination; synthetic saved sample series", ThemeMode.LIGHT, "actual-listener")
        DesignCapture.pressBack()
        tab("Profile").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Profile"))
        DesignCapture.capture(compose, "actual-profile", hasText("Profile"),
            "Actual MainActivity Profile after seeding two synthetic saved books; no live accounts", ThemeMode.LIGHT, "actual-listener")
    }
}

/** No ActivityScenario rule: notification SINGLE_TOP replaces the launch intent. */
class ReleaseNotificationRoutingTest {
    @Test fun releaseDayReceiverNotificationAndTap() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        app.welcome.finish(skipped = true)
        check(java.time.ZonedDateTime.now().hour >= ReleaseAlarmReceiver.DELIVERY_HOUR)
        fun contains(node: android.view.accessibility.AccessibilityNodeInfo?, text: String): Boolean {
            if (node == null) return false
            if (node.text?.toString()?.contains(text) == true) return true
            return (0 until node.childCount).any { contains(node.getChild(it), text) }
        }
        fun awaitText(text: String) {
            val deadline = android.os.SystemClock.uptimeMillis() + 25_000
            while (!contains(instrumentation.uiAutomation.rootInActiveWindow, text)) {
                check(android.os.SystemClock.uptimeMillis() < deadline) { "Actual window never showed $text" }
                Thread.sleep(100)
            }
        }
        app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitText("Library")
        app.getSharedPreferences("release-agenda-v1", 0).edit().clear().commit()
        val repository = ReleaseRepository(app)
        val title = "Sample notification voyage"
        val selected = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet() + "audible"
        app.sources.selectDiscoverySources(selected)
        check(app.sources.discoveryEnabled("audible"))
        val market = app.sources.audible.signedInMarket()?.id ?: "us"
        val host = requireNotNull(AudibleMarkets.byId(market)).storeHost
        File(app.getExternalFilesDir(null), "notification-fixture-scope.json").writeText(org.json.JSONObject()
            .put("audibleEnabled", app.sources.discoveryEnabled("audible")).put("market", market).put("sampleData", true).toString())
        val candidate = CatalogBook("audible", "B0SAMPLE009", title, "Sample Author", releaseDate = LocalDate.now().toString(), sourceUrl = "https://$host/pd/B0SAMPLE009")
        kotlinx.coroutines.runBlocking { app.library.dao.follow(Follow("author", "Sample Author")) }
        repository.observe(listOf(candidate), emptyList(), listOf(Follow("author", "Sample Author")), market)
        repository.setReminder(repository.state.value.entries.single().key, true)
        ReleaseAlarmReceiver().onReceive(app, android.content.Intent("app.mybooks.RELEASE_DAY"))
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val notification = manager.activeNotifications.single { it.id == 7091 }
        assertEquals("Expected today: $title", notification.notification.extras.getString(android.app.Notification.EXTRA_TITLE))
        org.junit.Assert.assertTrue(ReleaseRepository(app).state.value.delivered.isNotEmpty())
        if (InstrumentationRegistry.getArguments().getString("notificationPostOnly") == "true") return
        val reviewPause = InstrumentationRegistry.getArguments().getString("notificationReviewPauseMs")?.toLongOrNull() ?: 0L
        if (reviewPause > 0) Thread.sleep(reviewPause.coerceAtMost(60_000)) else notification.notification.contentIntent.send()
        awaitText(title)
        val output = File(app.getExternalFilesDir(null), "design-captures").apply { mkdirs() }
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(output, "actual-notification-detail.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        manager.cancel(7091)
    }
}
