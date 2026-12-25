package app.mybooks

import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ListeningSettings
import app.mybooks.data.LibrarySort
import app.mybooks.downloads.TorrentFileChoice
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.ui.DownloadsScreen
import app.mybooks.ui.MarketplaceScreen
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Bottom-bar item, not the top-bar title of the same name: only the item is clickable. */
private fun tab(label: String) = hasClickAction() and hasText(label)

private fun androidx.compose.ui.test.junit4.ComposeTestRule.waitForText(text: String, substring: Boolean = false, timeoutMs: Long = 10_000) =
    waitUntil(timeoutMs) { onAllNodes(hasText(text, substring)).fetchSemanticsNodes().isNotEmpty() }

private fun androidx.compose.ui.test.junit4.ComposeTestRule.waitUntilGone(text: String, substring: Boolean = false, timeoutMs: Long = 10_000) =
    waitUntil(timeoutMs) { onAllNodes(hasText(text, substring)).fetchSemanticsNodes().isEmpty() }

/** Back goes to the focused window, which is the dialog when one is open. */
private fun pressBack() {
    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
}

/**
 * Listener journeys on the real activity and database, with no network dependence: every book is seeded locally
 * and every transport is either never started or fails locally. Each test removes only the rows and files it
 * created and restores the preferences it changed; books left by other tests are never touched.
 */
@RunWith(AndroidJUnit4::class)
class ListeningJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private lateinit var prefsBefore: ListeningSettings
    private val seeded = mutableListOf<String>()
    private val files = mutableListOf<File>()

    @Before fun snapshotPreferences() { prefsBefore = app.preferences.state.value }

    @After fun cleanUp() = runBlocking {
        app.preferences.update(prefsBefore)
        seeded.forEach { id -> app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } }
        files.forEach { it.delete() }
    }

    private fun seed(book: Book): Book { seeded += book.id; runBlocking { app.library.dao.save(book) }; return book }

    private fun fixtureCopy(): File {
        val file = File(app.cacheDir, "journey-${UUID.randomUUID()}.wav").also { files += it }
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private fun openLibrary() { compose.onNode(tab("Library")).performClick(); compose.onNode(tab("Library")).assertIsSelected() }

    /** A new, unique title sorts first under "recently added", so it is on screen without scrolling. */
    private fun unique(prefix: String) = "$prefix ${UUID.randomUUID().toString().take(8)}"

    @Test fun emptyLibraryOffersBrowseBooksInsteadOfSearchAndImport() {
        assumeTrue("Needs an empty library; this device already holds books from other tests",
            runBlocking { app.library.dao.allBooks() }.isEmpty())
        openLibrary()
        compose.waitForText("Browse books")
        compose.onNodeWithText("Find your first listen").assertIsDisplayed()
        // Fresh Books keeps familiar destinations; import stays in its overflow.
        compose.onNodeWithContentDescription("Search library").assertIsDisplayed()
        compose.onNodeWithContentDescription("Library options").assertIsDisplayed()
        compose.onNodeWithText("Import audio files").assertDoesNotExist()
        compose.onNode(hasClickAction() and hasText("Browse books")).performClick()
        compose.onNode(tab("Discover")).assertIsSelected()
        compose.onNodeWithContentDescription("Search all books").assertIsDisplayed()
    }

    @Test fun libraryWithBooksOffersSearchAndTucksImportAwayInOptions() {
        app.preferences.update(prefsBefore.copy(librarySort = LibrarySort.ADDED))
        val title = unique("Searchable journey")
        seed(Book(title = title, author = "Journey Author"))
        openLibrary()
        compose.waitForText(title)
        compose.onNodeWithText("Import audio files").assertDoesNotExist()
        compose.onNodeWithContentDescription("Library options").performClick()
        compose.onNode(hasClickAction() and hasText("Import audio files")).assertIsDisplayed()
        pressBack()
        compose.waitUntilGone("Import audio files")

        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("zzz-no-such-book")
        compose.waitForText("No books match", substring = true)
        compose.onAllNodes(hasText(title)).assertCountEquals(0)
        compose.onNode(hasClickAction() and hasText("Clear search")).performClick()
        compose.waitForText(title)
    }

    @Test fun removingABookFromItsDetailsNeedsConfirmationAndKeepsTheAudioFile() {
        app.preferences.update(prefsBefore.copy(librarySort = LibrarySort.ADDED))
        val audio = fixtureCopy()
        val original = audio.readBytes()
        val title = unique("Remove journey")
        // Even app-managed audio stays on disk: removing from the library only forgets the book and its history.
        val book = seed(Book(title = title, tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 4000, managed = true)), positionMs = 1500))
        openLibrary()
        compose.waitForText(title)
        compose.onNodeWithText(title).performClick()
        val remove = hasClickAction() and hasText("Remove from library")

        compose.onNode(remove).performScrollTo().performClick()
        compose.waitForText("Remove from library?")
        compose.onNode(hasClickAction() and hasText("Keep book")).performClick()
        compose.waitUntilGone("Remove from library?")
        assertNotNull("Keep book must not delete anything", runBlocking { app.library.dao.book(book.id) })

        compose.onNode(remove).performScrollTo().performClick()
        compose.waitForText("Remove from library?")
        compose.onNode(hasClickAction() and hasText("Remove book")).performClick()
        compose.waitUntil(10_000) { runBlocking { app.library.dao.book(book.id) } == null }
        compose.waitForText("Removed from library. Audio files kept.")
        compose.waitUntilGone(title)
        assertTrue("The local audio file must survive removing the book", audio.exists())
        assertArrayEquals(original, audio.readBytes())
    }

    @Test fun firstTorrentDownloadAsksHowToDownloadBeforeStartingAnything() {
        assumeTrue("Needs a signed-out TorBox", !app.torBox.isAuthenticated())
        app.preferences.update(prefsBefore.copy(librarySort = LibrarySort.ADDED, torrentChoiceMade = false, useTorBox = false))
        val title = unique("Torrent journey")
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
        seed(Book(title = title, acquisitionUri = magnet, acquisitionKind = "TORRENT"))
        val jobsBefore = app.transfers.jobs.value.map { it.id }.toSet()
        openLibrary()
        compose.waitForText(title)
        compose.onNodeWithText(title).performClick()
        compose.onNode(hasClickAction() and hasText("Download audio")).performClick()

        compose.waitForText("How would you like to download?")
        compose.onNode(hasClickAction() and hasText("Connect TorBox")).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText("Download on this phone")).assertIsDisplayed()
        // Asking must not enqueue anything or record a choice the person has not made.
        assertEquals(jobsBefore, app.transfers.jobs.value.map { it.id }.toSet())
        assertTrue(app.transfers.jobs.value.none { it.source == magnet })
        assertFalse(app.preferences.state.value.torrentChoiceMade)

        pressBack()
        compose.waitUntilGone("How would you like to download?")
        assertEquals(jobsBefore, app.transfers.jobs.value.map { it.id }.toSet())
        assertFalse(app.preferences.state.value.torrentChoiceMade)
    }
}

