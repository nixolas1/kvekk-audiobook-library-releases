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
    @Test fun rejectsOversizedFieldsInEveryPersistedRecordBeforeRestore() {
        val huge = "x".repeat(BackupCodec.MAX_FIELD_CHARS + 1)
        val books = listOf(
            Book(id = "book", title = "Example", author = huge),
            Book(id = "book", title = "Example", description = huge),
            Book(id = "book", title = "Example", sourceBookId = huge),
            Book(id = "book", title = "Example", tracks = listOf(AudioTrack(huge, "Chapter"))),
            Book(id = "book", title = "Example", tracks = listOf(AudioTrack("missing://audio/0", huge))),
        )
        val invalid = books.map(::backup) + listOf(
            backup().copy(follows = listOf(Follow("author", huge))),
            backup().copy(feedback = listOf(DiscoveryFeedback("key", huge, "interested", 0))),
            backup().copy(feedback = listOf(DiscoveryFeedback(huge, "{}", "interested", 0))),
            backup().copy(feedback = listOf(DiscoveryFeedback("key", "{}", huge, 0))),
        )
        invalid.forEach { document ->
            assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(BackupCodec.encode(document)) }
        }
    }
    @Test fun rejectsAggregateRowSizeButPreservesOrdinaryLongTrackLists() {
        val ordinary = backup(Book(id = "book", title = "Example", tracks = List(5000) { AudioTrack("missing://audio/$it", "Chapter $it") }))
        assertEquals(ordinary, BackupCodec.decode(BackupCodec.encode(ordinary)))
        val oversized = backup(Book(id = "book", title = "Example", tracks = List(300) { AudioTrack("missing://audio/$it", "x".repeat(4000)) }))
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(BackupCodec.encode(oversized)) }
    }
    @Test fun portableTasteDropsEveryLinkAndActionField() {
        val book = app.mybooks.sources.CatalogBook("downpour", "book-example", "Example", "Author", audioUrl = "https://example.org/audio",
            audioKind = "http", sourceUrl = "https://example.org/source", coverUrl = "https://example.org/image",
            goodreadsUrl = "https://example.org/review", audibleUrl = "https://example.org/audible", availabilityLabel = "Available")
        val feedback = DiscoveryFeedback("work", kotlinx.serialization.json.Json.encodeToString(app.mybooks.sources.CatalogBook.serializer(), book), "liked", 1)
        val safe = portableBackupFeedback(feedback)!!
        assertFalse(safe.bookJson.contains("https://"))
        assertFalse(safe.bookJson.contains("Available"))
        assertEquals("liked", safe.verdict)
        assertNull(portableBackupFeedback(feedback.copy(bookJson = "not json")))
    }
    @Test fun invalidNativeBindingsAreClearedBeforeRestoreMatching() {
        val original = Book(id = "book", title = "Kept", sourceId = "downpour", sourceBookId = "../invalid", positionMs = 4200)
        val safe = BackupCodec.decode(BackupCodec.encode(backup(original))).books.single()
        assertEquals(original.copy(sourceId = null, sourceBookId = null), safe)
        val valid = original.copy(sourceBookId = "book-example")
        assertEquals(valid, BackupCodec.decode(BackupCodec.encode(backup(valid))).books.single())
        assertNull(original.copy(sourceId = "librofm", sourceBookId = "invalid").withValidNativeBinding().sourceId)
        assertNull(original.copy(sourceId = "audible", sourceBookId = "invalid").withValidNativeBinding().sourceId)
    }
}
