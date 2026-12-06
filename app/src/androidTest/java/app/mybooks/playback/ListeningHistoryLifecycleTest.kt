package app.mybooks.playback

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ListeningHistoryLifecycleTest {
    private val history get() = ListeningHistory.get(InstrumentationRegistry.getInstrumentation().targetContext)
    private fun event(bookId: String) = ListeningEvent(bookId = bookId, action = "Paused", trackIndex = 0,
        positionMs = 1000, chapter = "File one", remainingMs = 9000)

    @Test fun delayedWritesCannotRecreateRemovedHistoryOrCompletion() {
        val id = UUID.randomUUID().toString()
        val entry = event(id)
        val generation = history.generation(id)!!
        history.append(entry, generation)
        history.removeBook(id)
        history.append(entry.copy(id = UUID.randomUUID().toString()), generation)
        history.complete(id, generation)
        history.updateChapter(entry.id, "Embedded chapter", generation)
        assertFalse(history.events.value.any { it.bookId == id })
        assertNotEquals(id, history.completedBookId.value)
        assertNull(history.generation(id))
    }

    @Test fun deliberatePlaybackReopensRestoredBookWithoutAcceptingOldQueuedEvents() {
        val id = UUID.randomUUID().toString()
        val oldGeneration = history.generation(id)!!
        history.removeBook(id)
        history.beginPlayback(id)
        val newGeneration = history.generation(id)!!
        assertNotEquals(oldGeneration, newGeneration)
        history.append(event(id), oldGeneration)
        history.complete(id, oldGeneration)
        assertFalse(history.events.value.any { it.bookId == id })
        assertNotEquals(id, history.completedBookId.value)
        history.append(event(id), newGeneration)
        assertEquals(1, history.events.value.count { it.bookId == id })
        history.removeBook(id)
    }

    @Test fun optionalChapterEnrichmentOnlyUpdatesExistingEvent() {
        val id = UUID.randomUUID().toString()
        val entry = event(id)
        val generation = history.generation(id)!!
        history.append(entry, generation)
        history.updateChapter(entry.id, "Chapter one", generation)
        val updated = history.events.value.single { it.id == entry.id }
        assertEquals("Chapter one", updated.chapter)
        assertEquals(entry.occurredAt, updated.occurredAt)
        assertEquals(entry.remainingMs, updated.remainingMs)
        history.removeBook(id)
        history.updateChapter(entry.id, "Chapter two", generation)
        assertFalse(history.events.value.any { it.id == entry.id })
    }
}
