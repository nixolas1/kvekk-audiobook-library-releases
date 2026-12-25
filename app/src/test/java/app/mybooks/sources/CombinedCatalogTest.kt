package app.mybooks.sources

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CombinedCatalogTest {
    private fun book(source: String, title: String = "All Systems Red", author: String = "Martha Wells") = CatalogBook(source, "id", title, author)
    @Test fun mergesWorksButKeepsNarratorsAndLengthsSpecificToTheirOffer() {
        val a = book("first").copy(narrator = "Reader A", durationMs = 10_000)
        val b = book("second", "All Systems Red (Unabridged)").copy(narrator = "Reader B", durationMs = 20_000, coverUrl = "https://covers.example.org/cover.jpg", description = "A description")
        val group = groupCatalog(listOf(a, b, a)).single()
        assertEquals(2, group.offers.size)
        assertEquals("Reader A", group.displayOffer(a).narrator)
        assertEquals(10_000L, group.displayOffer(a).durationMs)
        assertEquals(b.coverUrl, group.displayOffer(a).coverUrl)
    }
    @Test fun audibleRatingsStayWithTheirExactRecording() {
        val rated = book("audible").copy(audibleRating = 4.8, audibleRatingCount = 100, audibleUrl = "https://www.audible.com/pd/B000000001")
        val other = book("other")
        val edition = book("audible.owned").copy(id = "different")
        val owned = book("audible.owned")
        val group = groupCatalog(listOf(rated, other, edition, owned)).single()
        assertNull(group.displayOffer(other).audibleRating)
        assertNull(group.displayOffer(edition).audibleRating)
        assertEquals(4.8, group.displayOffer(owned).audibleRating!!, 0.001)
    }

    @Test fun workDescriptionPrefersACompleteSummaryOverALongerTruncatedSnippet() {
        val complete = book("audible").copy(description = "The complete publisher summary.")
        val snippet = book("goodreads").copy(description = "A longer search snippet that the catalog cut off mid-sentence because the list view only shows...")
        assertEquals(complete.description, groupCatalog(listOf(snippet, complete)).single().book.description)
        assertEquals(snippet.description, groupCatalog(listOf(book("audible").copy(description = "Short..."), snippet)).single().book.description)
        val group = groupCatalog(listOf(book("librofm").copy(description = "Spice and…"), complete)).single()
        assertEquals(complete.description, group.displayOffer(group.offers.first { it.sourceId == "librofm" }).description)
        assertEquals(complete.description, groupCatalog(listOf(complete)).single().displayOffer(complete.copy(description = "")).description)
    }

    @Test fun workDescriptionKeepsACompleteAudioSummaryOverLongerMetadataBlurbs() {
        val blurb = "A generated catalog blurb that goes on at length. ".repeat(4).trim()
        val audio = book("audible").copy(description = "The complete publisher summary.")
        assertTrue(blurb.length > audio.description.length)
        assertEquals(audio.description, groupCatalog(listOf(book("goodreads").copy(description = blurb), audio)).single().book.description)
        assertEquals(audio.description, groupCatalog(listOf(book(AudiobookDbSource.ID).copy(description = blurb), audio)).single().book.description)
        val libro = book("librofm").copy(description = "The Libro.fm summary.")
        assertEquals(libro.description, groupCatalog(listOf(book("librarything").copy(description = blurb), libro)).single().book.description)
        assertEquals(blurb, groupCatalog(listOf(book(AudiobookDbSource.ID).copy(description = blurb), book("audible").copy(description = ""))).single().book.description)
        assertEquals(blurb, groupCatalog(listOf(book(AudiobookDbSource.ID).copy(description = blurb), book("audible").copy(description = "Cut short..."))).single().book.description)
    }

    @Test fun metadataCatalogSourcesAreExactlyTheBlurbProviders() {
        assertTrue(listOf("goodreads", AudiobookDbSource.ID, "org.openlibrary.metadata", "librarything").all(::isMetadataCatalogSource))
        assertFalse(listOf("audible", "audible.owned", "librofm", "libby", "audiobookbay", "kobo").any(::isMetadataCatalogSource))
    }

    @Test fun doesNotMergeSequelsDifferentAuthorsOrUnknownAuthors() {
        assertEquals(5, groupCatalog(listOf(book("a"), book("b", "Artificial Condition"), book("c", author = "Another Author"), book("d", author = ""), book("e", author = ""))).size)
    }
    private fun source(id: String, block: suspend () -> List<CatalogBook>) = object : CatalogSource {
        override val info = SourceInfo(id, id, "", false)
        override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
        override suspend fun search(query: String) = block()
    }
    @Test fun partialResultsSurviveFailuresAndTimeouts() = runBlocking {
        val updates = mutableListOf<CatalogSearchBatch>()
        val result = searchCatalogs("Martha", listOf(source("ok") { listOf(book("ok")) }, source("failed") { throw SourceException.AuthRequired(401) }, source("slow") { delay(250); emptyList() }), timeoutMs = 30, onUpdate = { updates += it })
        assertEquals(listOf(book("ok")), result.books)
        assertEquals("Sign in required", result.failures["failed"])
        assertEquals("Source timed out", result.failures["slow"])
        assertEquals(0, result.pending)
        assertTrue(updates.any { it.pending > 0 && it.books.isNotEmpty() })
    }
    @Test fun cancellationPropagatesToProviders() = runBlocking {
        val started = CompletableDeferred<Unit>(); var cancelled = false
        val task = launch { searchCatalogs("query", listOf(source("waiting") { try { started.complete(Unit); awaitCancellation() } finally { cancelled = true } })) }
        started.await(); task.cancelAndJoin(); assertTrue(cancelled)
    }
    @Test fun changingAuthenticationOrDomainsInvalidatesPriorAccountBoundary() {
        val before = """{"execution":"declarative-html","domains":["source.example.org"],"authentication":{"type":"form"}}"""
        assertFalse(accountBoundaryChanged(before, before))
        assertTrue(accountBoundaryChanged(before, before.replace("source.example.org", "other.example.org")))
        assertTrue(accountBoundaryChanged(before, before.replace("form", "none")))
    }

    private fun cb(source: String, title: String, series: String? = null, author: String = "Iain M. Banks") =
        CatalogBook(source, "$source-$title", title, author, series = series)

    @Test fun mergesKnownAnnotationsArticlesAndAuthorOrder() {
        val a = cb("abb", "Consider Phlebas [MP3 128 kbps]", author = "Iain M. Banks")
        val b = cb("audible", "Consider Phlebas (Unabridged)", "Culture #1").copy(coverUrl = "https://c.example.org/x.jpg", description = "Culture novel")
        val g = groupCatalog(listOf(a, b)).single()
        assertEquals("Culture #1", g.book.series)
        assertEquals("Culture #1", g.displayOffer(a).series)
        assertEquals("https://c.example.org/x.jpg", g.displayOffer(a).coverUrl)
        assertEquals(1, groupCatalog(listOf(cb("a", "The Player of Games"), cb("b", "Player of Games"))).size)
        assertEquals(1, groupCatalog(listOf(cb("a", "Good Omens", author = "Neil Gaiman, Terry Pratchett"), cb("b", "Good Omens", author = "Terry Pratchett & Neil Gaiman"))).size)
    }

    @Test fun volumesAndOmnibusEditionsNeverMerge() {
        val books = listOf(cb("a", "Dune (Book 1)"), cb("b", "Dune (Book 2)"), cb("c", "Dune"), cb("d", "Dune (Omnibus)"))
        assertEquals(4, groupCatalog(books).size)
        // Same title but conflicting series positions are different books.
        assertEquals(2, groupCatalog(listOf(cb("a", "Dune", "Saga #1"), cb("b", "Dune", "Saga #2"))).size)
    }

    @Test fun searchRanksGloballyAcrossProviders() = runBlocking {
        val first = source("first") { listOf(cb("first", "Culture Shock", author = "Someone"), cb("first", "Use of Weapons", "Culture #3")) }
        val second = source("second") { listOf(cb("second", "Consider Phlebas", "Culture #1")) }
        val result = searchCatalogs("the culture", listOf(first, second))
        assertEquals(listOf("Consider Phlebas", "Use of Weapons", "Culture Shock"), result.books.map { it.title })
    }

    @Test fun browsePreservesProviderOrderAndUsesBrowseFunction() = runBlocking {
        val calls = mutableListOf<String>()
        val first = object : CatalogSource {
            override val info = SourceInfo("first", "first", "", false)
            override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
            override suspend fun search(query: String): List<CatalogBook> { calls += "search"; return emptyList() }
            override suspend fun browse(topic: String): List<CatalogBook> { calls += "browse"; return listOf(cb("first", "Zebra"), cb("first", "Apple")) }
        }
        val second = object : CatalogSource {
            override val info = SourceInfo("second", "second", "", false)
            override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
            override suspend fun search(query: String): List<CatalogBook> = error("Topic browsing must not search prose")
            override suspend fun browse(topic: String) = listOf(cb("second", "Mango"))
        }
        val result = searchCatalogs("Fantasy", listOf(first, second), browse = true)
        assertEquals(listOf("Zebra", "Apple", "Mango"), result.books.map { it.title })
        assertEquals(listOf("browse"), calls)
    }

    @Test fun audibleActionLabelFollowsOwnershipAndSignIn() {
        assertEquals("Sign in to download", audibleActionLabel(owned = false, signedIn = false))
        assertEquals("Download", audibleActionLabel(owned = true, signedIn = true))
        assertEquals("Download", audibleActionLabel(owned = true, signedIn = false))
        assertEquals("Check my Audible library", audibleActionLabel(owned = false, signedIn = true))
    }

    private fun countingSource(id: String, calls: MutableList<String>, block: (String) -> List<CatalogBook>) = object : CatalogSource {
        override val info = SourceInfo(id, id, "", false)
        override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
        override suspend fun search(query: String): List<CatalogBook> { synchronized(calls) { calls += "$id:$query" }; return block(query) }
    }

    @Test fun emptySourcesRetryWithTitleOnlyQuery() = runBlocking {
        val calls = mutableListOf<String>()
        val updates = mutableListOf<CatalogSearchBatch>()
        val a = countingSource("a", calls) { listOf(CatalogBook("a", "1", "Dune", "Frank Herbert")) }
        val b = countingSource("b", calls) { q -> if (q == "dune") listOf(CatalogBook("b", "1", "Dune", "Frank Herbert")) else emptyList() }
        val c = countingSource("c", calls) { throw SourceException.AuthRequired(401) }
        val d = countingSource("d", calls) { emptyList() }
        val result = searchCatalogs("dune frank herbert", listOf(a, b, c, d), onUpdate = { synchronized(updates) { updates += it } })
        assertTrue(result.books.any { it.sourceId == "b" })
        assertEquals(2, calls.count { it.startsWith("b:") })
        assertEquals(2, calls.count { it.startsWith("d:") })
        assertEquals(1, calls.count { it.startsWith("c:") })
        assertEquals(setOf("c"), result.failures.keys)
        assertEquals(0, result.pending)
        assertTrue(updates.any { it.pending == 2 })
    }

    @Test fun browseNeverRetries() = runBlocking {
        val calls = mutableListOf<String>()
        val a = object : CatalogSource {
            override val info = SourceInfo("a", "a", "", false)
            override val permissions = SourcePermissions(emptyList(), listOf("catalog.search"))
            override suspend fun search(query: String): List<CatalogBook> = emptyList()
            override suspend fun browse(topic: String): List<CatalogBook> { calls += topic; return if (calls.size == 1) emptyList() else listOf(cb("a", "x")) }
        }
        searchCatalogs("dune frank herbert", listOf(a), browse = true)
        assertEquals(1, calls.size)
    }
    @Test fun providerErrorsDoNotDiscardOtherResults() = runBlocking {
        val result = searchCatalogs("Martha", listOf(source("ok") { listOf(book("ok")) }, source("failed") { throw AssertionError("provider failure") }))
        assertEquals(listOf(book("ok")), result.books)
        assertEquals("Source unavailable", result.failures["failed"])
    }
    @Test fun coverPolicyChangesResetExistingSessionBoundaries() {
        val declared = """{"execution":"declarative-html","domains":["source.example.org"],"coverPolicy":"declared"}"""
        val external = declared.replace("\"declared\"", "\"any-https\"")
        assertFalse(accountBoundaryChanged(declared, declared))
        assertTrue(accountBoundaryChanged(declared, external))
        assertTrue(accountBoundaryChanged(external, declared))
        assertTrue(sessionBoundaryChanged(declared, external, SourceStore.ORIGIN_FILE, SourceStore.ORIGIN_FILE))
    }
}
