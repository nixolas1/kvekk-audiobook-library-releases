package app.mybooks.data

import app.mybooks.sources.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FinishedRatingActionsTest {
    private val book = CatalogBook("audible", "a", "Book", "Author")
    private fun feedback(verdict: String) = DiscoveryFeedback(catalogWorkKey(book), Json.encodeToString(book), verdict, 1)
    private fun undo(verdict: String?, previous: String?) = FinishedRatingUndo(feedback(verdict ?: "cleared"), previous?.let(::feedback), SeriesReadUndo(emptyList(), emptyList()), verdict == null)
    private suspend fun settled(actions: FinishedRatingActions) = withTimeout(3_000) {
        while (actions.state.value.overrides.values.any { it.pending }) delay(1)
    }

    @Test fun immediateBadgesAndRapidIntentsCommitInOrderThenUndoLatest() = runBlocking {
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gate = CompletableDeferred<Unit>()
        val commits = mutableListOf<String?>()
        var durable: String? = null
        val actions = FinishedRatingActions(save = { _, verdict ->
            gate.await()
            val previous = durable
            commits += verdict; durable = verdict
            undo(verdict, previous)
        }, restore = { durable = it.previous?.verdict }, scope = worker)
        try {
            actions.rate(book, "liked", null)
            assertEquals("liked", actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            actions.rate(book, "liked", null)
            assertNull(actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            actions.rate(book, "disliked", null)
            assertEquals("disliked", actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            assertTrue(commits.isEmpty())
            gate.complete(Unit); settled(actions)
            assertEquals(listOf("liked", null, "disliked"), commits)
            actions.reconcile(listOf(Taste(book, "disliked")))
            assertTrue(actions.state.value.overrides.isEmpty())
            actions.undo()
            assertNull(actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            settled(actions)
            assertNull(durable)
        } finally { worker.cancel() }
    }

    @Test fun failureRollsBackLatestButCannotEraseANewerQueuedBadge() = runBlocking {
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        val actions = FinishedRatingActions(save = { _, verdict ->
            gate.await(); attempts++
            if (attempts == 1) error("Disk unavailable")
            undo(verdict, null)
        }, restore = {}, scope = worker)
        try {
            actions.rate(book, "liked", null)
            actions.rate(book, "disliked", null)
            gate.complete(Unit); settled(actions)
            assertEquals("disliked", actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            assertNull(actions.state.value.error)
            val failing = FinishedRatingActions(save = { _, _ -> error("Disk unavailable") }, restore = {}, scope = worker)
            failing.rate(book, "liked", null)
            settled(failing)
            assertTrue(failing.state.value.overrides.isEmpty())
            assertNotNull(failing.state.value.error)
        } finally { worker.cancel() }
    }

    @Test fun saveSurvivesTheCallerLeavingAndObserverCannotFlashOldBadge() = runBlocking {
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        val actions = FinishedRatingActions(save = { _, verdict -> gate.await(); writes++; undo(verdict, null) }, restore = {}, scope = worker)
        try {
            val picker = CoroutineScope(Job())
            picker.launch(start = CoroutineStart.UNDISPATCHED) { actions.rate(book, "liked", null) }
            picker.cancel()
            actions.reconcile(emptyList())
            assertEquals("liked", actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            gate.complete(Unit); settled(actions)
            assertEquals(1, writes)
            actions.reconcile(emptyList())
            assertEquals("liked", actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            actions.reconcile(listOf(Taste(book, "liked")))
            assertTrue(actions.state.value.overrides.isEmpty())
        } finally { worker.cancel() }
    }
    @Test fun staleObserverAcknowledgmentsAndStaleHandlersCannotChangeRapidToggleIntentOrUndo() = runBlocking {
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var durable: String? = null
        val commits = mutableListOf<String?>()
        val actions = FinishedRatingActions(save = { _, verdict ->
            val before = durable
            durable = verdict; commits += verdict
            undo(verdict, before)
        }, restore = { durable = it.previous?.verdict }, scope = worker)
        actions.enterPicker()
        try {
            actions.rate(book, "liked", null); settled(actions)
            // Simulate old projections arriving after each commit, while an old UI callback still says liked.
            repeat(4) { index ->
                actions.reconcile(if (index % 2 == 0) listOf(Taste(book, "liked")) else emptyList())
                actions.rate(book, "liked", "liked"); settled(actions)
                actions.reconcile(listOf(Taste(book, "liked")))
                actions.reconcile(emptyList())
            }
            assertEquals(listOf("liked", null, "liked", null, "liked"), commits)
            assertNull(actions.state.value.undo!!.previous)
            assertEquals("liked", actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
            actions.undo(); settled(actions)
            assertNull(durable)
            assertNull(actions.state.value.overrides.getValue(catalogWorkKey(book)).verdict)
        } finally { actions.leavePicker(); worker.cancel() }
    }

    @Test fun absolutePreviewRatingsShareTheGestureQueueAndRefreshTheToggleBase() = runBlocking {
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var durable: String? = null
        val actions = FinishedRatingActions(save = { _, verdict -> val before = durable; durable = verdict; undo(verdict, before) },
            restore = { durable = it.previous?.verdict }, scope = worker)
        actions.enterPicker()
        try {
            actions.rate(book, "liked", null); settled(actions)
            actions.assign(book, "disliked", "liked")
            actions.reconcile(emptyList())
            actions.rate(book, "disliked", "liked"); settled(actions)
            assertNull(durable)
        } finally { actions.leavePicker(); worker.cancel() }
    }

}
