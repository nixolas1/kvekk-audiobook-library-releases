package app.mybooks

import app.mybooks.data.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryMetadataTest {
    private val local = Book(id = "keep", title = "Old", sourceId = "audible", sourceBookId = "ASIN000001", durationMs = 3_600_000, sizeBytes = 500,
        releaseDate = "2020-01-01", narrator = "Narrator", positionMs = 77, trackIndex = 2, finished = true, lastPlayedAt = 5, addedAt = 3,
        tracks = listOf(AudioTrack("file:///a", "a", 1000, true)), acquisitionId = "job")

    @Test fun omittedSourceValuesDoNotEraseKnownMetadata() {
        val merged = mergeBookMetadata(local, Book(title = "New", sourceId = "audible", sourceBookId = "ASIN000001"))
        assertEquals("New", merged.title)
        assertEquals(3_600_000L, merged.durationMs); assertEquals(500L, merged.sizeBytes)
        assertEquals("2020-01-01", merged.releaseDate); assertEquals("Narrator", merged.narrator)
    }

    @Test fun mergeKeepsIdTracksAndHistory() {
        val merged = mergeBookMetadata(local, Book(title = "New", sourceId = "audible", sourceBookId = "ASIN000001"))
        assertEquals(local.copy(title = "New"), merged)
        assertEquals("keep", merged.id)
    }

    @Test fun sourceValuesFillUnknownsAndMeasuredLocalAudioWins() {
        val remote = Book(title = "T", sourceId = "audible", sourceBookId = "ASIN000001", durationMs = 9, sizeBytes = 9, releaseDate = "2024-02-02", narrator = "New N")
        val noAudio = mergeBookMetadata(local.copy(tracks = emptyList()), remote)
        assertEquals(9L, noAudio.durationMs); assertEquals("2024-02-02", noAudio.releaseDate); assertEquals("New N", noAudio.narrator)
        val unknownLocal = mergeBookMetadata(Book(id = "x", title = "A", durationMs = 0, releaseDate = null), remote)
        assertEquals(9L, unknownLocal.durationMs); assertEquals(9L, unknownLocal.sizeBytes)
        val measured = mergeBookMetadata(local.copy(tracks = listOf(AudioTrack("u", "n", 1000, true, sizeBytes = 400))), remote)
        assertEquals(3_600_000L, measured.durationMs); assertEquals(500L, measured.sizeBytes)
    }

    @Test fun trackSizeRoundTripsAndOldJsonDecodesAsUnknown() {
        val tracks = listOf(AudioTrack("u", "n", 5, true, false, 1234))
        assertEquals(tracks, TrackConverter().decode(TrackConverter().encode(tracks)))
        assertEquals(0L, TrackConverter().decode("""[{"uri":"u","name":"n","duration":5}]""").single().sizeBytes)
        assertNull(Book(title = "x").releaseDate)
    }
}
