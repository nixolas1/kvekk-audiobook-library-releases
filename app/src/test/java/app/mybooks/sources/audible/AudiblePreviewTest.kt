package app.mybooks.sources.audible

import org.junit.Assert.*
import org.junit.Test

class AudiblePreviewTest {
    private val sample = "https://samples.audible.com/bk/peng/007253/bk_peng_007253_sample.mp3"
    private fun parse(url: String, market: String = "com") = AudibleParsers.products(
        """{"products":[{"asin":"B0CDN8R48B","title":"A Witch's Guide to Magical Innkeeping","authors":[{"name":"Sangu Mandanna"}],"sample_url":"$url","runtime_length_min":593}]}""", "audible", market).books.single()
    @Test fun publicSampleRetainsAsinAndMarketAndNeverAcquiresFullAudio() {
        val book = parse(sample, "co.uk")
        assertEquals(sample, book.preview?.url)
        assertEquals("B0CDN8R48B", book.preview?.recordingId)
        assertEquals("audible", book.preview?.sourceId)
        assertEquals("https://www.audible.co.uk/pd/B0CDN8R48B", book.preview?.sourceUrl)
        assertNull(book.preview?.durationMs)
        assertNull(book.audioUrl)
        assertTrue(book.booksellerRecommendations.isEmpty())
    }
    @Test fun unverifiedOrAccountBearingSampleUrlsAreIgnored() {
        listOf("", sample.replace("https:", "http:"), sample.replace("samples.audible.com", "evil.test"), "$sample?access_token=private", sample.replace("_sample.mp3", ".aaxc")).forEach { assertNull(parse(it).preview) }
    }
}
