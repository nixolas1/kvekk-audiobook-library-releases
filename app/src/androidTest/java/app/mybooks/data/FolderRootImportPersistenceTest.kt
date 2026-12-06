package app.mybooks.data

import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class FolderRootImportPersistenceTest {
    @Test fun scanDoesNotWriteAndConfirmationPreservesDuplicateProgress(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val app = context.applicationContext as AudiobookApp
        val before = app.library.dao.allBooks()
        val root = File(context.cacheDir, "root-import-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val first = File(root, "Grouped book").apply { mkdirs() }
        val second = File(root, "Another book").apply { mkdirs() }
        fun audio(folder: File, name: String): File = File(folder, name).also { target ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input -> target.outputStream().use(input::copyTo) }
        }
        audio(first, "Chapter 1.wav"); audio(first, "Chapter 2.wav"); audio(second, "One.wav")
        try {
            val preview = app.library.previewFolderRoot(DocumentFile.fromFile(root))
            assertEquals(2, preview.available)
            assertTrue(preview.books.all { it.book.author == "Unknown author" })
            assertEquals(before, app.library.dao.allBooks())
            val cancelled = launch { app.library.previewFolderRoot(DocumentFile.fromFile(root)) }
            cancelled.cancelAndJoin()
            assertEquals(before, app.library.dao.allBooks())
            // A different import can complete while the review is open.
            val duplicate = preview.books.first { it.book.tracks.size == 2 }.book.copy(id = "root-existing-${java.util.UUID.randomUUID()}")
            app.library.dao.save(duplicate)
            app.library.dao.persistProgress(PlaybackProgress(duplicate.id, 1, 3210, 99))
            val added = app.library.confirmFolderRoot(preview, preview.books.map { it.key }.toSet())
            assertEquals(1, added.added)
            assertEquals(1, added.alreadyPresent)
            val preserved = app.library.dao.book(duplicate.id)!!
            assertEquals(duplicate.tracks, preserved.tracks)
            assertEquals(3210L, preserved.positionMs)
            assertEquals(1, preserved.trackIndex)
            val repeated = app.library.confirmFolderRoot(preview, preview.books.map { it.key }.toSet())
            assertEquals(0, repeated.added)
            assertEquals(2, repeated.alreadyPresent)
            assertTrue(File(first, "Chapter 2.wav").exists())
        } finally {
            app.library.dao.allBooks().filter { book -> book.tracks.any { Uri.parse(it.uri).path?.startsWith(root.path) == true } }
                .forEach { app.library.dao.removeBook(it) }
            root.deleteRecursively()
        }
    }

    @Test fun treeChildAndFilePickerAliasesAreOneRecording() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa")
        val document = "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FA%2Fbook.mp3"
        val child = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FA%2Fbook.mp3"
        assertEquals(importedAudioIdentity(document), importedAudioIdentity(child))
        val original = Book(id = "alias", title = "Existing", tracks = listOf(AudioTrack(document, "Book")), positionMs = 2000)
        val candidate = FolderRootCandidate("folder", Book(title = "Candidate", tracks = listOf(AudioTrack(child, "Book"))))
        val plan = planFolderRootImport(listOf(original), listOf(candidate))
        assertTrue(plan.additions.isEmpty())
        assertEquals(1, plan.alreadyPresent)
        assertEquals(2000L, original.positionMs)
    }
}
