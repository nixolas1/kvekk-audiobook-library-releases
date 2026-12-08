package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcquisitionPlannerTest {
    private val hosts = setOf("cdn.example.org")
    private val hash = "0123456789ABCDEF0123456789abcdef01234567"

    private fun cb(url: String?, kind: String? = null) = CatalogBook("s", "1", "T", "A", audioUrl = url, audioKind = kind)

    @Test fun httpHlsDashBecomePlansWithoutIO() {
        val http = AcquisitionPlanner.transferItem(cb("https://cdn.example.org/a.mp3", "http"), hosts)
        assertEquals(TransferItem.HttpFile("s", "https://cdn.example.org/a.mp3", displayName = "T"), http)
        assertEquals(TransferItem.Stream("s", "https://cdn.example.org/x.m3u8", StreamFormat.HLS), AcquisitionPlanner.transferItem(cb("https://cdn.example.org/x.m3u8"), hosts))
        assertEquals(TransferItem.Stream("s", "https://cdn.example.org/x.mpd?t=1", StreamFormat.DASH), AcquisitionPlanner.transferItem(cb("https://cdn.example.org/x.mpd?t=1", "auto"), hosts))
    }

    @Test fun magnetHashNormalizedAndValidated() {
        val t = AcquisitionPlanner.transferItem(cb("magnet:?xt=urn:btih:$hash&dn=Book&tr=udp%3A%2F%2Ft.example%3A80"), hosts) as TransferItem.Torrent
        assertEquals(hash.lowercase(), t.infoHash)
        assertNull(AcquisitionPlanner.magnetInfoHash("magnet:?xt=urn:btih:nothex"))
        assertNull(AcquisitionPlanner.magnetInfoHash("magnet:?dn=only-name"))
        assertNull(AcquisitionPlanner.magnetInfoHash("magnet:?xt=urn:sha1:$hash"))
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", AcquisitionPlanner.magnetInfoHash("magnet:?xt=urn:btih:abcdefghijklmnopqrstuvwxyz234567"))
    }

    @Test fun torrentFileUrlHasEmptyHashUntilCoreFetchesIt() {
        val t = AcquisitionPlanner.transferItem(cb("https://cdn.example.org/b.torrent"), hosts) as TransferItem.Torrent
        assertEquals("", t.infoHash); assertEquals("https://cdn.example.org/b.torrent", t.torrentUrl)
    }

    @Test fun rejectsUnsafeOrMismatched() {
        assertNull(AcquisitionPlanner.transferItem(cb("http://cdn.example.org/a.mp3"), hosts))
        assertNull(AcquisitionPlanner.transferItem(cb("https://other.example.org/a.mp3"), hosts))
        assertNull(AcquisitionPlanner.transferItem(cb("file:///sdcard/a.mp3"), hosts))
        assertNull(AcquisitionPlanner.transferItem(cb("javascript:alert(1)"), hosts))
        assertNull(AcquisitionPlanner.transferItem(cb("magnet:?xt=urn:btih:$hash", "http"), hosts))
        assertNull(AcquisitionPlanner.transferItem(cb("https://cdn.example.org/a.mp3", "smb"), hosts))
    }

    @Test fun planLocatorCarriesNoUrl() {
        val ready = AcquisitionPlanner.planFor(cb("https://cdn.example.org/a.mp3?token=SECRET"), hosts) as AcquisitionPlan.Ready
        assertEquals("s:1", ready.locator)
        assertTrue("SECRET" !in ready.locator)
        val none = AcquisitionPlanner.planFor(cb(null), hosts) as AcquisitionPlan.Unavailable
        assertEquals(false, none.retryable)
    }
    @Test fun transferItemsOnlyRetainSupportedPublicMagnetFields() {
        val item = AcquisitionPlanner.transferItem(cb("magnet:?xt=urn:btih:$hash&dn=Book&x.pe=127.0.0.1:80&ws=http://localhost/a&tr=udp%3A%2F%2Ft.example.org%3A80"), hosts) as TransferItem.Torrent
        assertTrue(item.magnetUri!!.contains("dn=Book"))
        assertTrue(item.magnetUri!!.contains("t.example.org"))
        assertTrue(!item.magnetUri!!.contains("x.pe") && !item.magnetUri!!.contains("localhost"))
    }
}
