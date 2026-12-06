package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryReadStatusContextTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun catalogReadStatusesAppearAfterExplicitSeriesShelvesInActualLibrary() {
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val source = "membership-context-fixture"
        val before = runBlocking { app.library.dao.allBooks().map { it.id }.toSet() }
        val display = app.getSharedPreferences("library_display", 0)
        val oldSeries = display.getBoolean("series", true)
        val oldSettings = app.preferences.state.value
        lateinit var connection: PlaybackConnection
        compose.runOnUiThread { connection = PlaybackConnection(app) }
        try {
            runBlocking {
                app.library.add(Book(title = "Sample · Saved for later", author = "Sample Author", sourceId = source, sourceBookId = "saved", series = "Sample saved series #2"))
                app.library.markBookRead(CatalogBook(source, "read", "Sample · Previously read elsewhere", "Sample Author", series = "Sample saved series #1"))
            }
            display.edit().putBoolean("series", true).commit()
            app.preferences.update(oldSettings.copy(theme = ThemeMode.LIGHT, librarySort = LibrarySort.ADDED, librarySortDescending = true))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            DesignCapture.launchListener(compose, app, connection)
            val libraryTab = hasText("Library") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, libraryTab)
            compose.onNode(libraryTab).performClick()
            val status = hasText("Previously read")
            compose.onNode(status).performScrollTo().assertIsDisplayed()
            DesignCapture.capture(compose, "library-previously-read-context-light", status,
                "Actual Library navigation; labelled sample explicit saved volume and catalog-only read status; existing library retained",
                ThemeMode.LIGHT, fixtureCase = "library-membership", captureScope = "full-screen")
            val projection = runBlocking { projectLibrary(LibraryProjectionRequest(app.library.dao.allBooks(), emptySet(), "All", LibrarySort.ADDED, "Sample ·", emptyMap(), true)) }
            assertEquals("Previously read", projection.shelves.last().title)
            assertTrue(projection.shelves.last().books.all { it.isReadStatusOnly })
        } finally {
            compose.runOnUiThread { connection.release() }
            display.edit().putBoolean("series", oldSeries).commit()
            app.preferences.update(oldSettings)
            runBlocking { app.library.dao.allBooks().filter { it.id !in before && it.sourceId == source }.forEach { app.library.dao.removeBook(it) } }
        }
    }
}
