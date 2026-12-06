package app.mybooks.data

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class LibraryIdentityJourneyTest {
    @Test fun audibleSaveThenAbbDownloadKeepsOneBookAndItsPlaybackState() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        val key = UUID.randomUUID().toString()
        val saved = Book(id = "saved-$key", title = "Level One God 2: A LitRPG Adventure", author = "Zscel",
            sourceId = "audible.owned", sourceBookId = key, series = "Level One God #2")
        val offer = Book(title = "Level One God 2", author = saved.author, sourceId = "audiobookbay", sourceBookId = "abb-$key", series = saved.series)
        val asset = AudioTrack("file:///identity-$key.m4b", "book.m4b", 60_000, managed = true, sizeBytes = 100)
        try {
            app.library.add(saved)
            val target = app.library.add(offer)
            assertEquals(saved.id, target)
            app.library.dao.save(requireNotNull(app.library.dao.book(target)).copy(acquisitionUri = "magnet:$key", acquisitionKind = "TORRENT"))
            app.library.dao.persistProgress(PlaybackProgress(target, 0, 12_345, 100))
            app.library.dao.saveBookmark(Bookmark(id = "mark-$key", bookId = target, title = "Keep", trackIndex = 0, positionMs = 12_345))
            app.library.acceptDownload("job-$key", saved.title, "magnet:$key", "TORRENT", listOf(asset), "audiobookbay")
            val attached = requireNotNull(app.library.dao.book(target))
            assertEquals(listOf(asset), attached.tracks)
            assertEquals(12_345L, attached.positionMs)
            assertEquals(key, attached.sourceBookId)
            assertEquals("audiobookbay", attached.acquisitionSourceId)
            assertEquals(1, app.library.dao.allBooks().count { it.id == target || it.sourceBookId == offer.sourceBookId })
            assertEquals("Keep", app.library.identityBookmarks(target).first().single { it.id == "mark-$key" }.title)
        } finally { app.library.dao.book(saved.id)?.let { app.library.dao.removeBook(it) } }
    }

    @Test fun retainedOldRowsSharePresentationBookmarksAndExplicitFinishedMutation() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa"))
        val key = UUID.randomUUID().toString()
        val saved = Book(id = "saved-$key", title = "All These Worlds: Bobiverse, Book 3", author = "Dennis E. Taylor",
            sourceId = "audible", sourceBookId = key, series = "Bobiverse #3", finished = true)
        val downloaded = saved.copy(id = "audio-$key", title = "All These Worlds", sourceId = "audiobookbay", sourceBookId = "abb-$key", finished = false,
            tracks = listOf(AudioTrack("file:///identity-$key.m4b", "book", 60_000, sizeBytes = 100)), acquisitionUri = "magnet:$key", positionMs = 4321)
        try {
            app.library.dao.save(saved); app.library.dao.save(downloaded)
            app.library.dao.saveBookmark(Bookmark(id = "mark-$key", bookId = saved.id, title = "Saved note", trackIndex = 0, positionMs = 200))
            val visible = app.library.books.first().filter { it.id in setOf(saved.id, downloaded.id) }.single()
            assertEquals(downloaded.id, visible.id)
            assertTrue(visible.finished)
            assertEquals(setOf(saved.id, downloaded.id), app.library.identityMemberIds(setOf(visible.id)))
            assertEquals(saved.id, app.library.identityBookmarks(visible.id).first().single { it.id == "mark-$key" }.bookId)
            app.library.setFinished(visible.id, false)
            assertFalse(requireNotNull(app.library.dao.book(saved.id)).finished)
            assertFalse(requireNotNull(app.library.dao.book(downloaded.id)).finished)
            assertEquals(4321L, app.library.dao.book(downloaded.id)?.positionMs)
            assertEquals(saved.sourceBookId, app.library.dao.book(saved.id)?.sourceBookId)
        } finally { listOf(saved.id, downloaded.id).forEach { id -> app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } } }
    }
}
