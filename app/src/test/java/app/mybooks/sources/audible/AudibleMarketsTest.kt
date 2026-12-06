package app.mybooks.sources.audible

import org.junit.Assert.*
import org.junit.Test

class AudibleMarketsTest {
    // Storefront identifiers from mkb79/Audible's localization table.
    private val expected = listOf(
        listOf("us", "com", "AF2M0KC94RCEA"),
        listOf("uk", "co.uk", "A2I9A3Q2GNFNGQ"),
        listOf("de", "de", "AN7V1F1VY261K"),
        listOf("ca", "ca", "A2CQZ5RBY40XE"),
        listOf("br", "com.br", "A10J1VAYUDTYRN"),
        listOf("fr", "fr", "A2728XDNODOQ8T"),
        listOf("it", "it", "A2N7FU2W2BU2ZC"),
        listOf("es", "es", "ALMIKO4SZCSAR"),
        listOf("au", "com.au", "AN7EY7DTAW63G"),
        listOf("in", "in", "AJO3FBRUE6J4S"),
        listOf("jp", "co.jp", "A1QAP3MOU4173J"),
    )

    @Test fun allStorefrontsHaveStableDistinctIds() {
        assertEquals(expected.map { it[0] }, AudibleMarkets.all.map { it.id })
        assertEquals(11, AudibleMarkets.all.map { it.domain }.distinct().size)
        assertEquals(11, AudibleMarkets.all.map { it.marketplaceId }.distinct().size)
        assertSame(AudibleMarkets.US, AudibleMarkets.byId("us"))
        assertSame(AudibleMarkets.UK, AudibleMarkets.byId("uk"))
        assertSame(AudibleMarkets.DE, AudibleMarkets.byId("de"))
        assertNull(AudibleMarkets.byId("unsupported"))
    }

    @Test fun eachProfileUsesSelectedStoreAndRejectsAnotherStoresCallback() {
        expected.forEach { (id, domain, marketplaceId) ->
            val market = requireNotNull(AudibleMarkets.byId(id))
            assertEquals("www.audible.$domain", market.storeHost)
            AudibleProfile.entries.forEach { profile ->
                val url = AudibleProtocol.loginUrl(market, "verifier", "serial", profile)
                val callbackHost = if (profile == AudibleProfile.ANDROID) "www.audible.$domain" else "www.amazon.$domain"
                assertEquals("www.amazon.$domain", url.host)
                assertEquals(marketplaceId, url.queryParameter("marketPlaceId"))
                assertEquals("https://$callbackHost/ap/maplanding", url.queryParameter("openid.return_to"))
                assertEquals(
                    if (profile == AudibleProfile.ANDROID) "amzn_audible_android_aui_$id" else "amzn_audible_ios_$id",
                    url.queryParameter("openid.assoc_handle"),
                )
                assertEquals(setOf("www.amazon.$domain", callbackHost), AudibleProtocol.allowedLoginHosts(market, profile))
                assertEquals("CODE", AudibleProtocol.extractCode(market,
                    "https://$callbackHost/ap/maplanding?openid.oa2.authorization_code=CODE", profile))
                val wrongHost = if (id == "us") "www.audible.com.au" else "www.audible.com"
                assertThrows(AudibleLoginException::class.java) {
                    AudibleProtocol.extractCode(market,
                        "https://$wrongHost/ap/maplanding?openid.oa2.authorization_code=CODE", profile)
                }
            }
        }
    }
}
