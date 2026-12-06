package app.mybooks.sources.libro

import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class LibroAcquisitionState { CHECKING, DISCONNECTED, NOT_OWNED, READY, FILES, ERROR }

internal fun LibroAcquisitionState.mayOfferPurchase(hasAudio: Boolean = false): Boolean = !hasAudio &&
    this in setOf(LibroAcquisitionState.DISCONNECTED, LibroAcquisitionState.NOT_OWNED)

/** Visible Libro cards share one forced library read per return from another app or manual refresh. */
internal class LibroAcquisitionRefresh(private val account: LibroAccountUi,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    private var backgrounded = false
    private val snapshots = Mutex()
    private var snapshotKey: Pair<Long, Long>? = null
    private var snapshotAt = 0L
    private var snapshot: Result<List<CatalogBook>>? = null

    @Synchronized fun stopped() { backgrounded = true }
    @Synchronized fun resumed() {
        if (backgrounded) { backgrounded = false; refresh() }
    }
    @Synchronized fun refresh() { revision.value += 1 }

    suspend fun check(isbn: String, generation: Long, knownOwned: Boolean = false): LibroAcquisitionState {
        if (!account.isSignedIn()) return LibroAcquisitionState.DISCONNECTED
        val session = account.sessionKey()
        return try {
            val owned = knownOwned || snapshot(generation, session).any { it.id == isbn }
            val state = if (!owned) LibroAcquisitionState.NOT_OWNED
                else if (account.supportsDownload(isbn)) LibroAcquisitionState.READY else LibroAcquisitionState.FILES
            currentCoroutineContext().ensureActive()
            if (!account.isSignedIn()) LibroAcquisitionState.DISCONNECTED
            else if (session != account.sessionKey()) LibroAcquisitionState.ERROR else state
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (!account.isSignedIn()) LibroAcquisitionState.DISCONNECTED else LibroAcquisitionState.ERROR
        }
    }

    private suspend fun snapshot(generation: Long, session: Long): List<CatalogBook> = snapshots.withLock {
        val key = generation to session
        if (snapshotKey != key || nowMs() - snapshotAt >= 120_000L) {
            val result = try { Result.success(account.library()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Result.failure(error) }
            currentCoroutineContext().ensureActive()
            check(account.isSignedIn() && account.sessionKey() == session) { "Libro.fm account changed." }
            snapshot = result
            snapshotKey = key
            snapshotAt = nowMs()
        }
        requireNotNull(snapshot).getOrThrow()
    }
}