/** DownloadsScreen driven directly with job and book state, so every transfer state is reachable without a network. */
@RunWith(AndroidJUnit4::class)
class DownloadsScreenListenerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val played = CopyOnWriteArrayList<String>()
    private val paused = CopyOnWriteArrayList<String>()
    private val cancelled = CopyOnWriteArrayList<String>()
    private val selections = CopyOnWriteArrayList<Pair<String, Set<Int>>>()

    private fun show(jobs: List<TransferJob>, books: List<Book> = emptyList()) = compose.setContent {
        MaterialTheme {
            DownloadsScreen(jobs, books, onPlay = { played += it.id }, onDiscover = {},
                onPause = { paused += it }, onResume = {}, onCancel = { cancelled += it }, onSelection = { id, files -> selections += id to files })
        }
    }

    private fun job(id: String, title: String, state: String, files: List<TorrentFileChoice> = emptyList(), selected: Set<Int>? = null) =
        TransferJob(id, title, "https://example.invalid/$id", TransferKind.HTTP, state, progress = if (state == TransferStates.READY) 1f else .5f,
            downloadedBytes = 5_000_000, totalBytes = 10_000_000, files = files, selectedFiles = selected)

    private fun file(index: Int, name: String, bytes: Long = 2_000_000) = TorrentFileChoice(index, name, bytes)

    @Test fun libroStartupStaysIndeterminateUntilBytesArrive() {
        assumeTrue(compose.activity.packageName == "app.mybooks.redesignqa")
        var current by mutableStateOf(app.mybooks.downloads.JobRecord("startup", "Sample · Libro.fm startup", "librofm:fixture", TransferKind.HTTP_SET, 0).apply {
            state = TransferStates.DOWNLOADING; totalBytes = 1000
        }.toJob())
        compose.setContent {
            app.mybooks.design.DesignComponent(app.mybooks.data.ThemeMode.LIGHT) {
                androidx.compose.foundation.layout.Column {
                    androidx.compose.material3.Text("Sample transfer state · no live download")
                    DownloadsScreen(listOf(current), emptyList(), {}, {}, {}, {}, {}, { _, _ -> })
                }
            }
        }
        compose.onNodeWithText("Starting…").assertIsDisplayed()
        compose.onNodeWithText("0%").assertDoesNotExist()
        val indicator = compose.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate))
        indicator.assertExists()
        app.mybooks.design.DesignCapture.capture(compose, "downloads-starting-context-light", hasText("Starting…"),
            "Full Downloads screen fixture with labelled synthetic Libro HTTP_SET state, known metadata total but no transferred bytes",
            app.mybooks.data.ThemeMode.LIGHT, fixtureCase = "download-startup", captureScope = "component")
        compose.runOnIdle { current = current.copy(downloadedBytes = 250, progress = .25f, progressKnown = true) }
        compose.onNodeWithText("Downloading").assertIsDisplayed()
        compose.onNodeWithText("25%", substring = true).assertIsDisplayed()
        compose.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(.25f, 0f..1f))).assertExists()
    }

    @Test fun completedDownloadOffersPlayForItsBookAndListsItsFiles() {
        val ready = job("job-ready", "Finished download", TransferStates.READY, listOf(file(0, "01 Intro.mp3"), file(1, "02 Story.mp3")))
        val book = Book(id = "book-ready", title = "Finished download", acquisitionId = "job-ready", tracks = listOf(AudioTrack("file:///x/01.mp3", "01 Intro.mp3"), AudioTrack("file:///x/02.mp3", "02 Story.mp3")))
        // A finished job with no playable book and a cancelled one are not downloads the listener should see.
        val orphan = job("job-orphan", "Orphan download", TransferStates.READY)
        val gone = job("job-gone", "Cancelled download", TransferStates.CANCELLED)
        show(listOf(ready, orphan, gone), listOf(book))

        compose.onNodeWithText("Finished download").assertIsDisplayed()
        compose.onNodeWithText("Ready to play", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Orphan download").assertDoesNotExist()
        compose.onNodeWithText("Cancelled download").assertDoesNotExist()
        compose.onNodeWithText("Play when ready").assertDoesNotExist()
        compose.onNodeWithText("No downloads").assertDoesNotExist()

        val playBounds = compose.onNodeWithContentDescription("Play Finished download").fetchSemanticsNode().boundsInRoot
        compose.onAllNodes(hasText("01 Intro.mp3", substring = true)).assertCountEquals(0)
        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(hasClickAction() and hasText("Show files (2)")).performClick()
        compose.onNode(hasClickAction() and hasText("Hide files")).assertDoesNotExist()
        compose.onNode(hasText("01 Intro.mp3", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("02 Story.mp3", substring = true)).assertIsDisplayed()
        assertEquals("Opening files keeps the primary action fixed", playBounds,
            compose.onNodeWithContentDescription("Play Finished download").fetchSemanticsNode().boundsInRoot)
        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(hasClickAction() and hasText("Hide files")).performClick()
        compose.onAllNodes(hasText("01 Intro.mp3", substring = true)).assertCountEquals(0)

        compose.onNodeWithContentDescription("Play Finished download").performClick()
        compose.runOnIdle { assertEquals(listOf("book-ready"), played.toList()) }
    }

    @Test fun completedDownloadWithoutFileListFallsBackToItsSavedAudio() {
        val ready = job("job-saved", "Saved audio download", TransferStates.READY)
        val book = Book(id = "book-saved", title = "Saved audio download", acquisitionId = "job-saved",
            tracks = listOf(AudioTrack("file:///x/a.m4b", "Chapter A.m4b"), AudioTrack("file:///x/b.m4b", "Chapter B.m4b")))
        show(listOf(ready), listOf(book))
        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(hasClickAction() and hasText("Show files (2)")).performClick()
        compose.onNode(hasText("Chapter A.m4b", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("Chapter B.m4b", substring = true)).assertIsDisplayed()
    }

    @Test fun savingDownloadExplainsWhereAudioGoesWithoutAutoplay() {
        val saving = job("job-saving", "Saving download", TransferStates.PUBLISHING,
            listOf(file(0, "Part 1.mp3", 5_000_000), file(1, "Cover.jpg", 100_000)), selected = setOf(0))
        show(listOf(saving))

        compose.onNodeWithText("Saving to your library").assertIsDisplayed()
        compose.onNode(hasText("Copying the audio into your folder", substring = true)).assertDoesNotExist()
        compose.onNodeWithContentDescription("Download options for Saving download").performClick()
        compose.onNodeWithText("Show details").performClick()
        compose.onNode(hasText("Copying the audio into your folder", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Ready to play").assertDoesNotExist()
        compose.onNode(hasClickAction() and hasContentDescription("Play ", substring = true)).assertDoesNotExist()

        compose.onNodeWithText("Play when ready").assertDoesNotExist()

        // Only the files chosen for this download are listed.
        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(hasClickAction() and hasText("Show files (1)")).performClick()
        compose.onNode(hasText("Part 1.mp3", substring = true)).assertIsDisplayed()
        compose.onAllNodes(hasText("Cover.jpg", substring = true)).assertCountEquals(0)

        compose.onNodeWithContentDescription("Pause Saving download").performClick()
        compose.onNodeWithContentDescription("Download options for Saving download").performClick()
        compose.onNode(hasClickAction() and hasText("Cancel")).performClick()
        compose.runOnIdle { assertEquals(listOf("job-saving"), paused.toList()); assertEquals(listOf("job-saving"), cancelled.toList()) }
    }

    private fun saveProgressScreenshot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.cacheDir, name).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun audibleDownloadShowsPercentageAndTimeRemaining() {
        show(listOf(job("audible", "Audible download", TransferStates.DOWNLOADING).copy(
            kind = TransferKind.AAXC, estimatedRemainingSeconds = 90)))
        compose.onNodeWithText("About 2 min left in this step", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Total time: estimating…", substring = true).assertDoesNotExist()
        compose.onNode(hasText("of", substring = true)).assertIsDisplayed()
        saveProgressScreenshot("download-progress.png")
    }

    @Test fun preparationShowsCurrentPassProgressWithoutDownloadedByteCount() {
        show(listOf(job("audible", "Audible preparation", TransferStates.PROCESSING).copy(
            kind = TransferKind.AAXC, progress = .25f, estimatedRemainingSeconds = 23,
            preparationStep = "VERIFYING", detail = "Checking audio")), listOf(Book(title = "Existing library book")))
        compose.onNodeWithText("25% · Under 1 min left in this step").assertIsDisplayed()
        compose.onNodeWithText("3/4 · Checking audio").assertIsDisplayed()
        saveProgressScreenshot("preparation-progress.png")
        compose.onAllNodes(hasText("MB", substring = true)).assertCountEquals(0)
        compose.onNode(hasClickAction() and hasContentDescription("Play ", substring = true)).assertDoesNotExist()
    }

    @Test fun convertingAudibleDownloadOffersStartListeningPrimaryButton() {
        val jobId = java.util.UUID.randomUUID().toString()
        val converting = job(jobId, "Converting Audible book", TransferStates.PROCESSING).copy(
            kind = TransferKind.AAXC,
            progress = .26f,
            estimatedTotalRemainingSeconds = 420,
            preparationStep = app.mybooks.downloads.AudioPreparationStep.CONVERTING.name,
            detail = "Converting audio",
        )
        val bookState = mutableStateOf(Book(
            id = "book-converting",
            title = "Converting Audible book",
            acquisitionId = jobId,
            tracks = listOf(AudioTrack(app.mybooks.playback.AudibleEncryptedPlayback.uri(jobId), "Converting Audible book (converting)", offlinePackage = true)),
        ))
        val jobState = mutableStateOf(converting)
        compose.setContent {
            app.mybooks.ui.AppTheme(app.mybooks.data.ThemeMode.DARK) {
                androidx.compose.material3.Surface {
                    DownloadsScreen(listOf(jobState.value), listOf(bookState.value), onPlay = { played += it.id }, onDiscover = {},
                        onPause = { paused += it }, onResume = {}, onCancel = { cancelled += it }, onSelection = { id, files -> selections += id to files })
                }
            }
        }
        compose.onNodeWithText("2/4 · Converting audio").assertIsDisplayed()
        compose.onNodeWithText("Start listening").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("book-converting"), played.toList()) }
        saveProgressScreenshot("converting-start-listening-dark.png")

        compose.runOnIdle { bookState.value = bookState.value.copy(positionMs = 60_000L) }
        compose.onNodeWithText("Continue listening").assertIsDisplayed()

        compose.runOnIdle {
            jobState.value = converting.copy(state = TransferStates.DOWNLOADING, preparationStep = null, detail = null)
            bookState.value = bookState.value.copy(tracks = emptyList())
        }
        compose.onNodeWithText("Start listening").assertDoesNotExist()
        compose.onNodeWithText("Continue listening").assertDoesNotExist()
    }

    @Test fun torrentFileChoiceStartsWithAudioSelectedAndReportsTheFinalPick() {
        val choosing = job("job-pick", "Choosing files", TransferStates.SELECTING_FILES,
            listOf(file(0, "01 Part.mp3"), file(1, "notes.txt", 1_000), file(2, "02 Part.mp3")))
        show(listOf(choosing))
        compose.waitForText("Choose audio files")
        // Only audio is ticked by default; unticking one part leaves just the other.
        compose.onNode(hasClickAction() and hasText("02 Part.mp3", substring = true)).performClick()
        compose.onNode(hasClickAction() and hasText("Download selected")).performClick()
        compose.waitUntil(5_000) { selections.isNotEmpty() }
        assertEquals(listOf("job-pick" to setOf(0)), selections.toList())
    }
}

/** The marketplace's Official and Community tabs, against the bundled catalog only: no catalog URL is ever fetched. */
@RunWith(AndroidJUnit4::class)
class SourceMarketplaceProvenanceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val prefs get() = compose.activity.getSharedPreferences("source-marketplace", 0)
    private var communityBefore: Set<String>? = null
    private val installed = CopyOnWriteArrayList<String>()

    @Before fun noCommunityCatalogs() {
        communityBefore = prefs.getStringSet("catalogs", null)?.toSet()
        prefs.edit().remove("catalogs").commit()
    }

    @After fun restoreCommunityCatalogs() {
        prefs.edit().apply { communityBefore?.let { putStringSet("catalogs", it) } ?: remove("catalogs") }.commit()
    }

    private val plugins by lazy {
        val json = InstrumentationRegistry.getInstrumentation().targetContext.assets.open("marketplace.json").bufferedReader().use { it.readText() }
        JSONObject(json).getJSONArray("plugins").let { array -> (0 until array.length()).map { array.getJSONObject(it) } }
    }

    private fun show() = compose.setContent {
        MaterialTheme { MarketplaceScreen(installed = emptyList(), onInstall = { json, _ -> installed += json }, onDismiss = {}) }
    }

    @Test fun officialTabIsTheBundledCatalogAndReviewHandsBackAVerifiedPackage() {
        show()
        val first = plugins.first()
        compose.waitForText(first.getString("name"))
        compose.onNode(hasText("Maintained with Kvekk. Included with the app.")).assertIsDisplayed()
        compose.onAllNodes(hasText("Maintained with Kvekk · v${first.getString("version")}", substring = true)).onFirst().assertExists()
        compose.onAllNodes(hasText("Community catalog", substring = true)).assertCountEquals(0)

        // Install opens the permission review: it hands back the bundled package, checked against the catalog checksum.
        compose.onAllNodes(hasClickAction() and hasText("Install")).onFirst().performClick()
        compose.waitUntil(15_000) { installed.isNotEmpty() }
        assertEquals(1, installed.size)
        assertTrue(JSONObject(installed.single()).getString("id") in plugins.map { it.getString("id") })
    }

    @Test fun communityTabStartsEmptyAndRejectsNonHttpsCatalogsWithoutFetching() {
        show()
        compose.waitForText(plugins.first().getString("name"))
        compose.onNode(hasClickAction() and hasText("Community")).performClick()
        compose.waitForText("No community catalogs added")
        compose.onNode(hasText("The author of a community catalog is not verified.", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Maintained with Kvekk. Included with the app.").assertDoesNotExist()
        compose.onAllNodes(hasText("Maintained with Kvekk · v", substring = true)).assertCountEquals(0)

        compose.onNode(hasClickAction() and hasText("Add catalog")).performClick()
        compose.waitForText("Add GitHub or JSON catalog")
        compose.onNode(hasClickAction() and hasText("Preview")).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("http://insecure.example/catalog.json")
        compose.onNode(hasClickAction() and hasText("Preview")).assertIsEnabled().performClick()
        // The hint under the field is replaced by the reason the link was refused.
        compose.waitUntilGone("A GitHub repository, a catalog JSON", substring = true)
        // Rejected locally: nothing was remembered as a catalog.
        assertNull(prefs.getStringSet("catalogs", null)?.takeIf { it.isNotEmpty() })
    }
}
