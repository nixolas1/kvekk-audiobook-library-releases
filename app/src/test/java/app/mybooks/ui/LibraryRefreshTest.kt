package app.mybooks.ui

import app.mybooks.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryRefreshTest {
    @Test fun failedRemoteStillScansFolderAndReportsBothResults() = runBlocking {
        val calls = mutableListOf<String>()
        val result = refreshLibrarySteps(listOf(
            "Audible" to { calls += "remote"; error("Offline") },
            "Folder" to { calls += "folder"; "Added 1 audiobook." },
        ))
        assertEquals(listOf("remote", "folder"), calls)
        assertEquals(listOf("Audible: Offline", "Added 1 audiobook."), result)
    }

    @Test fun cancellationStopsSubsequentWork() = runBlocking {
        var scanned = false
        try {
            refreshLibrarySteps(listOf(
                "Remote" to { throw CancellationException("Stopped") },
                "Folder" to { scanned = true; "done" },
            ))
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertFalse(scanned)
    }

    @Test fun scanConfirmsOnlyEligiblePreviewKeysAndReportsSkippedEntries() = runBlocking {
        val found = FolderRootPreview("folder", listOf(
            FolderRootCandidate("new", Book(title = "New")),
            FolderRootCandidate("existing", Book(title = "Existing"), alreadyInLibrary = true),
            FolderRootCandidate("repeat", Book(title = "Repeat"), repeatedAudio = true),
        ), visited = 3, skipped = 1)
        val result = scanLibraryFolder({ found }) { preview, selected ->
            assertSame(found, preview)
            assertEquals(setOf("new"), selected)
            FolderRootImportResult(1, 0)
        }
        assertTrue(result.contains("Added 1 audiobook."))
        assertTrue(result.contains("1 folders or files could not be scanned."))
    }

    @Test fun unreadablePreviewNeverReachesImportBoundary() = runBlocking {
        var confirmed = false
        try {
            scanLibraryFolder({ error("Folder access was lost") }) { _, _ ->
                confirmed = true
                FolderRootImportResult(0, 0)
            }
            fail("Unreadable preview must fail")
        } catch (_: IllegalStateException) { }
        assertFalse(confirmed)
    }
}
