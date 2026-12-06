package app.mybooks.ui

import app.mybooks.downloads.*
import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class DetailDownloadStateTest {
    private fun job(id: String, state: String, source: String = "audible:B000000001") =
        TransferJob(id, "Book", source, TransferKind.AAXC, state)
    @Test fun activeRecordingWinsOverOldTerminalRowsAndOtherOffers() {
        val active = job("active", TransferStates.DOWNLOADING)
        assertEquals(active, audibleDetailTransfer(listOf(job("old", TransferStates.FAILED), active,
            job("other", TransferStates.DOWNLOADING, "audible:B000000002"), job("old2", TransferStates.READY)), "B000000001"))
    }
    @Test fun lastRelevantTerminalStateIsShownWithoutCancelledHistory() {
        val failed = job("latest", TransferStates.FAILED)
        assertEquals(failed, audibleDetailTransfer(listOf(job("cancelled", TransferStates.CANCELLED), failed, job("old", TransferStates.READY)), "B000000001"))
        assertNull(audibleDetailTransfer(listOf(job("cancelled", TransferStates.CANCELLED)), "B000000001"))
    }
    @Test fun catalogAndOwnedShareDuplicatePreparationGuard() {
        assertEquals(detailDownloadKey(CatalogBook("audible", "B000000001", "Book", "Author")),
            detailDownloadKey(CatalogBook("audible.owned", "B000000001", "Book", "Author")))
    }
}
