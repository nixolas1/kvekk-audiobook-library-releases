package app.mybooks.playback

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ListeningTimelineTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun `legacy journal without preaction position remains readable and returns to recorded point`() {
        // This is the stored shape from before timeline undo positions were introduced.
        val legacy = """[{"id":"old-seek","bookId":"book","action":"Seek","occurredAt":1700000000000,"trackIndex":2,"positionMs":45000,"chapter":"Chapter three","remainingMs":90000}]"""
        val event = json.decodeFromString<List<ListeningEvent>>(legacy).single()

        assertNull(event.before)
        assertEquals(HistoryPosition(2, 45_000, "Chapter three"), event.returnPosition)
        assertEquals(90_000L, event.remainingMs)
        assertEquals("old-seek", event.id)
    }

    @Test fun `cross file seek preserves before and after chapters through journal round trip`() {
        val before = HistoryPosition(1, 359_000, "Before the crossing")
        val event = ListeningEvent(id = "cross-track", bookId = "book", action = "Seek",
            occurredAt = 1_700_000_000_001, trackIndex = 3, positionMs = 12_000,
            chapter = "After the crossing", remainingMs = 500_000, before = before)

        val restored = json.decodeFromString<List<ListeningEvent>>(json.encodeToString(listOf(event))).single()

        assertEquals(event, restored)
        assertEquals(before, restored.before)
        assertEquals(before, restored.returnPosition)
        assertEquals(3, restored.trackIndex)
        assertEquals(12_000L, restored.positionMs)
        assertEquals("After the crossing", restored.chapter)
        assertNotEquals(HistoryPosition(restored.trackIndex, restored.positionMs, restored.chapter), restored.returnPosition)
    }

    @Test fun `return target preserves zero at a track boundary rather than using after position`() {
        val event = ListeningEvent(id = "previous-chapter", bookId = "book", action = "Seek",
            occurredAt = 1_700_000_000_002, trackIndex = 0, positionMs = 580_000,
            chapter = "Earlier chapter", before = HistoryPosition(1, 0, "Next chapter"))

        val restored = json.decodeFromString<ListeningEvent>(json.encodeToString(event))

        assertEquals(HistoryPosition(1, 0, "Next chapter"), restored.returnPosition)
        assertEquals(580_000L, restored.positionMs)
        assertNull(restored.remainingMs)
    }

    @Test fun `mixed old and new events retain independent return targets`() {
        val mixed = """[
            {"id":"pause","bookId":"book","action":"Paused","occurredAt":1,"trackIndex":0,"positionMs":10000,"chapter":"Opening"},
            {"id":"seek","bookId":"book","action":"Seek","occurredAt":2,"trackIndex":1,"positionMs":20000,"chapter":"Second","before":{"trackIndex":0,"positionMs":10000,"chapter":"Opening"}}
        ]"""
        val events = json.decodeFromString<List<ListeningEvent>>(mixed)

        assertNull(events[0].before)
        assertEquals(HistoryPosition(0, 10_000, "Opening"), events[0].returnPosition)
        assertEquals(HistoryPosition(0, 10_000, "Opening"), events[1].returnPosition)
        assertEquals(1, events[1].trackIndex)
        assertEquals(20_000L, events[1].positionMs)
    }
}
