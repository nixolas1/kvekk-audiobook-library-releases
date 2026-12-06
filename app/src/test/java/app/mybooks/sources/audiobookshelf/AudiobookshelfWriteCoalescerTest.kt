package app.mybooks.sources.audiobookshelf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookshelfWriteCoalescerTest {
    private var now = 1_000L
    private var writes = 0
    private fun coalescer(fail: () -> Boolean = { false }) = AudiobookshelfWriteCoalescer(20_000, { now }) { if (fail()) error("disk"); writes++ }

    @Test fun oneTickPerSecondWritesOncePerInterval() {
        val c = coalescer()
        repeat(60) { c.markDirty(); now += 1_000 }
        // First tick writes, then at 20s and 40s: 3 writes over 60 ticks instead of 60.
        assertEquals(3, writes)
    }
    @Test fun flushWritesOnlyWhenDirty() {
        val c = coalescer()
        c.flush(); assertEquals(0, writes)
        c.markDirty(); now += 1_000; c.markDirty(); assertEquals(1, writes)
        c.flush(); assertEquals(2, writes); assertFalse(c.isDirty)
        c.flush(); assertEquals(2, writes)
    }
    @Test fun tickerFlushesTrailingChangeOnceDue() {
        val c = coalescer()
        c.markDirty(); now += 5_000; c.markDirty()
        c.flushIfDue(); assertEquals(1, writes); assertTrue(c.isDirty)
        now += 15_000; c.flushIfDue(); assertEquals(2, writes); assertFalse(c.isDirty)
    }
    @Test fun durableWriteSuppressesRedundantFlush() {
        val c = coalescer()
        c.markDirty(); now += 1_000; c.markDirty(); c.noteWritten(); c.flush(); assertEquals(1, writes)
    }
    @Test fun failedWriteStaysDirtyAndRetries() {
        var fail = true
        val c = coalescer { fail }
        runCatching { c.markDirty() }
        assertTrue(c.isDirty); fail = false; c.flush(); assertEquals(1, writes); assertFalse(c.isDirty)
    }
}
