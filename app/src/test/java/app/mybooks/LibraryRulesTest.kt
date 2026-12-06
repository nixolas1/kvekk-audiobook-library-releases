package app.mybooks

import app.mybooks.data.*
import app.mybooks.playback.inSleepWindow
import org.junit.Assert.*
import org.junit.Test

class LibraryRulesTest {
    @Test fun chaptersHaveNaturalOrder() {
        assertEquals(listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3"), listOf("Chapter 10.mp3", "Chapter 2.mp3", "Chapter 1.mp3").sortedWith(naturalOrder))
        assertTrue(naturalOrder.compare("99999999999999999999999.mp3", "100000000000000000000000.mp3") < 0)
    }
    @Test fun tracksRetainOwnershipThroughPersistence() {
        val tracks = listOf(AudioTrack("content://files/one", "Chapter 1.mp3", 5000, false), AudioTrack("content://files/two", "Chapter 2.mp3", 4000, true))
        assertEquals(tracks, TrackConverter().decode(TrackConverter().encode(tracks)))
    }
    @Test fun sleepWindowCrossesMidnight() {
        assertFalse(inSleepWindow(21, 22)); assertTrue(inSleepWindow(22, 22))
        assertTrue(inSleepWindow(0, 22)); assertTrue(inSleepWindow(5, 22)); assertFalse(inSleepWindow(6, 22))
        assertFalse(inSleepWindow(0, 1)); assertTrue(inSleepWindow(2, 1))
    }
    @Test fun audioExtensionsDoNotIncludeArchivesOrExecutables() {
        assertTrue(isAudioFile("Book.M4B")); assertTrue(isAudioFile("Chapter.opus"))
        assertFalse(isAudioFile("Book.zip")); assertFalse(isAudioFile("book.mp3.exe"))
    }
}
