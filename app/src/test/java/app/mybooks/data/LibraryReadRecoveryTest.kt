package app.mybooks.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class LibraryReadRecoveryTest {
    @Test fun ordinaryTablesKeepOriginalsAndResumeOnlyAfterExplicitRetry() = runBlocking {
        for (table in listOf("books", "follows", "discovery_feedback", "library_lists",
            "library_list_memberships", "playback_progress", "bookmarks", "discovery_cache")) {
            val recovery = LibraryReadRecovery()
            val original = listOf("ordinary $table fixture")
            var attempts = 0
            val values = mutableListOf<List<String>>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                recovery.protect(flow {
                    attempts++
                    if (attempts == 1) throw IllegalStateException("Cannot read $table")
                    emit(original)
                }).collect { values += it }
            }
            assertTrue(recovery.failure.value)
            assertEquals(1, attempts)
            assertTrue(values.isEmpty()) // Never publish an empty library on failure.
            recovery.checked()
            withTimeout(1_000) { job.join() }
            assertEquals(listOf(original), values)
            assertFalse(recovery.failure.value)
        }
    }

    @Test fun failureAfterGoodEmissionPreservesValueAndCanBeCancelledWhileWaiting() = runBlocking {
        val recovery = LibraryReadRecovery()
        val values = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.protect(flow { emit("original"); error("Later read failed") }).collect { values += it }
        }
        assertEquals(listOf("original"), values)
        assertTrue(recovery.failure.value)
        withTimeout(1_000) { job.cancelAndJoin() }
        assertEquals(listOf("original"), values)
    }

    @Test fun cancellationDoesNotRequestRecovery() = runBlocking {
        val recovery = LibraryReadRecovery()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.protect(flow<String> { throw CancellationException("screen left") }).collect()
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(recovery.failure.value)
    }

    @Test fun unsuccessfulRetryReturnsToRecoveryWithoutSpinning() = runBlocking {
        val recovery = LibraryReadRecovery()
        var attempts = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.protect(flow<String> { attempts++; error("still unreadable") }).collect()
        }
        recovery.checked()
        yield()
        assertTrue(recovery.failure.value)
        assertEquals(2, attempts)
        job.cancelAndJoin()
    }
}
