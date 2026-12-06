package app.mybooks.playback

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.Assert.*
import org.junit.Test

class VoiceSearchBookTest {
    private fun book(id: String, title: String, played: Long = 0, finished: Boolean = false) =
        Book(id = id, title = title, author = "Writer", lastPlayedAt = played, finished = finished,
            tracks = listOf(AudioTrack("file:///books/$id.m4b", title)))

    @Test fun searchSelectsMatchingLocalAudioWithoutAcquisition() {
        val local = book("local", "The Long Journey")
        val remote = book("remote", "The Long Journey").copy(tracks = listOf(AudioTrack("https://example.com/book.m4b", "Remote")))
        assertEquals(local, voiceSearchBook(listOf(remote, local), "long journey"))
        assertNull(voiceSearchBook(listOf(remote, local), "unrelated"))
        assertNull(voiceSearchBook(listOf(remote), "long journey"))
    }

    @Test fun blankVoiceRequestResumesLatestUnfinishedLocalListen() {
        val older = book("older", "Older", 10)
        val latest = book("latest", "Latest", 20)
        val finished = book("finished", "Finished", 30, finished = true)
        assertEquals(latest, voiceSearchBook(listOf(finished, older, latest), "  "))
        assertNull(voiceSearchBook(listOf(book("unplayed", "Unplayed")), null))
    }
}
