package app.mybooks

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Full app fixtures; generated jackets deliberately exercise mixed ratios without network timing. */
class LibraryShelfLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private lateinit var playback: PlaybackConnection
    @Before fun setup() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
        app.getSharedPreferences("library_display", 0).edit().clear().putBoolean("series", true).commit()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
    }
    @After fun cleanup() {
        if (app.packageName != "app.mybooks.redesignqa") return
        if (::playback.isInitialized) compose.runOnUiThread { playback.stop(); playback.release() }
        app.stopService(Intent(app, AudioService::class.java))
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
    }
    private fun capture(name: String, ready: SemanticsMatcher, theme: ThemeMode) = DesignCapture.capture(
        compose, name, ready, "Settled full app; generated sample library", theme, "library-shelf-layout")
    private fun jacket(name: String, width: Int, height: Int): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(if (width == height) Color.rgb(111, 61, 33) else Color.rgb(47, 77, 83))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = width / 11f }
        canvas.drawText("SAMPLE COVER", width / 12f, height / 3f, paint)
        canvas.drawText(name, width / 12f, height / 2f, paint)
        val file = File(app.cacheDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        return file.toURI().toString()
    }
    private fun populated(theme: ThemeMode, shelfOnly: Boolean = false) {
        app.preferences.update(app.preferences.state.value.copy(theme = theme, librarySort = LibrarySort.ADDED))
        val square = jacket("Square", 300, 300)
        val portrait = jacket("Portrait", 200, 400)
        runBlocking {
            (0..6).forEach { index -> app.library.dao.save(Book(id = "mixed-$index",
                title = if (index == 1) "Volume 9: A long sample title" else "Sample $index",
                author = if (index == 2) "" else "Sample author", coverUrl = if (index == 1) portrait else square,
                addedAt = 100L - index)) }
            app.library.dao.save(Book(id = "next-shelf", title = "Next shelf book", series = "Sample series, Book 1", addedAt = 1))
        }
        DesignCapture.launchListener(compose, app, playback)
        DesignCapture.awaitDisplayed(compose, hasText("Standalones"))
        val next = hasText("Sample series")
        DesignCapture.awaitDisplayed(compose, next)
        // The heading below must stay anchored even after the only portrait scrolls out of composition.
        val initialTop = compose.onNode(next).fetchSemanticsNode().boundsInRoot.top
        val cover = compose.onNodeWithContentDescription("Volume 9: A long sample title cover", useUnmergedTree = true)
        compose.waitUntil(10_000) { runCatching { val b = cover.fetchSemanticsNode().boundsInRoot; b.height > b.width * 1.8f }.getOrDefault(false) }
        val coverBounds = cover.fetchSemanticsNode().boundsInRoot
        val slotBounds = compose.onNode(hasText("Volume 9: A long sample title") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertEquals("Portrait must be horizontally centered in its slot", slotBounds.center.x, coverBounds.center.x, 1f)
        val squareCard = compose.onNode(hasText("Sample 0") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val squareCaption = compose.onNode(hasText("Sample author") and hasParent(hasClickAction() and hasAnyDescendant(hasText("Sample 0"))),
            useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Standalone feedback must wrap its caption", squareCard.bottom - squareCaption.bottom <= 6f * app.resources.displayMetrics.density)
        assertTrue("Square jacket interaction must not fill the fixed shelf slot", squareCard.height < 230f * app.resources.displayMetrics.density)
        capture("library-mixed-${theme.name.lowercase()}", next, theme)
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Volume 9: A long sample title")) and !hasAnyDescendant(next)).performScrollToIndex(5)
        compose.waitForIdle()
        assertEquals("Next shelf must not move as portrait leaves viewport", initialTop,
            compose.onNode(next).fetchSemanticsNode().boundsInRoot.top, 1f)
        capture("library-scrolled-${theme.name.lowercase()}", next, theme)
        if (shelfOnly) return
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        capture("profile-populated-${theme.name.lowercase()}", hasText("Appearance & storage"), theme)
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
        capture("profile-pond-${theme.name.lowercase()}", hasText("Download from a link"), theme)
        compose.onNode(hasText("About & Help") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("Run welcome setup").performScrollTo().performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Get started"))
        compose.onNodeWithText("Get started").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("Continue"))
        compose.onNodeWithText("Continue").performClick()
        capture("welcome-folder-${theme.name.lowercase()}", hasText("Your audio folder"), theme)
        compose.onNodeWithText("Continue").performClick()
        capture("welcome-ready-${theme.name.lowercase()}", hasText("All set."), theme)
    }
    private fun profilePond(theme: ThemeMode, animated: Boolean = false) {
        app.preferences.update(app.preferences.state.value.copy(theme = theme))
        DesignCapture.launchListener(compose, app, playback)
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
        val ready = hasText("Download from a link")
        val motionLabel = if (animated) "moving" else "still"
        val scope = if (animated) "full-screen-animation-frame" else "full-screen"
        DesignCapture.capture(compose, "profile-fireflies-${theme.name.lowercase()}-$motionLabel-a", ready,
            "Full pond, empty post-onboarding fixture; ${if (animated) "animations enabled" else "reduced motion"}",
            theme, "profile-fireflies", scope)
        if (animated) {
            // Allow the throttled loop to wake, then explicitly advance the test frame clock.
            Thread.sleep(40)
            compose.mainClock.advanceTimeBy(1_500)
            DesignCapture.capture(compose, "profile-fireflies-${theme.name.lowercase()}-$motionLabel-b", ready,
                "Same full pond after 1.5 seconds of animation-clock advance", theme, "profile-fireflies", scope)
        }
    }
    @Test fun shortSeriesCardFitsContentAndKeepsBookOptions() {
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED))
        runBlocking {
            app.library.dao.save(Book(id = "compact-series", title = "Bastion", author = "Sample author",
                series = "Immortal Great Souls, Book 1", coverUrl = jacket("Bastion", 300, 300), addedAt = 2))
            app.library.dao.save(Book(id = "compact-series-next", title = "Silvers", author = "Sample author",
                series = "Quest Academy, Book 1", coverUrl = jacket("Silvers", 200, 400), addedAt = 1))
        }
        DesignCapture.launchListener(compose, app, playback)
        val cardMatcher = hasContentDescription("Bastion") and hasClickAction()
        DesignCapture.awaitDisplayed(compose, cardMatcher)
        val card = compose.onNode(cardMatcher)
        val secondCardMatcher = hasContentDescription("Silvers") and hasClickAction()
        val secondTitleMatcher = hasText("Silvers") and !hasClickAction() and hasParent(secondCardMatcher)
        // Scroll the actual library; keep both short shelves together while the header leaves view.
        compose.onNode(secondTitleMatcher, useUnmergedTree = true).performScrollTo()
        compose.onNodeWithText("Immortal Great Souls").assertIsDisplayed()
        compose.onNodeWithText("Quest Academy").assertIsDisplayed()
        card.assertIsDisplayed()
        compose.onNode(secondTitleMatcher, useUnmergedTree = true).assertIsDisplayed()
        val title = compose.onNode(hasText("Bastion", substring = true) and !hasClickAction() and hasParent(cardMatcher), useUnmergedTree = true)
        val cardBounds = card.fetchSemanticsNode().boundsInRoot
        val titleBounds = title.fetchSemanticsNode().boundsInRoot
        val density = app.resources.displayMetrics.density
        assertTrue("Short series title must not reserve a second line", titleBounds.height < 30f * density)
        assertTrue("Card feedback must end beside its content", cardBounds.bottom - titleBounds.bottom <= 6f * density)
        // Cover keeps fallback text under AsyncImage, so semantics alone cannot prove artwork loaded.
        compose.waitUntil(10_000) {
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            try {
                bitmap.getPixel(cardBounds.center.x.toInt(), (cardBounds.top + 100f * density).toInt()) == Color.rgb(111, 61, 33)
            } finally { bitmap.recycle() }
        }
        val nextHeading = compose.onNode(hasText("Quest Academy") and !hasClickAction(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val secondCard = compose.onNode(secondCardMatcher).fetchSemanticsNode().boundsInRoot
        val secondCaption = compose.onNode(secondTitleMatcher, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val gapDp = (nextHeading.top - titleBounds.bottom) / density
        assertTrue("Consecutive short shelves must not reserve empty caption rows: gap=$gapDp dp", gapDp in 0f..40f)
        assertTrue("Second card feedback must end beside its caption", secondCard.bottom - secondCaption.bottom <= 6f * density)
        fun bounds(rect: androidx.compose.ui.geometry.Rect) = org.json.JSONObject()
            .put("leftDp", rect.left / density).put("topDp", rect.top / density)
            .put("rightDp", rect.right / density).put("bottomDp", rect.bottom / density)
        File(app.getExternalFilesDir(null), "design-captures/library-compact-series-measurements.json").writeText(
            org.json.JSONObject().put("captionToNextHeadingDp", gapDp)
                .put("firstCardHitBounds", bounds(cardBounds)).put("firstCaptionBounds", bounds(titleBounds))
                .put("secondHeadingBounds", bounds(nextHeading)).put("secondCardHitBounds", bounds(secondCard))
                .put("secondCaptionBounds", bounds(secondCaption)).toString(2))
        capture("library-compact-series-dark", secondCardMatcher, ThemeMode.DARK)
        card.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        compose.onNodeWithText("Manage lists").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        card.assertIsDisplayed()
    }
    @Test fun profileFirefliesLight() = profilePond(ThemeMode.LIGHT)
    @Test fun profileFirefliesDark() = profilePond(ThemeMode.DARK)
    @Test fun profileFirefliesOled() = profilePond(ThemeMode.BLACK)
    @Test fun profileFirefliesMovingDark() = profilePond(ThemeMode.DARK, animated = true)
    @Test fun mixedCoversLight() = populated(ThemeMode.LIGHT)
    @Test fun mixedCoversDark() = populated(ThemeMode.DARK)
    @Test fun mixedShelfCardsDark() = populated(ThemeMode.DARK, shelfOnly = true)
    @Test fun mixedCoversOled() = populated(ThemeMode.BLACK)
    @Test fun emptyLibraryAndProfileDark() {
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        DesignCapture.launchListener(compose, app, playback)
        capture("library-empty-dark", hasText("Find your first listen"), ThemeMode.DARK)
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        capture("profile-empty-dark", hasText("Appearance & storage"), ThemeMode.DARK)
    }
}
