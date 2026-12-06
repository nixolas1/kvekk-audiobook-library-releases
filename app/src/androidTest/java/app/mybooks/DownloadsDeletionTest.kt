package app.mybooks

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.ui.DownloadsScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private fun requireQaPackage() {
    val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    assumeTrue("Needs a QA package id ending in .discoveryqa (found $pkg); refusing to touch real data.", pkg.endsWith(".discoveryqa"))
}

/** Pure UI: fixtures are passed in directly, so there is no network, database or file access. */
@RunWith(AndroidJUnit4::class)
class DownloadsDeletionUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val deleted = CopyOnWriteArrayList<String>()
    private val played = CopyOnWriteArrayList<String>()
    private val resumed = CopyOnWriteArrayList<String>()

    @Before fun guard() = requireQaPackage()

    private fun show(jobs: List<TransferJob>, books: List<Book>) = compose.setContent {
        MaterialTheme {
            DownloadsScreen(jobs, books, onPlay = { played += it.id }, onDiscover = {},
                onPause = {}, onResume = { resumed += it }, onCancel = {}, onSelection = { _, _ -> }, onDeleteDownload = { deleted += it.id })
        }
    }

    private fun job(id: String, title: String, state: String) =
        TransferJob(id, title, "https://example.invalid/$id", TransferKind.HTTP, state, progress = if (state == TransferStates.READY) 1f else .5f,
            downloadedBytes = 5_000_000, totalBytes = 10_000_000)

    private fun book(id: String, title: String, track: AudioTrack) = Book(id = id, title = title, acquisitionId = "job-$id", tracks = listOf(track))

    private val delete get() = hasClickAction() and hasText("Delete download")

    @Test fun managedDownloadOffersDeleteAndConfirmingReportsItsBookOnce() {
        val title = "Deletable managed book"
        show(listOf(job("job-m1", title, TransferStates.READY)), listOf(book("m1", title, AudioTrack("file:///x/a.m4b", "a.m4b", managed = true))))

        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(delete).performClick()
        compose.onNodeWithText("Delete downloaded audio?").assertIsDisplayed()
        // The list row and the dialog body both name the book.
        assertTrue(compose.onAllNodes(hasText(title, substring = true)).fetchSemanticsNodes().size >= 2)
        compose.onNode(hasClickAction() and hasText("Keep download")).assertIsDisplayed()
        compose.runOnIdle { assertTrue("Opening the dialog must not delete", deleted.isEmpty()) }

        compose.onNode(hasClickAction() and hasText("Delete audio")).performClick()
        compose.waitUntil(5_000) { deleted.isNotEmpty() }
        compose.onNodeWithText("Delete downloaded audio?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("m1"), deleted.toList()) }
    }

    @Test fun keepingTheDownloadClosesTheDialogWithoutDeleting() {
        val title = "Kept offline package book"
        show(listOf(job("job-p1", title, TransferStates.READY)),
            listOf(book("p1", title, AudioTrack("file:///x/p.m4b", "p.m4b", offlinePackage = true))))

        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(delete).performClick()
        compose.onNodeWithText("Delete downloaded audio?").assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText("Keep download")).performClick()
        compose.onNodeWithText("Delete downloaded audio?").assertDoesNotExist()
        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(delete).assertIsDisplayed()
        compose.runOnIdle { assertTrue(deleted.isEmpty()) }
    }

    @Test fun importedOnlyReadyBookPlaysButCannotDeleteAudio() {
        val title = "Imported only book"
        show(listOf(job("job-i1", title, TransferStates.READY)), listOf(book("i1", title, AudioTrack("file:///x/i.m4b", "i.m4b"))))

        compose.onNode(hasClickAction() and hasContentDescription("Play Imported only book")).assertIsDisplayed()
        compose.onNodeWithContentDescription("Download options for Imported only book").performClick()
        compose.onNode(delete).assertDoesNotExist()
        compose.onNodeWithText("Show files (1)").performClick()
        compose.onNode(hasClickAction() and hasContentDescription("Play Imported only book")).performClick()
        compose.runOnIdle { assertEquals(listOf("i1"), played.toList()); assertTrue(deleted.isEmpty()) }
    }

    @Test fun unfinishedDownloadKeepsCancelAndHasNoDelete() {
        show(listOf(job("job-d1", "Still downloading", TransferStates.DOWNLOADING)), emptyList())

        compose.onNodeWithContentDescription("Pause Still downloading").assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText("Cancel")).assertDoesNotExist()
        compose.onNodeWithContentDescription("Download options for Still downloading").performClick()
        compose.onNode(hasClickAction() and hasText("Cancel")).assertIsDisplayed()
        compose.onNode(delete).assertDoesNotExist()
    }

    @Test fun failedDownloadKeepsCauseVisibleAndRetryDirectlyAvailable() {
        val failure = job("failed", "Interrupted book", TransferStates.FAILED).copy(error = "Storage is full. Free some space and retry.")
        show(listOf(failure), emptyList())
        compose.onNodeWithText(failure.error!!).assertIsDisplayed()
        compose.onNodeWithContentDescription("Retry Interrupted book").performClick()
        compose.runOnIdle { assertEquals(listOf("failed"), resumed.toList()) }
        compose.onNodeWithContentDescription("Download options for Interrupted book").performClick()
        compose.onNode(hasClickAction() and hasText("Cancel")).assertIsDisplayed()
    }

    @Test fun olderDownloadRemainsDeletableAfterItsQueueHistoryWasTrimmed() {
        val older = book("older", "Older downloaded book", AudioTrack("file:///x/older.m4b", "older.m4b", managed = true))
        show(emptyList(), listOf(older))
        compose.onNodeWithText("No downloads").assertDoesNotExist()
        compose.onNodeWithText(older.title).assertIsDisplayed()
        compose.onNode(hasContentDescription("Download options for", substring = true)).performClick()
        compose.onNode(delete).performClick()
        compose.onNode(hasClickAction() and hasText("Delete audio")).performClick()
        compose.runOnIdle { assertEquals(listOf(older.id), deleted.toList()) }
    }
}

