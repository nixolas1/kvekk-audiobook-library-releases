package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.flow.asStateFlow

/** Bounds how often a hot, in-memory-first state is written out. Not thread-safe: the owner serializes calls.
 * A failed write leaves the state dirty so the next call retries. */
internal class AudiobookshelfWriteCoalescer(private val intervalMs: Long, private val clock: () -> Long, private val write: () -> Unit) {
    private val mutableDirty = kotlinx.coroutines.flow.MutableStateFlow(false)
    val dirty: kotlinx.coroutines.flow.StateFlow<Boolean> = mutableDirty.asStateFlow()
    private var lastWriteAt = 0L
    private var everWritten = false
    val isDirty get() = mutableDirty.value
    fun delayUntilDue(): Long = if (!everWritten) 0L else (intervalMs - (clock() - lastWriteAt)).coerceIn(0L, intervalMs)
    /** Records a change; writes immediately only when the previous write is at least [intervalMs] old. */
    fun markDirty() { mutableDirty.value = true; flushIfDue() }
    fun flushIfDue() { if (isDirty && (!everWritten || clock() - lastWriteAt >= intervalMs)) flush() }
    fun flush() { if (isDirty) { write(); noteWritten() } }
    /** Called when something else already persisted the full current state. */
    fun noteWritten() { mutableDirty.value = false; everWritten = true; lastWriteAt = clock() }
}
