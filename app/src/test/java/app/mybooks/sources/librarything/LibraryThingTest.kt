package app.mybooks.sources.librarything

import app.mybooks.data.*
import app.mybooks.sources.*
import app.mybooks.sources.auth.SecretStore
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryThingTest {
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    private val dune = CatalogBook("reading-starters", "dune", "Dune", "Frank Herbert", isbn = "9780441172719")
    private val left = CatalogBook("reading-starters", "left", "The Left Hand of Darkness", "Ursula K. Le Guin", isbn = "9780441478125")
    private val output = CatalogBook("org.openlibrary.metadata", "out", "Pride and Prejudice", "Jane Austen", isbn = "9780141439518")
    private val reply = """{"request":[{"isbn":"0441172717","work":"1"},{"isbn":"0441478123","work":"2"}],"recommendations":[{"work":"3","fromworks":["1","2"],"isbns":["0141439513"]}]}"""
    private val bibliography = object : LibraryThingBibliography {
        override suspend fun isbnFor(book: CatalogBook) = book.isbn
        override suspend fun bookFor(isbn: String) = if (isbn == "9780141439518") output else null
    }
    @Test fun isbnChecksumsAndCanonicalMappingAreStrict() {
        assertEquals("9780441172719", canonicalIsbn("0-441-17271-7"))
        assertEquals("9780441478125", canonicalIsbn("0441478123"))
        assertNull(canonicalIsbn("0000000000000")); assertNull(canonicalIsbn("9780441172718")); assertNull(canonicalIsbn("0441172718"))
    }
    @Test fun quotaPersistsAttemptsAcrossInstancesAndRollingDay() {
        val directory = Files.createTempDirectory("lt-quota").toFile()
        var now = 1_000_000L
        val file = directory.resolve("quota.json")
        repeat(25) { assertTrue(LibraryThingQuota(file) { now }.reserve().allowed); now += 1_000 }
        assertFalse(LibraryThingQuota(file) { now }.reserve().allowed)
        now = 1_000_000L + 24 * 60 * 60_000
        assertTrue(LibraryThingQuota(file) { now }.reserve().allowed)
        assertFalse(LibraryThingQuota(file) { now }.reserve().allowed)
        directory.deleteRecursively()
    }
    @Test fun exactMultiSeedResponseMappingsAndCacheAreUsedByRealFeed(): Unit = runBlocking<Unit> {
        val directory = Files.createTempDirectory("lt-feed").toFile()
        val secrets = Secrets(); val account = LibraryThingConnection.forTest(secrets); account.saveKey("fake-personal-key")
        var dispatches = 0
        val client = LibraryThingRecommendations(account, LibraryThingQuota(directory.resolve("quota")), LibraryThingTransport { key, isbns ->
            assertEquals("fake-personal-key", key); assertEquals(listOf("9780441172719", "9780441478125"), isbns)
            dispatches++; reply
        }, bibliography, directory.resolve("cache"), debounceMillis = 0)
        val feed = PickBooksFeed(PickFeedProvider { request, _, _ ->
            if (request.kind != "librarything") PickFeedBatch(emptyList()) else client.load(request.seeds, true).let { PickFeedBatch(it.books, supportByWork = it.support) }
        }, onPreferencesChanged = client::setCurrentSeeds)
        feed.configure(listOf(dune, left), emptyList(), setOf("librarything"), "connected")
        feed.nextPage()
        val returned = feed.state.value.books.first { it.sourceId == "librarything" }
        assertEquals("Pride and Prejudice", returned.title)
        assertTrue(feed.state.value.reasons.getValue(catalogWorkKey(returned)).contains("LibraryThing · matches 2"))
        assertNull(returned.audioUrl)
        client.load(listOf(left, dune), true)
        assertEquals(1, dispatches)
        feed.markViewed(feed.state.value.books.size)
        account.disconnect(); feed.configure(emptyList(), emptyList(), emptySet(), "disconnected")
        assertFalse(feed.state.value.books.any { it.sourceId == "librarything" })
        assertTrue(secrets.values.isEmpty())
        directory.deleteRecursively()
    }
    @Test fun disconnectInvalidatesLateResultAndAReplacementAccountCannotReuseIt(): Unit = runBlocking<Unit> {
        val directory = Files.createTempDirectory("lt-switch").toFile()
        val secrets = Secrets(); val account = LibraryThingConnection.forTest(secrets); account.saveKey("fake-first-key")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val client = LibraryThingRecommendations(account, LibraryThingQuota(directory.resolve("quota")), LibraryThingTransport { _, _ ->
            entered.complete(Unit); release.await(); reply
        }, bibliography, directory.resolve("cache"), debounceMillis = 0)
        val pending = async { client.load(listOf(dune, left), true) }; entered.await()
        account.disconnect(); account.saveKey("fake-replacement-key")
        release.complete(Unit)
        assertTrue(pending.await().books.isEmpty())
        assertTrue(directory.resolve("cache").listFiles().isNullOrEmpty())
        directory.deleteRecursively()
    }
    @Test fun missingResolutionDisabledMetadataAndStaleSeedsDoNotDispatch(): Unit = runBlocking<Unit> {
        val directory = Files.createTempDirectory("lt-no-call").toFile()
        val account = LibraryThingConnection.forTest(Secrets()); account.saveKey("fake-personal-key")
        var calls = 0
        val client = LibraryThingRecommendations(account, LibraryThingQuota(directory.resolve("quota")), LibraryThingTransport { _, _ -> calls++; reply }, bibliography, directory.resolve("cache"), debounceMillis = 0)
        assertTrue(client.load(listOf(dune, left), false).books.isEmpty())
        assertTrue(client.load(listOf(dune), true).books.isEmpty())
        client.setCurrentSeeds(listOf(dune))
        assertTrue(client.load(listOf(dune, left), true).books.isEmpty())
        assertEquals(0, calls)
        directory.deleteRecursively()
    }
    @Test fun failedDispatchCountsAndIsNotRepeatedByScroll(): Unit = runBlocking<Unit> {
        val directory = Files.createTempDirectory("lt-failure").toFile()
        val account = LibraryThingConnection.forTest(Secrets()); account.saveKey("fake-personal-key")
        var calls = 0
        val client = LibraryThingRecommendations(account, LibraryThingQuota(directory.resolve("quota")), LibraryThingTransport { _, _ -> calls++; error("Untrusted payload must not escape") }, bibliography, directory.resolve("cache"), debounceMillis = 0)
        assertTrue(client.load(listOf(dune, left), true).retryable)
        client.load(listOf(dune, left), true)
        assertEquals(1, calls)
        val persisted = kotlinx.serialization.json.Json.decodeFromString<LibraryThingQuotaState>(directory.resolve("quota").readText())
        assertEquals(1, persisted.dispatched.size)
        directory.deleteRecursively()
    }
    @Test fun requestHasOnlyOfficialOriginAndProductionFields() {
        val url = libraryThingRequestUrl("fake-personal-key", listOf("9780441172719", "9780441478125"))
        assertEquals("https", url.scheme); assertEquals("www.librarything.com", url.host)
        assertEquals(setOf("apiKey", "isbns", "maxItems", "maxPerAuthor"), url.queryParameterNames)
        assertNull(url.queryParameter("showtitles"))
        assertFalse(LibraryThingSession("fake-personal-key", 1).toString().contains("fake-personal-key"))
    }
    @Test fun failedAccountPersistenceCannotReuseOldRevisionWithNewSecret(): Unit = runBlocking<Unit> {
        val secrets = Secrets()
        var invalidated = false
        val account = LibraryThingConnection.forTest(secrets, persist = { error("Disk failed") }, invalidate = { invalidated = true })
        try { account.saveKey("fake-personal-key"); fail("Save must fail closed") } catch (_: IllegalStateException) { }
        assertTrue(secrets.values.isEmpty())
        assertFalse(account.state.value.configured)
        assertNull(account.session())
        assertTrue(invalidated)
    }
    @Test fun cancelledMetadataRetriesSavedWhitelistedEvidenceWithoutAnotherDispatch(): Unit = runBlocking<Unit> {
        val directory = Files.createTempDirectory("lt-evidence").toFile()
        val account = LibraryThingConnection.forTest(Secrets()); account.saveKey("fake-personal-key")
        var calls = 0
        var cancelMetadata = true
        val resolver = object : LibraryThingBibliography {
            override suspend fun isbnFor(book: CatalogBook) = book.isbn
            override suspend fun bookFor(isbn: String): CatalogBook? = output
            override suspend fun booksFor(isbns: List<String>): Map<String, CatalogBook> {
                if (cancelMetadata) throw kotlinx.coroutines.CancellationException("Stopped metadata")
                return isbns.associateWith { output }
            }
        }
        fun client() = LibraryThingRecommendations(account, LibraryThingQuota(directory.resolve("quota")), LibraryThingTransport { _, _ -> calls++; reply }, resolver, directory.resolve("cache"), debounceMillis = 0)
        try { client().load(listOf(dune, left), true); fail("Metadata should cancel") } catch (_: kotlinx.coroutines.CancellationException) { }
        val evidence = directory.resolve("cache").listFiles()!!.single { it.name.endsWith("evidence.json") }.readText()
        assertFalse(evidence.contains("fake-personal-key")); assertFalse(evidence.contains("apiKey")); assertFalse(evidence.contains("title"))
        cancelMetadata = false
        assertEquals(1, client().load(listOf(dune, left), true).books.size)
        assertEquals(1, calls)
        directory.deleteRecursively()
    }
    @Test fun batchedBibliographicValidationRejectsWrongIsbnAndMissingAuthorsIndividually() {
        val response = kotlinx.serialization.json.Json.parseToJsonElement("""{
          "ISBN:9780441172719":{"title":"Dune","authors":[{"name":"Frank Herbert"}],"identifiers":{"isbn_10":["0441172717"]}},
          "ISBN:9780441478125":{"title":"Wrong neighboring edition","authors":[{"name":"Other Author"}],"identifiers":{"isbn_13":["9780441172719"]}},
          "ISBN:9780141439518":{"title":"Missing author","identifiers":{"isbn_13":["9780141439518"]}}
        }""").let { it as kotlinx.serialization.json.JsonObject }
        val parsed = parseOpenLibraryEditions(response, listOf("9780441172719", "9780441478125", "9780141439518"))
        assertEquals(setOf("9780441172719"), parsed.keys)
        assertEquals("Frank Herbert", parsed.getValue("9780441172719").author)
    }
}
