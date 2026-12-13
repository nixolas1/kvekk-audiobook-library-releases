package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class AudiobookshelfBackgroundWorkTest {
    @Test fun `clean and ineligible pumps suspend without scheduling delays`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var waits = 0
        var writes = 0
        val dirty = launch(start = CoroutineStart.UNDISPATCHED) {
            runAudiobookshelfDirtyPump({ gate.await() }, { 0 }, { writes++ }, { waits++ })
        }
        val retry = launch(start = CoroutineStart.UNDISPATCHED) {
            runAudiobookshelfRetryPump({ gate.await() }, { true }, { writes++ }, { _, _ -> waits++ }, { Unit })
        }
        assertEquals(0, waits)
        assertEquals(0, writes)
        dirty.cancel(); retry.cancel()
        dirty.join(); retry.join()
    }

    @Test fun `continuous progress preserves original persistence deadline`() = runBlocking {
        var now = 0L
        var writes = 0
        val coalescer = AudiobookshelfWriteCoalescer(20_000L, { now }) { writes++ }
        coalescer.markDirty()
        now = 1_000L
        coalescer.markDirty()
        val delays = mutableListOf<Long>()
        var awaits = 0
        try {
            runAudiobookshelfDirtyPump(
                awaitDirty = { if (++awaits > 1) throw CancellationException(); assertTrue(coalescer.dirty.value) },
                delayUntilDue = coalescer::delayUntilDue,
                flush = coalescer::flushIfDue,
                wait = { ms ->
                    delays += ms
                    repeat(19) { now += 1_000L; coalescer.markDirty() }
                }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf(19_000L), delays)
        assertEquals(2, writes)
        assertFalse(coalescer.dirty.value)
    }

    @Test fun `disk failure retains dirty state and uses bounded retry delay`() = runBlocking {
        var fail = true
        val coalescer = AudiobookshelfWriteCoalescer(20_000L, { 0 }) { if (fail) error("disk") }
        runCatching { coalescer.markDirty() }
        val delays = mutableListOf<Long>()
        var awaits = 0
        try {
            runAudiobookshelfDirtyPump(
                { if (++awaits > 2) throw CancellationException() },
                coalescer::delayUntilDue, coalescer::flushIfDue,
                { ms -> delays += ms; if (ms == 10_000L) { assertTrue(coalescer.dirty.value); fail = false } }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf(0L, 10_000L, 0L), delays)
        assertFalse(coalescer.dirty.value)
    }

    @Test fun `retry resets backoff after disconnect and after success`() = runBlocking {
        val delays = mutableListOf<Long>()
        var eligible = true
        var attempts = 0
        var awaits = 0
        try {
            runAudiobookshelfRetryPump(
                awaitEligible = { if (++awaits > 4) throw CancellationException(); eligible = true },
                eligible = { eligible },
                sync = { if (++attempts == 1) error("offline") },
                wait = { ms, _ -> delays += ms; if (delays.size == 2) eligible = false },
                retryKey = { Unit }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf(15_000L, 30_000L, 15_000L, 15_000L), delays)
        assertEquals(3, attempts)
    }

    @Test fun `switching account abandons previous account backoff`() = runBlocking {
        val delays = mutableListOf<Long>()
        var account = "first"
        var attempts = 0
        try {
            runAudiobookshelfRetryPump(
                awaitEligible = { if (delays.size == 3) throw CancellationException() },
                eligible = { true },
                sync = { if (++attempts == 1) error("offline") },
                wait = { ms, _ -> delays += ms; if (delays.size == 2) account = "second" },
                retryKey = { account }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf(15_000L, 30_000L, 15_000L), delays)
        assertEquals(2, attempts)
    }

    @Test fun `connection change before delay registration skips the old deadline`() = runBlocking {
        var account = "first"
        val waited = mutableListOf<Pair<String, Long>>()
        val attempts = mutableListOf<String>()
        try {
            runAudiobookshelfRetryPump(
                awaitEligible = { if (attempts.size == 2) throw CancellationException() },
                eligible = { true },
                sync = { attempts += account; if (account == "first") error("offline") },
                wait = { ms, key ->
                    if (ms == 30_000L) account = "second"
                    if (key == account) waited += key to ms
                },
                retryKey = { account }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf("first" to 15_000L, "second" to 15_000L), waited)
        assertEquals(listOf("first", "second"), attempts)
    }

    @Test fun `failure completing after account switch cannot back off the new account`() = runBlocking {
        var account = "first"
        val waited = mutableListOf<Pair<String, Long>>()
        try {
            runAudiobookshelfRetryPump(
                awaitEligible = { if (waited.size == 2) throw CancellationException() },
                eligible = { true },
                sync = { if (account == "first") { account = "second"; error("connection closed") } },
                wait = { ms, key -> waited += key to ms },
                retryKey = { account }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf("first" to 15_000L, "second" to 15_000L), waited)
    }

    @Test fun `cancellation propagates from writes without retry`() = runBlocking {
        var attempts = 0
        try {
            runAudiobookshelfRetryPump({}, { true }, { attempts++; throw CancellationException() }, { _, _ -> }, { Unit })
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(1, attempts)
    }

    @Test fun `progress and disconnect do not cancel an in-flight network write`() = runBlocking {
        val eligible = MutableStateFlow(true)
        val writeGate = CompletableDeferred<Unit>()
        var completed = false
        var waits = 0
        val pump = launch(start = CoroutineStart.UNDISPATCHED) {
            runAudiobookshelfRetryPump(
                { eligible.first { it } }, { eligible.value },
                { writeGate.await(); completed = true; eligible.value = false },
                { _, _ -> waits++ }, { Unit }
            )
        }
        eligible.value = false
        eligible.value = true
        eligible.value = false
        assertTrue(pump.isActive)
        assertFalse(completed)
        writeGate.complete(Unit)
        // The resumed writer and its next idle wait finish without any wall-clock delay.
        kotlinx.coroutines.yield()
        assertTrue(completed)
        assertEquals(1, waits)
        pump.cancel(); pump.join()
    }

    @Test fun `retry backoff is capped`() = runBlocking {
        val delays = mutableListOf<Long>()
        try {
            runAudiobookshelfRetryPump(
                { if (delays.size == 8) throw CancellationException() }, { true },
                { error("offline") }, { ms, _ -> delays += ms }, { Unit }
            )
        } catch (_: CancellationException) { }
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L, 300_000L), delays)
    }

    @Test fun `only connected matching account pending without conflict is eligible`() {
        val c = AudiobookshelfConnection("connection", "https://example.com", "account", "reader")
        val mapping = AudiobookshelfMapping(c.id, c.accountId, "library", "item", "book", "revision", listOf(1_000L))
        val pending = AudiobookshelfPending("book", 1, AudiobookshelfPosition(0, false), null, "revision")
        val state = AudiobookshelfState(connection = c, mappings = listOf(mapping), pending = listOf(pending))
        assertTrue(state.hasEligibleBackgroundSync())
        assertFalse(state.copy(connection = c.copy(connected = false)).hasEligibleBackgroundSync())
        assertFalse(state.copy(mappings = listOf(mapping.copy(accountId = "other"))).hasEligibleBackgroundSync())
        assertFalse(state.copy(mappings = listOf(mapping.copy(connectionId = "other"))).hasEligibleBackgroundSync())
        assertFalse(state.copy(pending = listOf(pending.copy(conflict = AudiobookshelfPosition(0, false)))).hasEligibleBackgroundSync())
        assertFalse(state.copy(pending = emptyList()).hasEligibleBackgroundSync())
    }

    @Test fun `position updates skip mapping checks but changes to eligibility are delivered`() {
        val c = AudiobookshelfConnection("connection", "https://example.com", "account", "reader")
        val mapping = AudiobookshelfMapping(c.id, c.accountId, "library", "item", "book", "revision", listOf(1_000L))
        val p = AudiobookshelfPending("book", 1, AudiobookshelfPosition(0, false), null, "revision")
        val state = AudiobookshelfState(connection = c, mappings = listOf(mapping), pending = listOf(p))
        val tick = p.copy(sequence = 2, position = AudiobookshelfPosition(500, false), listenedMs = 500)
        assertTrue(state.sameSyncCandidates(state.copy(sequence = 2, pending = listOf(tick))))
        assertFalse(state.sameSyncCandidates(state.copy(pending = emptyList())))
        assertFalse(state.sameSyncCandidates(state.copy(pending = listOf(tick.copy(bookId = "other")))))
        assertFalse(state.sameSyncCandidates(state.copy(pending = listOf(tick.copy(conflict = p.position)))))
        assertFalse(state.sameSyncCandidates(state.copy(connection = c.copy(connected = false))))
        assertFalse(state.sameSyncCandidates(state.copy(mappings = listOf(mapping.copy(accountId = "other")))))
    }
}
