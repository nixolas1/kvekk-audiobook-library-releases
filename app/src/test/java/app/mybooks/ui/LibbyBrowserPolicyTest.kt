package app.mybooks.ui

import okhttp3.HttpUrl.Companion.toHttpUrl

import org.junit.Assert.*
import org.junit.Test

class LibbyBrowserPolicyTest {
    @Test fun identityProviderNavigationKeepsSecureOrigins() {
        assertTrue(allowedLibbyNavigation("https://login.library.example.org/auth"))
        listOf("http://login.example.org", "https://127.0.0.1/", "https://192.168.1.1/", "https://[::1]/",
            "https://localhost/", "https://library.local/", "https://user@example.org/", "https://example.org:8443/").forEach {
            assertFalse(it, allowedLibbyNavigation(it))
        }
        assertFalse(allowedLibbyPage("https://login.library.example.org/auth"))
    }
    @Test fun officialHttpsOnly() {
        assertTrue(allowedLibbyPage("https://libbyapp.com/library/deichman/everything/page-1/123"))
        assertTrue(allowedLibbyPage("https://share.libbyapp.com/title/123"))
        listOf("http://libbyapp.com/", "https://libbyapp.com.evil.test/", "https://evil.test@libbyapp.com/",
            "https://libbyapp.com:8080/", "file:///etc/passwd", "javascript:alert(1)", "intent://libbyapp.com").forEach {
            assertFalse(it, allowedLibbyPage(it))
        }
    }
    @org.junit.Test fun readerPromotionUsesVisibleOfficialIframeOriginWithoutGuessingSignatureShape() {
        val parent = "https://libbyapp.com/shelf".toHttpUrl()
        val actual = "https://fixture.listen.libbyapp.com/?d=fixture-d&p=fixture-p"
        val bootstrap = "https://fixture.listen.libbyapp.com/?m=fixture-message&s=fixture-state&p=fixture-player"
        val differentSignature = "https://fixture.listen.libbyapp.com/?grant=fixture"
        org.junit.Assert.assertEquals(actual, selectOfficialLibbyReaderFrame(parent, listOf(actual))?.toString())
        org.junit.Assert.assertEquals(bootstrap, selectOfficialLibbyReaderFrame(parent, listOf(bootstrap))?.toString())
        org.junit.Assert.assertEquals(differentSignature, selectOfficialLibbyReaderFrame(parent, listOf(differentSignature))?.toString())
        val shelf = "https://fixture.listen.libbyshelf.com/player"
        assertEquals(shelf, selectOfficialLibbyReaderFrame(parent, listOf(shelf))?.toString())
        listOf("https://untrusted.example/reader", "https://libbyshelf.com.evil.example/",
            "https://listen.libbyshelf.com.evil.example/", "https://libbyshelf.com/",
            "http://fixture.listen.libbyshelf.com/").forEach {
            assertNull(it, selectOfficialLibbyReaderFrame(parent, listOf(it)))
        }
        org.junit.Assert.assertNull(selectOfficialLibbyReaderFrame("https://identity.example/".toHttpUrl(), listOf(actual)))
        org.junit.Assert.assertNull(selectOfficialLibbyReaderFrame(parent, listOf(actual, "https://other.listen.libbyapp.com/?d=two&p=two")))
    }
}
