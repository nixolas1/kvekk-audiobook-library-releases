package app.mybooks.sources.libro

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.downloads.*
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.CatalogGroup
import app.mybooks.sources.catalogWorkKey
import app.mybooks.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in real provider check. The temporary target never replaces the listener's existing audio. */
class LibroLiveStartupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun realOwnedRecordingStartsAndTransfersBytesWithoutReplacingExistingAudio() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyLiveLibro") == "true")
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val before = runBlocking { app.library.dao.allBooks() }
        val settings = app.preferences.state.value
        val owned = runBlocking { app.libroLibrary.ownedBooks(refresh = true) }.first()
        val id = "qa-libro-startup-20261117"
        check(runBlocking { app.library.dao.book(id) } == null) { "Temporary target already exists; preserve it for inspection." }
        val target = Book(id = id, title = owned.title + " · download check", author = owned.author,
            coverUrl = owned.coverUrl, sourceId = LibroSource.ID, sourceBookId = owned.id,
            description = "Temporary QA target for a real owned recording. Existing library audio is preserved.")
        runBlocking { app.library.dao.save(target) }
        lateinit var connection: PlaybackConnection
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app) }
        var jobId: String? = null
        try {
            app.preferences.update(settings.copy(theme = ThemeMode.LIGHT))
            DesignCapture.launchListener(compose, app, connection)
            if (compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithContentDescription("Close player").performClick()
            val card = hasText(target.title) and hasClickAction()
            DesignCapture.awaitDisplayed(compose, card)
            compose.onNode(card).performClick()
            val download = hasText("Download M4B from Libro.fm") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, download)
            compose.onNode(download).performScrollTo().performClick()
            compose.waitUntil(30_000) { app.transfers.jobs.value.any { it.source.startsWith("librofm:$id~") } }
            val job = app.transfers.jobs.value.first { it.source.startsWith("librofm:$id~") }
            jobId = job.id
            DesignCapture.awaitDisplayed(compose, hasText("Starting…"))
            DesignCapture.capture(compose, "libro-live-starting-light", hasText("Starting…"),
                "Real Libro.fm account and owned recording through actual Downloads; temporary empty target, existing audio preserved; zero transferred bytes",
                ThemeMode.LIGHT, fixtureCase = "libro-live-startup", captureScope = "full-screen")
            compose.waitUntil(60_000) { app.transfers.jobs.value.any { it.id == job.id && (it.downloadedBytes > 0 || it.state == TransferStates.FAILED) } }
            val transferring = app.transfers.jobs.value.single { it.id == job.id }
            assertNotEquals(transferring.error, TransferStates.FAILED, transferring.state)
            assertTrue(transferring.downloadedBytes > 0)
            app.transfers.pause(job.id)
            compose.waitUntil(10_000) { app.transfers.jobs.value.any { it.id == job.id && it.state == TransferStates.PAUSED } }
            DesignCapture.capture(compose, "libro-live-measured-bytes-light", hasText("Paused"),
                "Real Libro.fm transfer paused after ${transferring.downloadedBytes} measured bytes of ${transferring.totalBytes}; partial startup verification, no playback claim",
                ThemeMode.LIGHT, fixtureCase = "libro-live-startup", captureScope = "full-screen")
        } finally {
            jobId?.let { job ->
                app.transfers.cancel(job)
                runBlocking { withTimeout(15_000) { while (app.transfers.jobs.value.any { it.id == job && it.state != TransferStates.CANCELLED }) delay(50) } }
                app.transfers.dismiss(job)
            }
            compose.runOnUiThread { connection.release() }
            runBlocking { app.library.dao.book(id)?.let { check(it.tracks.isEmpty()); app.library.dao.removeBook(it) } }
            app.preferences.update(settings)
            assertEquals(before, runBlocking { app.library.dao.allBooks() })
        }
    }
    @Test fun realCatalogSampleRendersBelowTitleWithoutChangingSavedAudio() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyLiveLibro") == "true")
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val recording = runBlocking { app.libro.search("The Hobbit") }.first { it.preview != null }
        assertNotNull("Real catalog detail provides a sample", recording.preview)
        lateinit var connection: PlaybackConnection
        compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app) }
        try {
            val sources = app.sources.sources.value
            compose.setContent { AppTheme(ThemeMode.LIGHT) { BookPreviewHost(connection) {
                MyAudiobooks(app, connection)
                DiscoverDetail(app, CatalogGroup(catalogWorkKey(recording), recording, listOf(recording)), sources,
                    emptyList(), emptyList(), {}, {}, {}, {}, {}, {}, {})
            } } }
            val sample = hasText("Play sample") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, sample)
            val title = compose.onNode(hasText(recording.title) and !hasClickAction()).fetchSemanticsNode().boundsInRoot
            val action = compose.onNode(sample).fetchSemanticsNode().boundsInRoot
            assertTrue(action.top >= title.bottom)
            DesignCapture.capture(compose, "libro-real-catalog-sample-title-light", sample,
                "Real Libro.fm catalog recording in actual native DiscoverDetail over app; isolated unsaved-detail presentation, existing saved audio unchanged; sample displayed, not played",
                ThemeMode.LIGHT, fixtureCase = "libro-live-sample-layout", captureScope = "full-screen")
        } finally { compose.runOnUiThread { connection.release() } }
    }

}
