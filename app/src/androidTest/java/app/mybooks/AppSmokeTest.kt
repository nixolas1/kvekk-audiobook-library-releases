package app.mybooks

import app.mybooks.sources.audible.AudibleSource

import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** The bottom-bar item, not the top-bar title of the same name: only the item is clickable. */
    private fun tab(label: String) = hasClickAction() and hasText(label)

    /** A restored unfinished listen opens Now Playing at launch; close it so the tabs underneath can be driven. */
    private fun dismissRestoredPlayer() {
        runCatching { compose.waitUntil(2_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty() } }
        if (compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithContentDescription("Close player").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Close player").fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test fun navigationReachesRealScreens() {
        dismissRestoredPlayer()
        compose.onNode(tab("Library")).assertIsSelected()
        compose.onNode(tab("Discover")).performClick()
        compose.onNodeWithText("For you").assertExists()
        compose.onNodeWithText("Explore").performClick()
        compose.onNodeWithText("Rate books you’ve finished").assertIsDisplayed()
        compose.onNodeWithText("Browse the catalogs").performScrollTo().performClick()
        compose.onAllNodes(hasText("Search title, author or series")).onFirst().assertExists()

        compose.onNode(tab("Library")).performClick()
        compose.onNode(tab("Library")).assertIsSelected()
        compose.onNode(hasClickAction() and hasText("Books")).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText("Downloads", substring = true)).assertIsDisplayed()

        compose.onNode(tab("Profile")).performClick()
        compose.onNode(hasClickAction() and hasText("Sources")).performClick()
        compose.onNode(hasClickAction() and hasText("Marketplace")).assertIsDisplayed()
        compose.onAllNodes(hasText("AudiobookDB")).onFirst().assertIsDisplayed()

        // Back returns to the Profile menu, where a pasted link can still start a download.
        compose.onNodeWithContentDescription("Back to Profile").performClick()
        compose.onNode(hasClickAction() and hasText("Download from a link")).performClick()
        compose.onNodeWithText("New download").assertIsDisplayed()
        compose.onNodeWithText("Book title (optional)").assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText("Cancel")).performClick()
        compose.onNodeWithText("New download").assertDoesNotExist()
    }

    @Test fun reselectingBottomTabsReturnsToRootWhileSwitchingPreservesState() {
        dismissRestoredPlayer()
        compose.onNode(tab("Library")).performClick()
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("retained query")
        compose.onNode(tab("Profile")).performClick()
        compose.onNode(hasClickAction() and hasText("Sources")).performClick()
        compose.onNode(tab("Library")).performClick()
        compose.onNodeWithText("retained query").assertIsDisplayed()
        compose.onNode(tab("Library")).performClick()
        compose.onNodeWithText("retained query").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search library").assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText("Books")).assertIsSelected()
        compose.onNode(hasClickAction() and hasText("Downloads", substring = true)).performClick()
        compose.onNode(tab("Library")).performClick()
        compose.onNode(hasClickAction() and hasText("Books")).assertIsSelected()

        compose.onNode(tab("Profile")).performClick()
        compose.onNodeWithContentDescription("Back to Profile").assertIsDisplayed()
        compose.onNode(tab("Profile")).performClick()
        compose.onNodeWithContentDescription("Back to Profile").assertDoesNotExist()
        compose.onNode(hasClickAction() and hasText("Sources")).assertIsDisplayed()

        compose.onNode(tab("Discover")).performClick()
        // Use the top-bar search request too: its old request must not reopen Explore after reset.
        compose.onNodeWithContentDescription("Search all books").performClick()
        compose.onAllNodes(hasText("Search title, author or series")).onFirst().assertIsDisplayed()
        compose.onNode(tab("Library")).performClick()
        compose.onNode(tab("Discover")).performClick()
        compose.onAllNodes(hasText("Search title, author or series")).onFirst().assertIsDisplayed()
        compose.onNode(tab("Discover")).performClick()
        compose.onNode(hasClickAction() and hasText("For you")).assertIsSelected()
        compose.onAllNodes(hasText("Search title, author or series")).assertCountEquals(0)
    }

    @Test fun savedBookStartsDownloadWithoutRepeatingNameOrFolder(): Unit = runBlocking {
        val app = compose.activity.application as AudiobookApp
        val before = app.preferences.state.value
        val title = "One tap download check"
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        // An invalid transport fails locally: this UI test must never contact a real source.
        val book = Book(title = title, acquisitionUri = "http://invalid.example/book.m4b", acquisitionKind = "HTTP")
        try {
            app.preferences.update(before.copy(folder = "content://test/audio", librarySort = LibrarySort.ADDED))
            app.library.dao.save(book)
            compose.onNode(tab("Library")).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(title).performClick()
            compose.onNode(hasClickAction() and hasText("Download audio")).performClick()
            compose.waitUntil(5_000) { app.transfers.jobs.value.any { it.title == title } }
            assertEquals(title, app.transfers.jobs.value.first { it.title == title }.title)
            // Starting a download lands on Library > Downloads, with no name or folder prompt in between.
            compose.onNodeWithText("Book title (optional)").assertDoesNotExist()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasClickAction() and hasText("Downloads", substring = true)).assertIsDisplayed()
            compose.onNodeWithText("Choose audio files").assertDoesNotExist()
        } finally {
            app.preferences.update(before)
            app.transfers.jobs.value.filter { it.title == title }.forEach { app.transfers.cancel(it.id) }
            app.library.dao.allBooks().filter { it.title == title }.forEach { app.library.dao.removeBook(it) }
        }
    }

    @Test fun removingManagedAudioKeepsProgressAndImportedOriginals() = runBlocking {
        val app = compose.activity.application as AudiobookApp
        val owned = File(app.filesDir, "managed-check.wav").apply { writeBytes(byteArrayOf(1,2,3)) }
        val imported = File(app.cacheDir, "imported-check.wav").apply { writeBytes(byteArrayOf(4,5,6)) }
        val book = Book(title = "Storage ownership check", tracks = listOf(
            AudioTrack(Uri.fromFile(owned).toString(), owned.name, managed = true),
            AudioTrack(Uri.fromFile(imported).toString(), imported.name, managed = false)), positionMs = 1234, finished = true)
        app.library.dao.save(book)
        app.library.removeAudio(book)
        val kept = app.library.dao.book(book.id)!!
        assertEquals(1234L, kept.positionMs); assertTrue(kept.finished)
        assertFalse(owned.exists()); assertTrue(imported.exists())
        assertEquals(listOf(book.tracks[1]), kept.tracks)
    }

    @Test fun downloadRetryKeepsSavedMetadataAndHistory() = runBlocking {
        val app = compose.activity.application as AudiobookApp
        val source = "https://audio.example.org/${java.util.UUID.randomUUID()}/verification.m4b"
        val saved = Book(title = "Download identity check", author = "Original Author", acquisitionUri = source,
            sourceId = "test-catalog", sourceBookId = "identity", positionMs = 1234, finished = true)
        app.library.dao.save(saved)
        val asset = AudioTrack("content://test/verified", "Verification.m4b", managed = true)
        val jobId = java.util.UUID.randomUUID().toString()
        repeat(2) { app.library.acceptDownload(jobId, saved.title, source, "HTTP", listOf(asset)) }
        val matching = app.library.dao.allBooks().filter { it.acquisitionUri == source }
        assertEquals(1, matching.size)
        assertEquals(saved.id, matching.single().id)
        assertEquals("Original Author", matching.single().author)
        assertEquals(1234L, matching.single().positionMs)
        assertTrue(matching.single().finished)
        assertEquals(jobId, matching.single().acquisitionId)
    }

    @Test fun accountSyncKeepsSavedBookHistoryAndAudio() = runBlocking {
        val app = compose.activity.application as AudiobookApp
        val sourceId = AudibleSource.LIBRARY_SOURCE_ID
        val saved = Book(title = "Saved title", sourceId = "audible", sourceBookId = java.util.UUID.randomUUID().toString(),
            finished = true, positionMs = 1234, tracks = listOf(AudioTrack("file:///retained.mp3", "retained.mp3")))
        app.library.dao.save(saved)
        val remote = Book(title = "Updated title", author = "Author", sourceId = sourceId, sourceBookId = saved.sourceBookId)
        repeat(2) { app.library.mergeSourceBooks(listOf(SourceLibraryBook(remote)), setOf("audible", sourceId)) }
        val matches = app.library.dao.allBooks().filter { it.sourceBookId == saved.sourceBookId }
        assertEquals(1, matches.size)
        val merged = matches.single()
        assertEquals(saved.id, merged.id)
        assertEquals(saved.tracks, merged.tracks)
        assertEquals(saved.positionMs, merged.positionMs)
        assertTrue(merged.finished)
        assertEquals("Updated title", merged.title)
        assertEquals(saved.id, app.library.add(saved.copy(id = "do-not-insert"), setOf("audible", sourceId)))
        assertEquals(sourceId, app.library.dao.book(saved.id)!!.sourceId)
    }

    @Test fun missingFolderGrantDoesNotForgetManagedFiles() = runBlocking {
        val app = compose.activity.application as AudiobookApp
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ANotGrantedForThisTest/document/primary%3ANotGrantedForThisTest%2FBook.m4b"
        val book = Book(title = "Lost folder check", tracks = listOf(AudioTrack(uri, "Book.m4b", managed = true)))
        app.library.dao.save(book)
        val failure = runCatching { app.library.removeAudio(book) }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(book.tracks, app.library.dao.book(book.id)!!.tracks)
    }

    @Test fun importedAudioPlaysAndPersistsPosition() {
        val app = compose.activity.application as AudiobookApp
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = File(app.cacheDir, "playback-check.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> fixture.outputStream().use { input.copyTo(it) } }
        val book = Book(title = "Playback verification", author = "Generated test audio", tracks = listOf(AudioTrack(Uri.fromFile(fixture).toString(), fixture.name, 4000)))
        runBlocking { app.library.dao.save(book) }
        lateinit var player: PlaybackConnection
        compose.runOnUiThread { player = PlaybackConnection(compose.activity); player.play(book) }
        try {
            compose.waitUntil(timeoutMillis = 15000) { player.state.value.positionMs >= 1000 }
            compose.runOnUiThread { player.pause() }
            compose.waitUntil(timeoutMillis = 5000) { runBlocking { (app.library.dao.book(book.id)?.positionMs ?: 0) >= 1000 } }
            assertEquals(book.id, player.state.value.bookId)
        } finally { compose.runOnUiThread { player.release() } }
    }

    @Test fun chapterPlaylistAdvancesAndResumesTheCurrentChapter() {
        val app = compose.activity.application as AudiobookApp
        val fixture = File(app.cacheDir, "chapter-check.wav")
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
            fixture.outputStream().use { input.copyTo(it) }
        }
        val uri = Uri.fromFile(fixture).toString()
        val book = Book(title = "Chapter playlist check", tracks = listOf(
            AudioTrack(uri, "Chapter 1.wav", 4000), AudioTrack(uri, "Chapter 2.wav", 4000)))
        runBlocking { app.library.dao.save(book) }
        lateinit var player: PlaybackConnection
        compose.runOnUiThread { player = PlaybackConnection(compose.activity); player.play(book) }
        try {
            compose.waitUntil(15_000) { player.state.value.durationMs > 0 && player.state.value.playing }
            compose.runOnUiThread { player.seek(player.state.value.durationMs - 300) }
            compose.waitUntil(5_000) { player.state.value.trackIndex == 1 && player.state.value.positionMs >= 300 }
            compose.runOnUiThread { player.pause() }
            compose.waitUntil(5_000) { runBlocking {
                app.library.dao.book(book.id)?.let { it.trackIndex == 1 && it.positionMs >= 300 } == true
            } }
            val saved = runBlocking { app.library.dao.book(book.id)!! }
            assertEquals("Chapter 2.wav", player.state.value.trackName)
            assertTrue(saved.positionMs >= 300)
            compose.runOnUiThread { player.stop(); player.play(saved) }
            compose.waitUntil(5_000) { player.state.value.trackIndex == 1 && player.state.value.playing }
            assertEquals("Chapter 2.wav", player.state.value.trackName)
        } finally { compose.runOnUiThread { player.pause(); player.release() } }
    }
}
