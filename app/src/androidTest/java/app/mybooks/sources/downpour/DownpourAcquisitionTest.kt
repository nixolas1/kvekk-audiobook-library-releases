package app.mybooks.sources.downpour

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.sources.*
import app.mybooks.ui.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Isolated sample catalog and protocol fixtures. Never purchases or accesses a paid audio server. */
class DownpourAcquisitionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val sample = CatalogBook("downpour", "book-qa-protocol", "Sample · Downpour acquisition", "Sample Author")

    @Test fun ordinaryFileResolutionKeepsExistingBookAndEphemeralLinkExpires() = runBlocking {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        var now = 1000L
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                .header("Content-Type", "audio/mpeg").body(byteArrayOf(1, 2, 3).toResponseBody()).build()
        }.build()
        val repository = DownpourDownloads(app.library, { now }, client)
        val book = repository.importCatalog(sample)
        try {
            val existing = book.copy(finished = true, positionMs = 1234,
                tracks = listOf(AudioTrack("file:///sample-existing.mp3", "Existing audio", durationMs = 5000)))
            app.library.dao.save(existing)
            assertEquals(existing.id, repository.importCatalog(sample).id)
            assertEquals(existing.tracks, app.library.dao.book(book.id)!!.tracks)
            assertTrue(app.library.dao.book(book.id)!!.finished)
            val fileUrl = "https://downpour.com/downloads/qa-full-book.mp3?signature=fixture"
            try { repository.providePurchasedFile(book.id, fileUrl, sample); fail("A pasted link was treated as ownership") }
            catch (_: IllegalStateException) { }
            val session = repository.access.beginSession()
            repository.access.observe(session, sample, DownpourAccessStore.LIBRARY_URL,
                "<section class='shopify-section--my-library'><div class='bookshelf-data-container'><product-item><a href='/products/${sample.id}'>Sample edition</a><span data-format='audiobook'>Audiobook</span><button>Download</button></product-item></div></section>")
            val payload = repository.providePurchasedFile(book.id, fileUrl, sample)
            // Persist the same opaque request fence that enqueue establishes, without starting a transfer.
            app.library.dao.save(existing.copy(acquisitionUri = "downpour:$payload", acquisitionKind = "HTTP_SET"))
            assertTrue(repository.hasFile(book.id))
            val files = repository.resolveFiles(payload)
            assertEquals(1, files.size)
            assertEquals(fileUrl, files.single().url)
            assertTrue(files.single().name.endsWith(".mp3"))
            assertEquals("HttpFileInput(redacted)", files.single().toString())
            assertNull("Link staging is not a completed download", app.library.dao.book(book.id)!!.acquisitionId)
            assertNull(app.library.dao.book(book.id)!!.acquisitionSourceId)
            now += 3_600_001
            assertFalse(repository.hasFile(book.id))
            try { repository.resolveFiles(payload); fail("Expired URL resolved") }
            catch (_: IllegalStateException) { }
            assertEquals(1234L, app.library.dao.book(book.id)!!.positionMs)
        } finally { app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) } }
    }

    @Test fun publishedAssetAttachmentSurvivesRepositoryRestartAndRejectsStaleRequests() = runBlocking {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val repository = DownpourDownloads(app.library)
        val book = repository.importCatalog(sample)
        val first = "${book.id}~${java.util.UUID.randomUUID()}"
        val newer = "${book.id}~${java.util.UUID.randomUUID()}"
        val asset = DownloadedAudio("file:///qa-published-book.mp3", "QA published book.mp3", "audio/mpeg", durationMs = 5000, sizeBytes = 2000)
        try {
            app.library.dao.save(book.copy(finished = true, positionMs = 1234, acquisitionUri = "downpour:$first"))
            DownpourDownloads(app.library).attachDownloaded(first, listOf(asset), "completed-qa-job")
            val attached = app.library.dao.book(book.id)!!
            assertEquals("completed-qa-job", attached.acquisitionId)
            assertEquals("downpour", attached.acquisitionSourceId)
            assertEquals(asset.uri, attached.tracks.single().uri)
            assertTrue(attached.finished); assertEquals(1234L, attached.positionMs)
            app.library.dao.save(attached.copy(acquisitionUri = "downpour:$newer"))
            try { repository.attachDownloaded(first, listOf(asset.copy(uri = "file:///stale.mp3")), "stale-job"); fail("Stale attachment accepted") }
            catch (_: IllegalStateException) { }
            assertEquals("downpour:$newer", app.library.dao.book(book.id)!!.acquisitionUri)
            assertEquals(attached.tracks, app.library.dao.book(book.id)!!.tracks)
        } finally { app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) } }
    }

    @Test fun exactEditionLinkAndUnknownStateNeverOfferDownloadOrOwnership() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val opened = mutableListOf<String>()
        val uri = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        val repository = DownpourDownloads(app.library)
        repository.access.beginSession()
        repository.access.beginAutomaticCheck(sample)
        repository.access.finishAutomaticCheck(sample)
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides uri) {
            DesignComponent(ThemeMode.DARK) { DownpourBookActions(app, repository, sample) }
        } }
        compose.onNodeWithText("Downpour ownership not verified").assertIsDisplayed()
        compose.onNodeWithText("Sign in / check").assertIsDisplayed()
        compose.onNodeWithText("Download").assertDoesNotExist()
        compose.onNodeWithText("Open edition on Downpour").performClick()
        compose.runOnIdle { assertEquals(listOf(DownpourSource.productUrl(sample.id)), opened) }
        DesignCapture.capture(compose, "downpour-inline-unknown-fixture-dark", hasText("Downpour ownership not verified"),
            "Constructed inline unknown-state fixture; no account/ownership/download evidence", ThemeMode.DARK, "downpour-owned", captureScope = "component")
    }

    @Test fun onlyActionableExactEditionExportShowsDownloadAndRefreshCanRevokeIt() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val repository = DownpourDownloads(app.library)
        val session = repository.access.beginSession()
        repository.access.beginAutomaticCheck(sample)
        repository.access.finishAutomaticCheck(sample)
        compose.setContent { DesignComponent(ThemeMode.DARK) { DownpourBookActions(app, repository, sample) } }
        fun observe(content: String) {
            compose.runOnIdle { repository.access.observe(session, sample, DownpourAccessStore.LIBRARY_URL,
                "<section class='shopify-section--my-library'><div class='bookshelf-data-container'><product-item><a href='/products/${sample.id}'>Sample edition</a><span data-format='audiobook'>Audiobook</span>$content</product-item></div></section>") }
        }
        observe("<button data-action='play-book'>Play</button>")
        compose.onNodeWithText("In your Downpour library. File download not verified.").assertIsDisplayed()
        compose.onNodeWithText("Download").assertDoesNotExist()
        observe("This Title is App Exclusive<button>Download</button>")
        compose.onNodeWithText("In your Downpour library. This edition is app exclusive.").assertIsDisplayed()
        compose.onNodeWithText("Download").assertDoesNotExist()
        observe("<button>Download title</button>")
        compose.onNodeWithText("In your Downpour library. Download available.").assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsDisplayed()
        compose.onNodeWithText("Refresh").assertIsDisplayed()
        DesignCapture.capture(compose, "downpour-inline-export-fixture-dark", hasText("Download"),
            "Constructed exact audiobook export-control fixture, no real account or provider file", ThemeMode.DARK, "downpour-owned", captureScope = "component")
        compose.runOnIdle { repository.access.invalidate(session) }
        compose.onNodeWithText("Downpour ownership not verified").assertIsDisplayed()
        compose.onNodeWithText("Download").assertDoesNotExist()
    }
}
