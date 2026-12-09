package app.mybooks.sources.purchase

import app.mybooks.support.SupportLinks
import org.junit.Assert.*
import org.junit.Test

class CommercePolicyTest {
    @Test fun playStopsRetailAcquisitionButKeepsFreeAndLibraryDestinations() {
        for (source in listOf("audible", "audible.owned", "kobo", "downpour", "librofm")) {
            assertFalse(CommercePolicy.allowsExternalAcquisition(source, "https://shop.example/book", true))
            assertTrue(CommercePolicy.allowsExternalAcquisition(source, "https://shop.example/book", false))
        }
        for (source in listOf("org.archive.librivox", "no.deichman.libby", "hoopla")) {
            assertTrue(CommercePolicy.allowsExternalAcquisition(source, "https://library.example/book", true))
        }
        // The navigation rule must preserve account sign-in, owned shelves and help on retailer websites.
        for (path in listOf("/login", "/pages/my-library", "/account/books", "/help", "/contact")) {
            assertTrue(CommercePolicy.allowsNavigation("https://www.downpour.com$path", true))
        }
    }

    @Test fun playRejectsExplicitCartAndCheckoutIncludingEncodedPaths() {
        for (path in listOf("/cart", "/checkout/token", "/checkouts/123", "/basket", "/%63art", "/CHECKOUT", "/book?add-to-cart=42")) {
            val url = "https://retailer.example$path"
            assertFalse(url, CommercePolicy.allowsNavigation(url, true))
            assertTrue(url, CommercePolicy.allowsNavigation(url, false))
        }
        assertFalse(CommercePolicy.allowsNavigation("https://checkout.retailer.example/token", true))
        assertTrue(CommercePolicy.allowsNavigation("https://help.example/articles/checkout-guide", true))
    }

    @Test fun playSupportUsesPublishedPolicyContactAndDirectKeepsIssues() {
        assertEquals("https://kvekk.no/play-privacy/#contact", SupportLinks.helpUrl(true))
        assertEquals(SupportLinks.PROJECT_URL + "/issues", SupportLinks.helpUrl(false))
    }
}
