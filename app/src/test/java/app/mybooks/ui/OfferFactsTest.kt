package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class OfferFactsTest {
    @Test fun onlyReadsReportedRecordingFacts() {
        val release = CatalogBook("audiobookbay", "release", "A book", "Author", description = "Posted: yesterday Format: Opus / Bitrate: 128 Kbps File Size: 7.42 GBs")
        assertEquals("Opus · 128 Kbps", reportedQuality(release))
        assertNull(reportedQuality(release.copy(description = "A novel about audio quality", audioKind = "torrent")))
    }
}
