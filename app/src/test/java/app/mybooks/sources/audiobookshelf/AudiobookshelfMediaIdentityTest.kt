package app.mybooks.sources.audiobookshelf

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class AudiobookshelfMediaIdentityTest {
    private fun track(url: String, ino: String? = null) = AudiobookshelfTrack(1, "Audio", url, 60.0, 0.0, "audio/mpeg", ino)
    @Test fun replacementWithoutInoChangesBothRevisionAndStableKeyWithoutPersistingUrl() {
        val first = track("https://fixture.invalid/old.mp3?signature=synthetic-private")
        val replaced = first.copy(contentUrl = "https://fixture.invalid/new.mp3?signature=other")
        assertNotEquals(audiobookshelfMediaRevision(listOf(first)), audiobookshelfMediaRevision(listOf(replaced)))
        assertNotEquals(audiobookshelfTrackKey(first), audiobookshelfTrackKey(replaced))
        assertFalse(audiobookshelfTrackKey(first).contains("https"))
        assertFalse(audiobookshelfTrackKey(first).contains("synthetic-private"))
        assertEquals(audiobookshelfTrackKey(first), audiobookshelfTrackKey(first.copy()))
    }
    @Test fun inodeBackedMappingsKeepExistingFingerprintWhenUrlsRotate() {
        val original = track("https://fixture.invalid/old", "123")
        val legacy = MessageDigest.getInstance("SHA-256").digest("123:1:60.0:0.0".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(legacy, audiobookshelfMediaRevision(listOf(original)))
        assertEquals(legacy, audiobookshelfMediaRevision(listOf(original.copy(contentUrl = "https://fixture.invalid/new"))))
    }
    @Test fun unknownAudioIdentityFailsRatherThanReusingUnverifiableStaging() {
        try { audiobookshelfTrackKey(track("")); fail("Missing identity") } catch (_: IllegalStateException) { }
    }
}
