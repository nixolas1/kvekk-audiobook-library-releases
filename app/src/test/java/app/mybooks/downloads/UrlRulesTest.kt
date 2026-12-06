package app.mybooks.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UrlRulesTest {
    @Test fun httpsOnlyNoCredentialsNoLocalHosts() {
        assertNotNull(UrlRules.httpsUrl("https://cdn.example.org/a/b.mp3?x=1"))
        for (bad in listOf(
            "http://example.org/a.mp3", "ftp://example.org/a", "file:///etc/passwd", "content://x/y",
            "https://user:pw@example.org/a", "https://127.0.0.1/a", "https://localhost/a", "https://[::1]/a",
            "https://printer.local/a", "https://example.org/a b", "https://example.org/a\nb", "javascript:alert(1)",
            "https://" + "a".repeat(5000) + ".org/",
        )) assertNull(bad, UrlRules.httpsUrl(bad))
    }

    @Test fun magnetValidation() {
        val hex = "0123456789abcdef0123456789abcdef01234567"
        assertEquals(hex, UrlRules.magnetHash("magnet:?xt=urn:btih:${hex.uppercase()}&dn=Book"))
        assertEquals("A".repeat(32), UrlRules.magnetHash("MAGNET:?xt=urn:btih:" + "a".repeat(32)))
        assertNull(UrlRules.magnetHash("magnet:?dn=nohash"))
        assertNull(UrlRules.magnetHash("magnet:?xt=urn:btih:xyz"))
        assertNull(UrlRules.magnetHash("https://example.org/a.torrent"))
        assertNull(UrlRules.magnetHash("magnet:?xt=urn:btih:$hex\n&tr=x"))
    }

    @Test fun problemMessages() {
        assertNull(UrlRules.problem("https://example.org/a.m3u8", TransferKind.HLS))
        assertNotNull(UrlRules.problem("http://example.org/a.m3u8", TransferKind.HLS))
        assertNotNull(UrlRules.problem("https://example.org/a.torrent", TransferKind.TORRENT))
        val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40)
        assertNull(UrlRules.problem(magnet, TransferKind.TORBOX))
        assertNotNull(UrlRules.problem("https://example.org/a.torrent", TransferKind.TORBOX))
        assertNotNull(UrlRules.problem("magnet:?dn=x", TransferKind.TORBOX))
    }
}
