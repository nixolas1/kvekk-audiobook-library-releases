package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay

internal fun AudiobookshelfState.hasEligibleBackgroundSync(): Boolean {
    val c = connection?.takeIf { it.connected } ?: return false
    return pending.any { p -> p.conflict == null && mappings.any {
        it.bookId == p.bookId && it.connectionId == c.id && it.accountId == c.accountId
    } }
}

/** A position tick changes the pending payload, but it cannot change which books can sync. */
internal fun AudiobookshelfState.sameSyncCandidates(next: AudiobookshelfState): Boolean {
    if (connection != next.connection || mappings != next.mappings) return false
    if (pending === next.pending) return true
    return pending.size == next.pending.size && pending.indices.all { index ->
        val before = pending[index]
        val after = next.pending[index]
        before.bookId == after.bookId && (before.conflict == null) == (after.conflict == null)
    }
}

/** A single waiter owns the deadline; new position ticks never restart its delay. */
internal suspend fun runAudiobookshelfDirtyPump(
    awaitDirty: suspend () -> Unit,
    delayUntilDue: () -> Long,
    flush: () -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) }
) {
    while (true) {
        currentCoroutineContext().ensureActive()
        awaitDirty()
        wait(delayUntilDue())
        try { flush() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { wait(10_000L) } // Dirty remains true; avoid spinning on disk failure.
    }
}

/** State changes cannot cancel an in-flight write or postpone a retry deadline. */
internal suspend fun <K : Any> runAudiobookshelfRetryPump(
    awaitEligible: suspend () -> Unit,
    eligible: () -> Boolean,
    sync: suspend () -> Unit,
    wait: suspend (Long, K) -> Unit,
    retryKey: () -> K
) {
    var failedKey: K? = null
    var backoff = 15_000L
    while (true) {
        currentCoroutineContext().ensureActive()
        if (!eligible()) failedKey = null
        awaitEligible()
        val key = retryKey()
        // Both the delay and its invalidation must belong to the same connection.
        if (key != failedKey) backoff = 15_000L
        wait(backoff, key)
        if (!eligible() || key != retryKey()) { failedKey = null; continue }
        try { sync(); failedKey = null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            failedKey = key
            backoff = (backoff * 2).coerceAtMost(300_000L)
        }
    }
}
