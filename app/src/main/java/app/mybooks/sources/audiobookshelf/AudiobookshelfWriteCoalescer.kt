package app.mybooks.sources.audiobookshelf

/** Bounds how often a hot, in-memory-first state is written out. Not thread-safe: the owner serializes calls.
 * A failed write leaves the state dirty so the next call retries. */
internal class AudiobookshelfWriteCoalescer(private val intervalMs: Long, private val clock: () -> Long, private val write: () -> Unit) {
    private var dirty = false
    private var lastWriteAt = 0L
    private var everWritten = false
    val isDirty get() = dirty
    /** Records a change; writes immediately only when the previous write is at least [intervalMs] old. */
    fun markDirty() { dirty = true; flushIfDue() }
    fun flushIfDue() { if (dirty && (!everWritten || clock() - lastWriteAt >= intervalMs)) flush() }
    fun flush() { if (dirty) { write(); noteWritten() } }
    /** Called when something else already persisted the full current state. */
    fun noteWritten() { dirty = false; everWritten = true; lastWriteAt = clock() }
}
