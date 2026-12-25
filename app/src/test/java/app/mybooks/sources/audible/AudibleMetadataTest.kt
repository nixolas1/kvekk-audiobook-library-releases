package app.mybooks.sources.audible

import app.mybooks.sources.CatalogBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudibleMetadataTest {
    private fun parse(extra: String) = AudibleParsers.products(
        """{"products":[{"asin":"B000000001","title":"T","authors":[{"name":"A"}]$extra}],"total_results":1}""", "audible").books.single()

    @Test fun reportsExactRetailCashCurrencyAndCreditsWithoutInventingMembershipPrice() {
        val book = parse(""","price":{"list_price":{"base":7.489999771118164,"currency_code":"USD","type":"list"},"lowest_price":{"base":5.24,"currency_code":"USD","type":"member"},"credit_price":1.0}""")
        assertEquals("USD 7.49 retail · 1 credit", book.priceLabel)
        assertNull(parse(""","price":{"lowest_price":{"base":5.24,"currency_code":"USD","type":"member"}}""").priceLabel)
    }

    @Test fun readsRuntimeReleaseDateAndNarrators() {
        val b = parse(""","runtime_length_min":615,"release_date":"2023-05-02","narrators":[{"name":"N One"},{"name":"N Two"}]""")
        assertEquals(615 * 60_000L, b.durationMs)
        assertEquals("2023-05-02", b.releaseDate)
        assertEquals("N One, N Two", b.narrator)
        assertEquals(0L, b.sizeBytes)
        assertNull(b.uploadDate)
        assertNull(b.seeders)
    }

    @Test fun readsOverallAudibleRatingWithoutInventingGoodreadsFacts() {
        val b = parse(""","rating":{"overall_distribution":{"average_rating":4.7,"num_ratings":1234},"performance_distribution":{"average_rating":5.0,"num_ratings":50}}""")
        assertEquals(4.7, b.audibleRating!!, 0.001)
        assertEquals(1234, b.audibleRatingCount)
        assertEquals("https://www.audible.com/pd/B000000001", b.audibleUrl)
        assertNull(b.goodreadsRating)
    }

    @Test fun absentUnratedAndInvalidAudibleRatingsStayUnknown() {
        listOf("", ""","rating":{"overall_distribution":{"average_rating":0,"num_ratings":0}}""",
            ""","rating":{"overall_distribution":{"average_rating":6,"num_ratings":5}}""",
            ""","rating":{"overall_distribution":{"average_rating":4.5}}""").forEach { extra ->
            val b = parse(extra)
            assertNull(b.audibleRating); assertNull(b.audibleRatingCount); assertNull(b.audibleUrl)
        }
    }

    @Test fun sourcePageAndLanguageDoNotRequireRatings() {
        val b = AudibleParsers.products(
            """{"products":[{"asin":"B000000001","title":"T","language":"english"}]}""",
            "audible", "co.uk").books.single()
        assertEquals("https://www.audible.co.uk/pd/B000000001", b.sourceUrl)
        assertEquals("english", b.language)
        assertNull(b.audibleRating)
        assertNull(b.audibleUrl)
    }

    @Test fun missingOrInvalidValuesStayUnknown() {
        val b = parse(""","release_date":"soon","narrators":[]""")
        assertEquals(0L, b.durationMs); assertNull(b.releaseDate); assertNull(b.narrator)
        assertNull(parse(""","release_date":"2023-02-31"""").releaseDate)
        assertEquals(0L, parse(""","runtime_length_min":-5""").durationMs)
    }
    @Test fun preservesProviderSubtitleWithoutDuplicatingIt() {
        fun title(main: String, subtitle: String) = AudibleParsers.products(
            """{"products":[{"asin":"B0HM22BDVD","title":"$main","subtitle":"$subtitle"}]}""", "audible").books.single().title
        assertEquals("Portal to Nova Roma: Empire", title("Portal to Nova Roma", "Empire"))
        assertEquals("Portal to Nova Roma: Empire", title("Portal to Nova Roma: Empire", "Empire"))
        assertEquals("Portal to Nova Roma: Empire", title("Portal to Nova Roma: Empire", "empire"))
        assertEquals("Portal to Nova Roma", title("Portal to Nova Roma", "   "))
    }
    @Test fun jsonNullAndMissingSubtitlesDoNotBecomeTitleText() {
        assertEquals("T", parse(""","subtitle":null""").title)
        assertEquals("T", parse("").title)
        assertEquals("T", parse(""","subtitle":"null"""").title)
        assertEquals("T: Null", parse(""","subtitle":"Null"""").title)
    }
    @Test fun purchaseDateReadsInstantsOffsetsAndBareDatesWithoutInventingOne() {
        fun at(raw: String) = parse(""","purchase_date":"$raw"""").purchasedAt
        fun instant(text: String) = java.time.Instant.parse(text).toEpochMilli()
        fun midnight(text: String) = java.time.LocalDate.parse(text).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(instant("2024-03-09T14:36:31.318Z"), at("2024-03-09T14:36:31.318+00:00"))
        assertEquals(instant("2024-03-09T14:36:31Z"), at("2024-03-09T14:36:31Z"))
        assertEquals(instant("2024-03-09T12:36:31Z"), at("2024-03-09T14:36:31+02:00"))
        assertEquals(instant("2024-03-09T14:36:31Z"), at("2024-03-09T14:36:31+0000"))
        assertEquals(midnight("2016-04-10"), at("2016-04-10"))
        assertNull(parse("").purchasedAt)
        assertNull(parse(""","purchase_date":null""").purchasedAt)
        listOf("soon", "2024-13-40", "2024-03-09T14:36", "2024-03-09T14:36:31", "null").forEach { assertNull(it, at(it)) }
    }
    @Test fun cachedCatalogJsonWithoutPurchaseInstantStillDecodes() {
        val book = kotlinx.serialization.json.Json.decodeFromString(CatalogBook.serializer(),
            """{"sourceId":"audible.owned","id":"B000000001","title":"T","author":"A"}""")
        assertNull(book.purchasedAt)
    }
}
