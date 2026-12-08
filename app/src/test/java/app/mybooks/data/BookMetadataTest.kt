package app.mybooks.data

import app.mybooks.sources.LocalRecommender
import app.mybooks.sources.discoverySeries
import org.junit.Assert.*
import org.junit.Test

class BookMetadataTest {
    @Test fun existingRowsAreBoundedWithoutChangingAudioOrProgress() {
        val original = Book(id = "saved", title = "T".repeat(320), author = "Writer ".repeat(50),
            series = "S".repeat(220), narrator = "N".repeat(320), positionMs = 123,
            tracks = listOf(AudioTrack("content://original/audio", "original.m4b")))
        val bounded = original.normalizedMetadata()
        assertEquals(300, bounded.title.length)
        assertTrue(bounded.author.length <= 300)
        assertEquals(200, bounded.series!!.length)
        assertEquals(300, bounded.narrator!!.length)
        assertEquals(original.tracks, bounded.tracks)
        assertEquals(original.positionMs, bounded.positionMs)
        assertEquals(original.id, bounded.id)
        assertEquals(bounded, bounded.normalizedMetadata())
        assertEquals(LocalRecommender.authorsOf(bounded.author), LocalRecommender.authorsOf(original.author))
        assertEquals(discoverySeries(bounded.series), discoverySeries(original.series))
    }

    @Test fun existingOrdinaryRowKeepsItsSeriesRecovery() {
        val known = Book(id = "known", title = "Saga: Volume 9", author = "A Writer", series = "Saga #9")
        val local = Book(id = "local", title = "Volume 9 Saga", author = " A Writer\t", positionMs = 456)
        val resolved = resolveLibrarySeries(listOf(local, known).map { it.normalizedMetadata() })
        assertEquals(local.copy(author = "A Writer", series = "Saga #9"), resolved.first())
        assertEquals(setOf("neil gaiman", "terry pratchett"), LocalRecommender.authorsOf("Neil Gaiman & Terry Pratchett"))
        assertEquals("Saga", discoverySeries("Saga #9"))
        assertEquals("saga", LocalRecommender.seriesKey("Saga #9"))
    }
}
