package app.mybooks.sources

import org.junit.Assert.*
import org.junit.Test

class ProviderLinksTest {
    @Test fun ratingLinksRequireTheNamedProvider() {
        assertEquals("https://www.goodreads.com/book/show/1", ProviderLinks.rating("https://www.goodreads.com/book/show/1", "Goodreads"))
        assertEquals("https://www.audible.co.uk/pd/B000000001", ProviderLinks.rating("https://www.audible.co.uk/pd/B000000001", "Audible"))
        for (raw in listOf("javascript:alert(1)", "http://www.goodreads.com/book/show/1", "https://evil.example/book", "https://user@www.goodreads.com/book", "https://127.0.0.1/book")) {
            assertNull(raw, ProviderLinks.rating(raw, "Goodreads"))
        }
        assertNull(ProviderLinks.rating("https://www.goodreads.com/book/show/1", "Audible"))
        assertNull(ProviderLinks.rating("https://www.audible.com/pd/B000000001", "Goodreads"))
    }

    @Test fun cachedMerchantLinksRetainTheVerifiedRedirectContract() {
        val merchant = app.mybooks.sources.purchase.PurchaseMerchant("Audible",
            "https://www.goodreads.com/book_link/follow/2?book_id=1",
            app.mybooks.sources.purchase.PurchaseFormat.AUDIOBOOK, "https://www.goodreads.com/book/show/1-title")
        val policy = app.mybooks.sources.purchase.PurchaseOfferResolver.Companion
        assertEquals(merchant.url, policy.safeMerchantUrl(merchant))
        assertNull(policy.safeMerchantUrl(merchant.copy(url = "https://evil.example/book")))
        assertNull(policy.safeMerchantUrl(merchant.copy(url = "https://www.goodreads.com/book_link/follow/2?book_id=3")))
        assertNull(policy.safeMerchantUrl(merchant.copy(provenancePage = "https://evil.example/book/show/1")))
    }

    @Test fun libraryCoversCannotRetainLocalOrUnsafeUris() {
        for (raw in listOf("content://private/book", "file:///secret", "http://covers.example/image", "https://user@covers.example/image", "https://127.0.0.1/image")) assertNull(ProviderLinks.cover(raw))
        assertEquals("https://covers.example/image", ProviderLinks.cover("https://covers.example/image"))
    }
}
