package app.mybooks.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.assertTrue

/** Actual app navigation. Sample books/activity are confined to the task-owned isolated package. */
class ListenerSettingsJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private var connection: PlaybackConnection? = null
    @Before fun setup() {
        check(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) }; ListeningActivityRepository.get(app).clear() }
        app.welcome.finish(skipped = true)
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app) }
    }
    @After fun cleanup() {
        if (app.packageName !in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa")) return
        compose.runOnUiThread { connection?.stop(); connection?.release() }
        app.stopService(Intent(app, AudioService::class.java))
        runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) }; ListeningActivityRepository.get(app).clear() }
    }
    private fun launch() = DesignCapture.launchListener(compose, app, connection!!)
    private fun capture(name: String, ready: String, state: String) = DesignCapture.capture(compose, name,
        hasText(ready), state, ThemeMode.DARK, "listener-settings-journey", captureScope = "full-screen")
    @Test fun emptyProfileAndGoodreadsPublicImport() {
        launch()
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        capture("profile-empty-context-dark", "last 7 days", "Actual Profile with no saved books or measured activity; isolated sample installation")
        compose.onNode(hasText("Sources") and hasClickAction()).performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Goodreads"))
        capture("goodreads-sources-context-dark", "Goodreads", "Actual Sources list, Goodreads public shelf action, no account")
        compose.onNodeWithText("Import shelves").performClick()
        capture("goodreads-import-context-dark", "Profile URL or user ID", "Actual public shelf import, no account or provider request")
        compose.onNodeWithText("Public profiles only · No password needed").assertIsDisplayed()
        compose.onNodeWithText("Load shelf").assertIsNotEnabled()
        compose.onNodeWithText("Profile URL or user ID").performTextInput("https://www.goodreads.com/user/show/123-fixture")
        compose.onNodeWithText("Load shelf").assertIsEnabled()
    }
    @Test fun titleDetailsUsesCurrentBookAndBackReturnsToPlayingBook() {
        val audio = java.io.File(app.cacheDir, "title-details-sample.wav")
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
                audio.outputStream().use(input::copyTo)
            }
            val uri = android.net.Uri.fromFile(audio).toString()
            val restored = Book(id = "first-listen", title = "An Earlier Listen", author = "Sample Author",
                tracks = listOf(AudioTrack(uri, "Part one", 4000)), lastPlayedAt = System.currentTimeMillis())
            val current = Book(id = "current-listen", title = "The Lantern Keeper", author = "Rowan Vale",
                narrator = "Sample Narrator", trackIndex = 1,
                tracks = (1..30).map { AudioTrack(uri, "Part $it", 4000) })
            runBlocking { app.library.dao.save(restored); app.library.dao.save(current) }
            compose.runOnUiThread { connection?.release(); connection = PlaybackConnection(app) }
            launch()
            val overflow = hasContentDescription("More player options")
            DesignCapture.awaitDisplayed(compose, overflow)
            compose.onNode(overflow).performClick()
            compose.onNodeWithText("Player settings").assertIsDisplayed()
            compose.onNodeWithText("Listening history").assertIsDisplayed()
            // A new selection while the menu is open must change the destination too.
            val playback = requireNotNull(connection)
            compose.runOnUiThread { playback.play(current) }
            compose.waitUntil(15_000) { playback.state.value.bookId == current.id && playback.state.value.playing }
            compose.onNodeWithText("Title Details").performClick()
            val narrator = hasText(requireNotNull(current.narrator))
            DesignCapture.awaitDisplayed(compose, narrator)
            compose.onAllNodesWithText(current.title).onLast().assertIsDisplayed()
            assertTrue(playback.state.value.playing)
            DesignCapture.pressBack()
            DesignCapture.awaitDisplayed(compose, overflow)
            compose.onNode(narrator).assertDoesNotExist()
            assertTrue(playback.state.value.bookId == current.id && playback.state.value.playing)
            assertTrue(playback.state.value.trackIndex >= current.trackIndex)
        } finally { audio.delete() }
    }

    @Test fun actualPlayerSettingsExposeDisplayAndSkipButtons() {
        val audio = java.io.File(app.filesDir, "listener-settings-sample.wav")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        val book = Book(id = "listener-settings-player-sample", title = "Sample · Player settings", author = "Sample Author",
            tracks = listOf(AudioTrack(android.net.Uri.fromFile(audio).toString(), "Sample audio", 4_000)), lastPlayedAt = System.currentTimeMillis())
        runBlocking { app.library.dao.save(book) }
        compose.runOnUiThread { connection?.release(); connection = PlaybackConnection(app) }
        launch()
        DesignCapture.awaitDisplayed(compose, hasContentDescription("More player options"))
        compose.onNodeWithContentDescription("More player options").performClick()
        compose.onNodeWithText("Player settings").performClick()
        capture("player-settings-context-dark", "Display", "Actual player settings sheet over paused sample audiobook, no playback claim")
        compose.onNodeWithContentDescription("Manual rewind: Back 20 s").performScrollTo().performClick()
        capture("player-skip-choices-context-dark", "Back 60 s", "Actual manual rewind choice dialog; sample audiobook paused")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Time display").performScrollTo().performClick()
        capture("player-time-display-context-dark", "Use listening time", "Actual time display sheet opened from player settings")
        audio.delete()
    }
    @Test fun populatedProfileRetainsHistoryAndLanguageNavigation() {
        val book = Book(id = "listener-journey-sample", title = "Sample · The Lantern Keeper", author = "Sample Author", finished = true)
        val repository = ListeningActivityRepository.get(app)
        runBlocking {
            app.library.dao.save(book)
            val earliest = java.time.LocalDate.now().minusDays(6)
            app.openOrCreateDatabase("listening-activity-v1.db", 0, null).use { database ->
                database.execSQL("UPDATE activity_meta SET startedAt=?, startedDay=? WHERE id=1", arrayOf(earliest.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), earliest.toString()))
            }
            repeat(7) { offset -> repeat((offset + 1) * 120) { sample -> repository.recordInterval(book.id, 5_000L, System.currentTimeMillis() - offset * 86_400_000L + sample * 5_000L) } }
            repository.recordCompletion(book, automatic = false)
            repository.checkpoint()
        }
        launch()
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        capture("profile-populated-context-dark", "last 7 days", "Actual Profile, one sample finished book and seven injected activity intervals; no measured playback claim")
        compose.onNode(hasText("last 7 days") and hasClickAction()).performClick()
        capture("profile-period-menu-context-dark", "Last 30 days", "Actual Profile period menu over populated sample activity")
        compose.onNodeWithText("Last 30 days").performClick()
        compose.onNode(hasText("last 30 days") and hasClickAction()).assertIsDisplayed()
        compose.onNode(hasText("last 30 days") and hasClickAction()).performClick()
        compose.onNodeWithText("This year").performClick()
        compose.onNode(hasText("this year") and hasClickAction()).assertIsDisplayed()
        compose.onNode(hasText("this year") and hasClickAction()).performClick()
        compose.onNodeWithText("All retained").performClick()
        capture("profile-all-retained-context-dark", "all retained", "Actual Profile all-retained period with sample activity")
        compose.onNode(hasText("all retained") and hasClickAction()).performClick()
        compose.onNodeWithText("Last 7 days").performClick()
        compose.onNode(hasText("History") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText(book.title))
        capture("profile-history-context-dark", book.title, "Actual activity history showing sample intervals")
        DesignCapture.pressBack()
        compose.onNode(hasText("Languages") and hasClickAction()).performClick()
        capture("languages-context-dark", "Languages", "Actual Languages settings reached from Profile")
        assertTrue(repository.state.value.days.isNotEmpty())
    }
}
