package app.mybooks.sources.libby

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LibbyLibrariesTest {
    private fun manifest() = listOf("../marketplace/plugins/deichman-libby.source.json", "marketplace/plugins/deichman-libby.source.json")
        .map(::File).first { it.isFile }.readText()

    @Test fun parsesRecordedLiveDirectories() {
        val oslo = javaClass.getResource("/fixtures/libby/directory-oslo.json")!!.readText()
        val ny = javaClass.getResource("/fixtures/libby/directory-new-york.json")!!.readText()
        assertEquals("oslo", LibbyLibraryDirectory.parse(oslo).single().key)
        assertTrue(LibbyLibraryDirectory.parse(ny).any { it.key == "nypl" })
    }

    @Test(expected = SourceException.SourceChanged::class) fun changedDirectoryIsNotEmptySuccess() {
        LibbyLibraryDirectory.parse("{}")
    }

    @Test fun parsesBranchSystemsDeduplicatesAndRejectsUnsafeKeys() {
        val result = LibbyLibraryDirectory.parse("""{"branches":[
          {"city":"Oslo","country":"Norway","systems":[{"fulfillmentId":"oslo","name":"Oslo Public Library"}]},
          {"city":"Oslo","systems":[{"fulfillmentId":"oslo","name":"Duplicate"},{"fulfillmentId":"../bad","name":"Bad"}]}],
          "systems":[{"fulfillmentId":"nypl","name":"New York Public Library"}]}""")
        assertEquals(listOf("nypl", "oslo"), result.map { it.key })
        assertEquals("Oslo, Norway", result.last().location)
    }

    @Test fun directoryUsesOneSearchAndCanonicalizesOnlySelection() = runBlocking {
        val urls = mutableListOf<String>()
        val directory = LibbyLibraryDirectory(HttpFetcher { url, hosts ->
            urls += url
            assertTrue(hosts.size == 1)
            FetchResult(200, if ("autocomplete" in url) """{"systems":[{"fulfillmentId":"oslo","name":"Oslo"}]}"""
                else """{"preferredKey":"deichman","name":"Oslo Public Library"}""")
        })
        assertTrue(directory.search("a").isEmpty())
        val result = directory.search("Oslo library")
        assertEquals(1, urls.size)
        assertTrue(urls.single().endsWith("Oslo%20library"))
        assertEquals("deichman", directory.resolveLibrary(result.single()).key)
        assertEquals(2, urls.size)
    }

    @Test fun resultKeepsLibraryDuringSelectionChangeAndLegacyUsesDeichman() = runBlocking {
        var selected = LibbyLibrary("nypl", "New York Public Library")
        val urls = mutableListOf<String>()
        val source = LibbyCatalogSource(manifest(), HttpFetcher { url, _ ->
            urls += url
            selected = LibbyLibrary.DEICHMAN
            FetchResult(200, """{"items":[{"id":"123","title":"Dune","creators":[{"role":"Author","name":"Frank Herbert"}]}]}""")
        }) { listOf(selected) }
        val result = source.search("Dune").single()
        assertTrue(urls.first().contains("/libraries/nypl/media?"))
        assertEquals("nypl:123", result.id)
        assertTrue(result.availabilityLabel!!.contains("New York Public Library"))
        assertEquals("https://libbyapp.com/library/nypl/everything/page-1/123", source.resolve(result).url)
        assertEquals("https://libbyapp.com/library/deichman/everything/page-1/123", source.resolve(result.copy(id = "123")).url)
    }

    @Test fun multiLibraryInfoSearchDeduplicationAndCap() = runBlocking {
        val libA = LibbyLibrary("deichman", "Deichman")
        val libB = LibbyLibrary("nypl", "New York Public Library")
        var active = listOf(libA, libB, libA)
        val source = LibbyCatalogSource(manifest(), HttpFetcher { url, _ ->
            val key = Regex("/libraries/([^/]+)/media").find(url)!!.groupValues[1]
            val items = (1..30).joinToString(",") { i ->
                """{"id":"$i","title":"Book $i ($key)","creators":[{"role":"Author","name":"Author"}]}"""
            }
            FetchResult(200, """{"items":[$items]}""")
        }) { active }

        assertEquals("Libby · 2 libraries", source.info.name)
        assertTrue(source.info.description.contains("Browse your libraries"))

        val results = source.search("Book")
        assertEquals(50, results.size)
        assertEquals(results.distinctBy { it.id }.size, results.size)
        assertTrue(results.any { it.id.startsWith("deichman:") && it.availabilityLabel!!.contains("Deichman") })
        assertTrue(results.any { it.id.startsWith("nypl:") && it.availabilityLabel!!.contains("New York Public Library") })

        active = emptyList()
        assertEquals("Libby · Deichman", source.info.name)
    }

    @Test fun multiLibrarySearchIsolatesPartialFailureAndThrowsIfAllFail() = runBlocking {
        val libA = LibbyLibrary("deichman", "Deichman")
        val libB = LibbyLibrary("nypl", "New York Public Library")
        var failA = true
        var failB = false
        val source = LibbyCatalogSource(manifest(), HttpFetcher { url, _ ->
            val key = Regex("/libraries/([^/]+)/media").find(url)!!.groupValues[1]
            if ((key == "deichman" && failA) || (key == "nypl" && failB)) {
                FetchResult(500, "{}")
            } else {
                FetchResult(200, """{"items":[{"id":"77","title":"Survivor","creators":[{"role":"Author","name":"Author"}]}]}""")
            }
        }) { listOf(libA, libB) }

        val partial = source.search("Survivor")
        assertEquals(listOf("nypl:77"), partial.map { it.id })

        failB = true
        try {
            source.search("Survivor")
            fail("Expected failure when all active libraries fail")
        } catch (_: SourceException) { }
    }

    @Test fun multiLibraryTopicsMergeUpToThreeCachePerLibraryAndBrowseByTopicPrefix() = runBlocking {
        val libs = listOf(
            LibbyLibrary("deichman", "Deichman"),
            LibbyLibrary("nypl", "NYPL"),
            LibbyLibrary("bergen", "Bergen"),
            LibbyLibrary("fourth", "Fourth"),
        )
        var current = libs
        val topicFetches = mutableListOf<String>()
        val source = LibbyCatalogSource(manifest(), HttpFetcher { url, _ ->
            val key = Regex("/libraries/([^/]+)/media").find(url)!!.groupValues[1]
            if ("subject=" in url) {
                return@HttpFetcher FetchResult(200, """{"items":[{"id":"901","title":"Subject Book","creators":[{"role":"Author","name":"Author"}]}]}""")
            }
            topicFetches += key
            val subjects = when (key) {
                "deichman" -> """[{"id":"1","name":"Fiction","totalItems":100},{"id":"2","name":"History","totalItems":50}]"""
                "nypl" -> """[{"id":"10","name":"Fiction","totalItems":999},{"id":"11","name":"Mystery","totalItems":40}]"""
                "bergen" -> """[{"id":"20","name":"Nordic Noir","totalItems":25}]"""
                else -> """[{"id":"30","name":"Should Not Load","totalItems":5}]"""
            }
            FetchResult(200, """{"facets":{"subjects":{"items":$subjects}}}""")
        }) { current }

        val merged = source.topics()
        assertEquals(listOf("deichman", "nypl", "bergen"), topicFetches)
        assertEquals(listOf("deichman:1", "deichman:2", "nypl:11", "bergen:20"), merged.map { it.id })

        // Second call uses per-library cache without additional fetches.
        assertEquals(merged, source.topics())
        assertEquals(3, topicFetches.size)

        val nyplTopic = merged.first { it.id == "nypl:11" }
        val books = source.browseTopic(nyplTopic)
        assertEquals("nypl:901", books.single().id)

        current = listOf(LibbyLibrary("deichman", "Deichman"))
        try {
            source.browseTopic(nyplTopic)
            fail("Removed library topic must fail")
        } catch (error: IllegalArgumentException) {
            assertEquals("Library changed; choose a subject again", error.message)
        }
    }
    @Test fun recordedCatalogQueueFactsSurviveSerializationForTheirLibraryAndTitle() = runBlocking {
        val body = javaClass.getResource("/fixtures/plugins/deichman-libby-search.json")!!.readText()
        val source = LibbyCatalogSource(manifest(), HttpFetcher { _, _ -> FetchResult(200, body) }) {
            listOf(LibbyLibrary.DEICHMAN, LibbyLibrary("other", "Other library"))
        }
        val results = source.search("All Systems Red")
        val queued = results.first { it.id.startsWith("deichman:") && it.libbyAvailability?.holdsCount == 2 }
        assertEquals(21, queued.libbyAvailability!!.estimatedWaitDays)
        assertEquals(queued.id, "${queued.libbyAvailability!!.libraryKey}:${queued.libbyAvailability!!.titleId}")
        val other = results.single { it.id == "other:${queued.libbyAvailability!!.titleId}" }
        assertEquals("other", other.libbyAvailability!!.libraryKey)
        val json = kotlinx.serialization.json.Json
        val restored = json.decodeFromString(CatalogBook.serializer(), json.encodeToString(CatalogBook.serializer(), queued))
        assertEquals(queued, restored)
        assertNull(json.decodeFromString(CatalogBook.serializer(), """{"sourceId":"no.deichman.libby","id":"old","title":"Old","author":"Author"}""").libbyAvailability)
    }

}
