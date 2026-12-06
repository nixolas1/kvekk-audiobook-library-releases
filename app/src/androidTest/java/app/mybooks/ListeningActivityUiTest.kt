package app.mybooks

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import app.mybooks.ui.MyAudiobooks
import app.mybooks.ui.AppTheme
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assume.assumeTrue

/** Real Profile navigation with explicitly seeded sample activity, never a measured-playback claim. */
class ListeningActivityUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val ledger get() = ListeningActivityRepository.get(app)
    private var playback: PlaybackConnection? = null
    private var savedSettings: ListeningSettings? = null
    private val book = Book(id = "activity-profile-fixture", title = "Sample listening session", author = "Fixture author", finished = true)
    @Before fun setup() {
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        savedSettings = app.preferences.state.value
        runBlocking { ledger.clear(); ledger.setEnabled(true); app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) }; app.library.dao.save(book) }
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
        app.welcome.finish(skipped = true)
    }
    @After fun cleanup() {
        if (app.packageName !in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa")) return
        compose.runOnUiThread { playback?.release() }
        savedSettings?.let(app.preferences::update)
        runBlocking { ledger.clear(); app.library.dao.removeBook(book) }
    }
    @Test fun populatedProfileShowsPeriodCompletionsAndOffersSessionHistory() {
        val start = System.currentTimeMillis() - 90_000
        repeat(18) { ledger.recordInterval(book.id, 5000, start + it * 5000) }
        val manualIds = (1..47).map { index ->
            ledger.recordCompletion(book.copy(id = "manual-$index", title = "Sample manual $index"), automatic = false)
        }.toSet()
        runBlocking { ledger.checkpoint() }
        Assert.assertEquals(0, listeningTotals(ledger.state.value, ListeningPeriod.WEEK, java.time.LocalDate.now()).finishedWorks)
        // Synthetic automatic record exercises persistence and presentation, not audio output.
        ledger.recordCompletion(book, automatic = true)
        runBlocking { ledger.checkpoint() }
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK))
        compose.setContent { AppTheme(ThemeMode.DARK) { MyAudiobooks(app, playback!!) } }
        DesignCapture.awaitDisplayed(compose, hasText("Profile") and hasClickAction())
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("last 7 days"))
        compose.onNodeWithText("1 min listened").assertIsDisplayed()
        compose.onNodeWithText("1 book finished").assertIsDisplayed()
        compose.onNodeWithText("Listening per day").assertIsDisplayed()
        compose.onNodeWithText("1 finished in your library").assertDoesNotExist()
        DesignCapture.capture(compose, "listening-profile-sample-walnut", hasText("last 7 days"),
            "Actual Profile, synthetic 90-second sample and automatic completion; 47 manual marks excluded", ThemeMode.DARK, "listening-activity")
        compose.onNodeWithText("About activity").performClick()
        compose.onNodeWithText("Marking a book read does not count.", substring = true).assertIsDisplayed()
        DesignCapture.capture(compose, "listening-profile-about-sample-walnut", hasText("About activity"),
            "Actual Profile disclosure with synthetic sample activity", ThemeMode.DARK, "listening-activity")
        ledger.undoManualCompletions(manualIds)
        runBlocking { ledger.checkpoint() }
        Assert.assertEquals(1, listeningTotals(ledger.state.value, ListeningPeriod.WEEK, java.time.LocalDate.now()).finishedWorks)
        Assert.assertEquals(90_000L, listeningTotals(ledger.state.value, ListeningPeriod.WEEK, java.time.LocalDate.now()).durationMs)
        Assert.assertTrue(runBlocking { app.library.dao.book(book.id) }!!.finished)
        compose.onNodeWithText("History", useUnmergedTree = false).performClick()
        compose.onAllNodesWithText("Sample listening session").onFirst().assertIsDisplayed()
        DesignCapture.capture(compose, "listening-history-sample-walnut", hasText("Listening history"),
            "Measured-session presentation with seeded sample data", ThemeMode.DARK, "listening-activity")
    }
    @Test fun emptyProfileDoesNotBackfillFinishedLibraryFlags() {
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.LIGHT))
        compose.setContent { AppTheme(ThemeMode.LIGHT) { MyAudiobooks(app, playback!!) } }
        DesignCapture.awaitDisplayed(compose, hasText("Profile") and hasClickAction())
        compose.onNode(hasText("Profile") and hasClickAction()).performClick()
        DesignCapture.awaitDisplayed(compose, hasText("last 7 days"))
        compose.onNodeWithText("0 min listened").assertIsDisplayed()
        compose.onNodeWithText("0 books finished").assertIsDisplayed()
        compose.onNodeWithText("No listening recorded in this period.").assertIsDisplayed()
        compose.onNodeWithText("1 finished in your library").assertDoesNotExist()
        DesignCapture.capture(compose, "listening-profile-empty-parchment", hasText("last 7 days"),
            "Actual Profile with existing finished book and no measured activity", ThemeMode.LIGHT, "listening-activity")
    }
}