/** Real files inside the app's private storage, using unique names; only this test's rows and files are removed. */
@RunWith(AndroidJUnit4::class)
class LibraryRemoveAudioFilesTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as AudiobookApp
    private val files = mutableListOf<File>()
    private val bookIds = mutableListOf<String>()

    @Before fun guard() = requireQaPackage()

    @org.junit.After fun cleanUp() = runBlocking {
        bookIds.forEach { id -> app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } }
        files.forEach { it.delete() }
    }

    private fun tempFile(prefix: String): File =
        File(context.filesDir, "$prefix-${UUID.randomUUID()}.m4b").apply { writeText("test audio"); files += this }

    @Test fun removeAudioDeletesManagedFileOnlyAndKeepsBookHistoryAndImportedTrack() = runBlocking {
        val managedFile = tempFile("deletion-test-managed")
        val importedFile = tempFile("deletion-test-imported")
        val managed = AudioTrack(Uri.fromFile(managedFile).toString(), managedFile.name, managed = true)
        val imported = AudioTrack(Uri.fromFile(importedFile).toString(), importedFile.name)
        val book = Book(title = "Deletion test book", tracks = listOf(managed, imported), trackIndex = 1, positionMs = 12_345,
            finished = true, lastPlayedAt = 99_000)
        bookIds += book.id
        app.library.dao.save(book)
        assertTrue(managedFile.exists() && importedFile.exists())

        app.library.removeAudio(book)

        assertFalse("Managed file must be deleted", managedFile.exists())
        assertTrue("Imported file must be preserved", importedFile.exists())
        val after = requireNotNull(app.library.dao.book(book.id)) { "Book must remain in the library" }
        assertEquals(listOf(imported), after.tracks)
        assertTrue(after.finished)
        assertEquals(12_345L, after.positionMs)
        assertEquals(1, after.trackIndex)
        assertEquals(99_000L, after.lastPlayedAt)
        assertEquals("Deletion test book", after.title)
    }
}
