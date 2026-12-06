package app.mybooks.sources.purchase

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class StorefrontPriceTest {
    private val url = "https://store.test/audiobook/exact-edition"
    private fun parse(offers: String, productUrl: String = url) = StorefrontPrice.product(Jsoup.parse("""
        <script type="application/ld+json">{"@type":"Product","url":"$productUrl","offers":$offers}</script>
    """, url), url)
    @Test fun readsExactCashOfferWithExplicitCurrency() {
        assertEquals("USD 10.49", parse("""{"@type":"Offer","price":"10.49","priceCurrency":"USD"}"""))
    }
    @Test fun rejectsOtherEditionsAmbiguousCurrenciesMembershipAndPriceRanges() {
        assertNull(parse("""{"price":"7.34","priceCurrency":"USD"}""", "$url-other"))
        assertNull(parse("""{"price":"7.34","priceCurrency":"$"}"""))
        assertNull(parse("""{"price":"7.34","priceCurrency":"USD","eligibleCustomerType":"Member"}"""))
        assertNull(parse("""{"@type":"AggregateOffer","lowPrice":"7.34","highPrice":"10.49","priceCurrency":"USD"}"""))
        assertNull(parse("""[{"price":"7.34","priceCurrency":"USD"},{"price":"10.49","priceCurrency":"USD"}]"""))
    }
    @Test fun refusesUnavailableAndInvalidAmounts() {
        assertNull(parse("""{"price":"10.49","priceCurrency":"USD","availability":"https://schema.org/OutOfStock"}"""))
        assertNull(StorefrontPrice.amount("-10", "USD"))
        assertNull(StorefrontPrice.amount("NaN", "USD"))
    }
    @Test fun boundsExternalDecimalsAndUsesCurrencyFractionDigits() {
        listOf("1e2147483647", "1e-2147483647", "9999999999999", "0." + "1".repeat(21)).forEach {
            assertNull(StorefrontPrice.amount(it, "USD"))
        }
        assertEquals("JPY 8", StorefrontPrice.amount("7.5", "JPY"))
        assertEquals("KWD 7.345", StorefrontPrice.amount("7.3451", "KWD"))
        assertEquals("USD 7.49", StorefrontPrice.amount("7.489999771118164", "USD"))
    }
    @Test fun currencylessApiPriceIsExplicitlyQualified() {
        assertEquals("12.38 (currency unreported)", StorefrontPrice.amount("12.38", null))
        assertEquals("USD 7.34", StorefrontPrice.amount("7.34", "USD"))
    }
}
