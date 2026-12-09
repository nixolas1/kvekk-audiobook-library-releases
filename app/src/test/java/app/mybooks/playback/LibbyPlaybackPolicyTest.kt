package app.mybooks.playback

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class LibbyPlaybackPolicyTest {
    private val loan = Book(title = "Loan", sourceId = "no.deichman.libby", acquisitionKind = "LIBBY",
        acquisitionUri = "libby:card:42", tracks = listOf(AudioTrack("file:///saved/loan.mp3", "Part 1", managed = true)))

    @Test fun playBlocksManagedLoanExportsWithoutChangingTheirData() {
        assertTrue(blocksManagedLibbyPlayback(loan, true))
        assertFalse(blocksManagedLibbyPlayback(loan, false))
        assertEquals("file:///saved/loan.mp3", loan.tracks.single().uri)
        assertEquals("LIBBY", loan.acquisitionKind)
    }

    @Test fun importedAndOwnedAudioRemainPlayableEvenWithLibbyCatalogMetadata() {
        assertFalse(blocksManagedLibbyPlayback(loan.copy(tracks = loan.tracks.map { it.copy(managed = false) }), true))
        assertFalse(blocksManagedLibbyPlayback(loan.copy(acquisitionKind = null, acquisitionUri = null), true))
        assertFalse(blocksManagedLibbyPlayback(loan.copy(acquisitionKind = "HTTP", acquisitionUri = "https://owned.example/audio", acquisitionSourceId = "librivox"), true))
        assertTrue(blocksManagedLibbyPlayback(loan.copy(sourceId = "goodreads", acquisitionKind = null, acquisitionUri = null,
            acquisitionSourceId = "no.deichman.libby"), true))
    }
}
