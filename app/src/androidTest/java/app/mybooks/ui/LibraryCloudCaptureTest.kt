package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual listener navigation; synthetic access references are never played or downloaded. */
class LibraryCloudCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun connectedEmptyCloudSyncImportsSelectedServerShelf() {
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.coverqa")
        check(runBlocking { app.library.dao.allBooks().isEmpty() })
        val requests = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        val item = """{"id":"cloud-item","libraryId":"cloud-library","media":{"metadata":{"title":"Sample · Synced Voyage","authorName":"Sample Author"},"duration":60,"tracks":[{"index":1,"title":"Chapter one","contentUrl":"/audio.m4b","duration":60,"startOffset":0}]}}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                requests += path
                val body = when (path) {
                    "/status" -> """{"isInit":true}"""
                    "/api/me" -> """{"id":"cloud-user","username":"Sample listener","permissions":{"download":true}}"""
                    "/api/libraries" -> """{"libraries":[{"id":"cloud-library","name":"Sample server shelf","mediaType":"book"}]}"""
                    "/api/libraries/cloud-library/items" -> """{"results":[$item],"total":1}"""
                    "/api/items/cloud-item" -> item
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
            }
        }
        server.start()
        var playback: PlaybackConnection? = null
        val settings = app.preferences.state.value
        try {
            runBlocking {
                app.audiobookshelf.connect(server.url("/").newBuilder().host("127.0.0.1").build().toString(), apiKey = "synthetic-fixture-key", allowLanHttp = true)
                app.audiobookshelf.selectLibrary(app.audiobookshelf.libraries().single())
            }
            app.preferences.update(settings.copy(theme = ThemeMode.DARK))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(playback))
            DesignCapture.awaitDisplayed(compose, hasText("In cloud") and hasClickAction())
            compose.onNode(hasText("In cloud") and hasClickAction()).performScrollTo().performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Sync Audiobookshelf"))
            DesignCapture.capture(compose, "library-cloud-connected-empty-dark", hasText("Sync Audiobookshelf"),
                "Actual listener; connected synthetic local server and selected shelf; no imported books yet", ThemeMode.DARK, "library-cloud")
            compose.onNodeWithText("Sync Audiobookshelf").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Sample · Synced Voyage"))
            val imported = runBlocking { app.library.dao.allBooks().single() }
            assertTrue(imported.isInCloud)
            assertTrue(imported.tracks.all { it.uri.startsWith("abs://") })
            assertTrue(requests.contains("/api/libraries/cloud-library/items"))
            DesignCapture.capture(compose, "library-cloud-synced-dark", hasText(imported.title),
                "Actual listener after Sync Audiobookshelf imported one synthetic authenticated server recording; no audio played", ThemeMode.DARK, "library-cloud")
        } finally {
            playback?.let { connection -> compose.runOnUiThread { connection.stop(); connection.release() } }
            runBlocking {
                app.audiobookshelf.disconnect()
                app.library.dao.allBooks().filter { it.title == "Sample · Synced Voyage" }.forEach { app.library.dao.removeBook(it) }
            }
            app.preferences.update(settings)
            server.shutdown()
        }
    }

    @Test fun cloudFilterConnectsAndDownloadedAudioLeavesCloud() {
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.coverqa")
        check(runBlocking { app.library.dao.allBooks().isEmpty() })
        check(app.audiobookshelf.state.value.connection?.connected != true)
        val settings = app.preferences.state.value
        val display = app.getSharedPreferences("library_display", 0)
        val oldSeries = display.getBoolean("series", true)
        val remote = Book(title = "Sample · The Cloud Atlas", author = "Sample Author", sourceId = "cloud-fixture",
            tracks = listOf(AudioTrack("https://fixture.invalid/audio.m4b", "Chapter one", 60_000)), positionMs = 12_000)
        val local = Book(title = "Sample · The Lantern Keeper", author = "Sample Author",
            tracks = listOf(AudioTrack("file:///fixture/local.m4b", "Chapter one", 60_000)))
        var playback: PlaybackConnection? = null
        fun filter(label: String) {
            val chip = hasText(label) and hasClickAction()
            compose.onNode(chip).performScrollTo().performClick()
        }
        fun capture(name: String, ready: SemanticsMatcher) = DesignCapture.capture(compose, name, ready,
            "Actual listener navigation; synthetic remote/local references; no playback or download; dark theme",
            ThemeMode.DARK, "library-cloud")
        try {
            display.edit().putBoolean("series", false).commit()
            app.preferences.update(settings.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(playback))
            DesignCapture.awaitDisplayed(compose, hasText("In cloud") and hasClickAction())
            filter("In cloud")
            val cloud = compose.onNode(hasText("In cloud") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val device = compose.onNode(hasText("On device") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            assertTrue("Cloud filter follows On device on the same row", cloud.left >= device.right && kotlin.math.abs(cloud.center.y - device.center.y) < 2)
            capture("library-cloud-empty-dark", hasText("Connect Audiobookshelf"))
            compose.onNodeWithText("Connect Audiobookshelf").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Server URL"))
            compose.onNodeWithText("Server URL").assertIsDisplayed()
            compose.onNode(hasText("Library") and hasClickAction()).performClick()
            filter("In cloud")
            runBlocking { app.library.dao.save(remote); app.library.dao.save(local) }
            DesignCapture.awaitDisplayed(compose, hasText(remote.title))
            compose.onNodeWithText(local.title).assertDoesNotExist()
            compose.onAllNodesWithContentDescription("In cloud", useUnmergedTree = true).assertCountEquals(1)
            capture("library-cloud-populated-dark", hasText(remote.title))
            compose.onNodeWithContentDescription("Search library").performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("Unmatched sample title")
            compose.onNode(hasSetTextAction()).performImeAction()
            DesignCapture.awaitDisplayed(compose, hasText("No books match", substring = true))
            compose.onNodeWithText("Connect Audiobookshelf").assertDoesNotExist()
            compose.onNodeWithContentDescription("Close search").performClick()
            runBlocking { app.library.dao.updateTracks(remote.id, listOf(AudioTrack("file:///fixture/downloaded.m4b", "Chapter one", 60_000))) }
            DesignCapture.awaitDisplayed(compose, hasText("Connect Audiobookshelf"))
            compose.onNodeWithText(remote.title).assertDoesNotExist()
            filter("On device")
            DesignCapture.awaitDisplayed(compose, hasText(remote.title))
            compose.onNodeWithText(local.title).assertIsDisplayed()
            compose.onAllNodesWithContentDescription("In cloud", useUnmergedTree = true).assertCountEquals(0)
            assertEquals(12_000L, runBlocking { app.library.dao.book(remote.id) }!!.positionMs)
            capture("library-cloud-downloaded-on-device-dark", hasText(remote.title))
        } finally {
            playback?.let { connection -> compose.runOnUiThread { connection.stop(); connection.release() } }
            runBlocking { listOf(remote, local).forEach { app.library.dao.book(it.id)?.let { row -> app.library.dao.removeBook(row) } } }
            display.edit().putBoolean("series", oldSeries).commit()
            app.preferences.update(settings)
        }
    }
}
