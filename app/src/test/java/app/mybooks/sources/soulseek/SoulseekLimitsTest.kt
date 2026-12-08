package app.mybooks.sources.soulseek

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class SoulseekLimitsTest {
    private fun response(peer: String, files: List<SoulseekSearchFile>) = SoulseekSearchResponse(peer, 1, files, true, 0, 0)
    @Test fun searchBudgetCapsPeerResponsesAndTotalFiles() {
        val budget = SoulseekSearchBudget()
        val files = List(1000) { SoulseekSearchFile("Audiobooks/Book/Chapter $it.mp3", 100) }
        assertTrue(budget.add("peer", response("peer", files)))
        assertTrue(budget.add("peer", response("peer", files)))
        assertFalse(budget.add("peer", response("peer", files)))
        assertTrue(budget.add("other", response("other", files)))
        assertTrue(budget.add("other", response("other", files)))
        assertFalse(budget.add("third", response("third", files)))
        assertEquals(4000, budget.snapshot().sumOf { it.files.size })
    }
    @Test fun searchBudgetCapsResponseCountAndPathStorageSeparately() {
        val responses = SoulseekSearchBudget()
        repeat(SoulseekLimits.MAX_RESPONSES) { index ->
            assertTrue(responses.add("peer$index", response("peer$index", emptyList())))
        }
        assertFalse(responses.add("extra", response("extra", emptyList())))
        val paths = SoulseekSearchBudget()
        val path = List(4) { "a".repeat(220) }.joinToString("/") + "/chapter.mp3"
        val files = List(1000) { SoulseekSearchFile(path, 100) }
        assertTrue(paths.add("peer", response("peer", files)))
        assertFalse(paths.add("other", response("other", files)))
        assertEquals(1000, paths.snapshot().single().files.size)
    }
    @Test fun admissionRequiresActivityAndCapsRateAndAddressSlots() {
        var now = 0L
        val requests = SoulseekPeerAdmission { now }
        assertFalse(requests.admit(active = false))
        repeat(64) { assertTrue(requests.admit(active = true)) }
        assertFalse(requests.admit(active = true))
        now = 60_000_000_000L
        assertTrue(requests.admit(active = true))
        val sockets = SoulseekConnectionBudget<Int>()
        repeat(6) { assertTrue(sockets.acquire(it, "peer-$it")) }
        assertFalse(sockets.acquire(6, "search-extra"))
        assertTrue(sockets.acquire(7, "download-a", download = true))
        assertTrue(sockets.acquire(8, "download-b", download = true))
        assertFalse(sockets.acquire(9, "download-c", download = true))
        val victim = sockets.searchVictim("download-c")!!
        sockets.release(victim)
        assertTrue(sockets.acquire(9, "download-c", download = true))
        sockets.clear()
        assertTrue(sockets.acquire(10, "same-peer", download = true))
        assertTrue(sockets.acquire(11, "same-peer", download = true))
        assertFalse(sockets.acquire(12, "same-peer", download = true))
        assertNull(sockets.searchVictim("same-peer"))
    }
    @Test fun idleTimeoutIsDistinctFromPartialFrameTimeout() {
        val idle = object : java.io.InputStream() { override fun read(): Int = throw java.net.SocketTimeoutException() }
        try { SoulseekProtocol.readFrame(idle); fail("Expected idle timeout") }
        catch (_: SoulseekIdleTimeoutException) { }
        val partial = object : java.io.InputStream() {
            var first = true
            override fun read(): Int {
                if (first) { first = false; return 16 }
                throw java.net.SocketTimeoutException()
            }
        }
        try { SoulseekProtocol.readFrame(partial); fail("Expected partial frame failure") }
        catch (e: java.net.SocketTimeoutException) { assertFalse(e is SoulseekIdleTimeoutException) }
    }
    @Test fun inactiveSearchTokenIsDiscardedBeforeParsingResults() {
        val raw = LittleEndianWriter().apply { writeString("peer"); writeInt32(99) }.toByteArray()
        val frame = LittleEndianWriter().apply {
            writeInt32(SoulseekProtocol.PEER_FILE_SEARCH_RESPONSE)
            writeRaw(SoulseekProtocol.zlibCompress(raw))
        }.toByteArray()
        assertTrue(SoulseekProtocol.decodePeerMessage(frame) { false } is PeerMessage.Unknown)
        try { SoulseekProtocol.decodePeerMessage(frame) { true }; fail("Active response must include results") }
        catch (_: SoulseekException) { }
    }
    @Test fun ordinaryControlFramesHaveASmallerLimitThanSearchFrames() {
        val frame = LittleEndianWriter().apply { writeInt32(1024); writeInt32(SoulseekProtocol.PEER_QUEUE_UPLOAD) }.toByteArray()
        try { SoulseekProtocol.readFrame(ByteArrayInputStream(frame), maxControlBytes = 512); fail("Expected control cap") }
        catch (_: SoulseekException) { }
    }
    @Test fun dropsOversizedPathsBeforeGroupingAndCache() {
        val bad = SoulseekSearchFile("Audiobooks/" + "x".repeat(256) + "/chapter.mp3", 100)
        val budget = SoulseekSearchBudget()
        assertTrue(budget.add("peer", response("peer", listOf(bad))))
        assertTrue(budget.snapshot().single().files.isEmpty())
        assertTrue(SoulseekGrouping.group("Book", listOf(response("peer", listOf(bad)))).isEmpty())
        assertEquals("", SoulseekGrouping.cleanSegment(" ".repeat(256)))
    }
    @Test fun frameReadsRequireAnActualBodyAndRejectOverBudgetLengths() {
        val header = LittleEndianWriter().apply { writeInt32(SoulseekProtocol.MAX_FRAME_BYTES + 1) }.toByteArray()
        try { SoulseekProtocol.readFrame(ByteArrayInputStream(header)); fail("Expected cap") } catch (_: SoulseekException) { }
        val short = LittleEndianWriter().apply { writeInt32(128); writeByte(1) }.toByteArray()
        try { SoulseekProtocol.readFrame(ByteArrayInputStream(short)); fail("Expected truncation") } catch (_: java.io.EOFException) { }
    }
}
