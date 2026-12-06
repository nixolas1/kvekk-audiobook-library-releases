package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class BackupCodecTest {
    private fun backup(book: Book = Book(id = "book", title = "Example", positionMs = 5000)) = LibraryBackup(books = listOf(book), follows = listOf(Follow("author", "Example Author")), feedback = emptyList())
    @Test fun roundTripPreservesListeningAndBookmarks() {
        val original = backup().copy(bookmarks = listOf(Bookmark(id = "mark", bookId = "book", title = "Remember", note = "A note", trackIndex = 1, positionMs = 1234)))
        assertEquals(original, BackupCodec.decode(BackupCodec.encode(original)))
    }
    @Test fun portableCopyNeverGrantsDeletionOrExportsAcquisitionTokens() {
        val book = Book(id = "book", title = "Example", acquisitionUri = "https://host/file?token=secret", acquisitionId = "job", acquisitionSourceId = "audiobookbay", tracks = listOf(AudioTrack("file:///private/path", "Chapter 1", managed = true, offlinePackage = true)))
        val safe = BackupCodec.portableBook(book)
        val encoded = BackupCodec.encode(backup(safe))
        assertFalse(encoded.contains("secret")); assertFalse(encoded.contains("/private/path"))
        assertFalse(safe.tracks.single().managed); assertFalse(safe.tracks.single().offlinePackage)
        assertNull(safe.acquisitionSourceId)
        assertEquals("Chapter 1", safe.tracks.single().name)
    }
    @Test fun rejectsFutureVersionAndMalformedRecordsBeforeRestore() {
        for (bad in listOf("{}", "not json", BackupCodec.encode(backup().copy(version = 2)), BackupCodec.encode(backup().copy(books = listOf(backup().books.single(), backup().books.single()))))) {
            assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(bad) }
        }
    }
    @Test fun brokenTrackRowsDoNotHideOtherTracks() {
        val tracks = TrackConverter().decode("""[{"uri":"content://example/one","name":"One"},{"name":"broken"},{"uri":"content://example/two","name":"Two"}]""")
        assertEquals(listOf("One", "Two"), tracks.map { it.name })
        assertTrue(TrackConverter().decode("not json").isEmpty())
    }
}
