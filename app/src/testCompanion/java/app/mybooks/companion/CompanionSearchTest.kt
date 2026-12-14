package app.mybooks.companion

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CompanionSearchTest {
    @Test fun shipSearchReadsLaterPagesAndRanksEnglishStandalone() = runBlocking {
        val pages = mutableListOf<String?>()
        val client = LibGenClient(CompanionFetcher { url, _ ->
            pages += url.queryParameter("page")
            fixture(if (url.queryParameter("page") == "2") "search-ship-page2.html" else "search-ship-page1.html")
        }, listOf("https://libgen.la".toHttpUrl()))
        val rows = client.search("Ship of Magic")
        assertEquals(listOf(null, "2"), pages)
        val ranked = CompanionRanking.rank("Ship of Magic", "Robin Hobb", emptyList(), rows)
        assertTrue(ranked.isNotEmpty())
        assertEquals("English", ranked.first().language)
        assertEquals("ship of magic", normalizedWords(ranked.first().title))
    }

    @Test fun laterPageFailureKeepsEarlierRowsAndUsableRowsStopPagination() = runBlocking {
        var calls = 0
        val client = LibGenClient(CompanionFetcher { url, _ ->
            calls++
            if (url.queryParameter("page") != null) throw java.io.IOException("page timeout")
            fixture("search-ship-page1.html")
        }, listOf("https://libgen.la".toHttpUrl()))
        assertTrue(client.search("Ship of Magic").isNotEmpty())
        assertEquals(2, calls)
        calls = 0
        assertTrue(client.search("Ship of Magic") { it.isNotEmpty() }.isNotEmpty())
        assertEquals(1, calls)
        try {
            client.search("Ship of Magic") { false }
            fail("An incomplete scan cannot establish that no matching edition exists")
        } catch (_: CompanionUnreachable) { }

    }

    @Test fun oversizedVolumeDoesNotCrash() {
        val title = "Chrysalis Book 99999999999999999999999999 - The Antventure Begins"
        assertTrue(companionSearchQueries(title, "RinoZ").isNotEmpty())
        assertEquals("Chrysalis 99999999999999999999999999", companionSeries("Chrysalis 99999999999999999999999999"))
    }

    @Test fun numberedAudiobookUsesAbbWorkTitleAndSeriesRecovery() {
        val queries = companionSearchQueries("Chrysalis Book 1 - the adventure begins", "RinoZ")
        assertEquals("the adventure begins", queries.first())
        assertTrue(queries.contains("Chrysalis 1"))
        assertTrue(queries.contains("Chrysalis RinoZ"))
        assertEquals("Ship of Magic", companionSearchQueries("Ship of Magic", "Robin Hobb").first())
    }

    @Test fun chrysalisAliasKeepsVolumeAndAuthorIdentity() = runBlocking {
        val rows = LibGenClient(CompanionFetcher { _, _ -> fixture("search-chrysalis.html") }, listOf("https://libgen.la".toHttpUrl())).search("Chrysalis RinoZ")
        val ranked = CompanionRanking.rank("Chrysalis Book 1 - the adventure begins", "RinoZ", emptyList(), rows)
        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.all { it.title.contains("Antventure", ignoreCase = true) })
        val sameTitleWrongVolume = rows.first { it.extension == "epub" }.copy(series = "Chrysalis #2")
        assertTrue(CompanionRanking.rank("Chrysalis Book 1 - the adventure begins", "RinoZ", emptyList(), listOf(sameTitleWrongVolume)).isEmpty())
        assertTrue(CompanionRanking.rank("Chrysalis Book 2 - the adventure begins", "RinoZ", emptyList(), rows).isEmpty())
        assertTrue(CompanionRanking.rank("Chrysalis Book 1 - the adventure begins", "Other Author", emptyList(), rows).isEmpty())
        assertTrue(CompanionRanking.rank("Chrysalis Book 1 - the adventure continues", "RinoZ", emptyList(), rows).isEmpty())
    }
}
