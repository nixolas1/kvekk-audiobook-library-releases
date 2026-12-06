package app.mybooks.playback

import org.junit.Assert.*
import app.mybooks.ui.previewRemainingTime
import org.junit.Test

class BookPreviewUrlTest {
    @Test fun countdownUsesMeasuredSampleDurationAndBoundsItsPosition() {
        assertNull(previewRemainingTime(0, 0))
        assertEquals("2:03", previewRemainingTime(123_000, 0))
        assertEquals("1:02", previewRemainingTime(123_000, 61_100))
        assertEquals("0:00", previewRemainingTime(123_000, 200_000))
        assertEquals("2:03", previewRemainingTime(123_000, -100))
    }

    @Test fun onlyExplicitHttpsUrlsWithoutCredentialsOrFragmentsReachThePreviewEngine() {
        assertTrue(validPreviewUrl("https://samples.audible.com/fixture.mp3"))
        assertTrue(validPreviewUrl("https://samples.libro.fm/fixture.m4a"))
        listOf("http://samples.example/book.mp3", "file:///book.m4b", "content://books/1", "magnet:?xt=fixture",
            "https://account:secret@samples.example/book.mp3", "https://samples.example:8443/book.mp3", "https://samples.example/book.mp3#part",
            "https://samples.example/book.mp3\n", "https:///book.mp3").forEach { assertFalse(it, validPreviewUrl(it)) }
    }
}
