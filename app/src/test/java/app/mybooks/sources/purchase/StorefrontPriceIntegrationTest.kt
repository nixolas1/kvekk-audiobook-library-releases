package app.mybooks.sources.purchase

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.downpour.DownpourSource
import app.mybooks.sources.kobo.KoboSource
import org.junit.Assert.*
import org.junit.Test

class StorefrontPriceIntegrationTest {
    private fun page(url: String, variants: String = "") = """<html><head><link rel="canonical" href="$url">
        <script type="application/ld+json">{"@type":"Product","url":"$url","offers":{"@type":"Offer","price":"10.49","priceCurrency":"USD"}}</script>
        </head><body><h1>Exact edition</h1>$variants</body></html>"""

    @Test fun koboProductCarriesItsOwnCashPrice() {
        val url = "https://www.kobo.com/us/en/audiobook/exact-edition"
        assertEquals("USD 10.49", KoboSource.parseProduct(page(url), url).priceLabel)
    }

    @Test fun downpourRejectsMixedFormatAndUnconfirmedFormatPrices() {
        val book = CatalogBook(DownpourSource.ID, "book-exact-edition", "Exact edition", "Author")
        val url = DownpourSource.productUrl(book.id)
        val audiobook = """<span data-variant-options="audiobook">Audio</span>"""
        assertEquals("USD 10.49", DownpourSource.enrichProduct(book, page(url, audiobook)).priceLabel)
        assertNull(DownpourSource.enrichProduct(book, page(url)).priceLabel)
        assertNull(DownpourSource.enrichProduct(book, page(url, audiobook + """<span data-variant-options="hardcover">Print</span>""")).priceLabel)
    }
}
