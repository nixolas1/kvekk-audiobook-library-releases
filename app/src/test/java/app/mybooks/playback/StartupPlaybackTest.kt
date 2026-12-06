package app.mybooks.playback

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class StartupPlaybackTest {
    private val older = Book(id = "older", title = "Older listen", lastPlayedAt = 10,
        tracks = listOf(AudioTrack("file:///older.wav", "Older")), positionMs = 1200)
    private val latest = older.copy(id = "latest", title = "Latest listen", lastPlayedAt = 20,
        tracks = listOf(AudioTrack("file:///one.wav", "One"), AudioTrack("file:///two.wav", "Two")), trackIndex = 1, positionMs = 2300)

    @Test fun restoresLatestListenWithItsSavedTrackAndPositionRegardlessOfLibraryOrder() {
        assertEquals(latest, lastListenToRestore(listOf(latest, older)))
        assertEquals(latest, lastListenToRestore(listOf(older, latest)))
    }
    @Test fun finishedLatestDoesNotFallBackToAnOlderUnfinishedListen() {
        assertNull(lastListenToRestore(listOf(older, latest.copy(finished = true))))
    }
    @Test fun removedAudioDoesNotFallBackToAnOlderListen() {
        assertNull(lastListenToRestore(listOf(older, latest.copy(tracks = emptyList()))))
    }
    @Test fun freshLibraryDoesNotSelectAnUnplayedDownload() {
        assertNull(lastListenToRestore(emptyList()))
        assertNull(lastListenToRestore(listOf(latest.copy(lastPlayedAt = 0))))
        assertEquals(older, lastListenToRestore(listOf(older, latest.copy(lastPlayedAt = 0))))
    }
}
