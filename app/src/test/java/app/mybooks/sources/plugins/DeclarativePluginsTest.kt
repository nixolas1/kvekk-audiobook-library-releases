package app.mybooks.sources.plugins

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.DeclarativeSource
import app.mybooks.sources.FakeFetcher
import app.mybooks.sources.FetchResult
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourcePackage
import app.mybooks.sources.TransferItem
import app.mybooks.sources.ok
import app.mybooks.sources.packageJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class DeclarativePluginsTest {
    private fun fixture(name: String) = checkNotNull(javaClass.classLoader.getResource("fixtures/plugins/$name")) { "missing fixture $name" }.readText()

    private fun example(name: String): String {
        val dir = listOf("examples/sources", "../examples/sources").map(::File).first { it.isDirectory }
        return File(dir, name).readText()
    }

    private val librivox get() = example("librivox-archive.source.json")
    private val openLibrary get() = example("openlibrary-metadata.source.json")

    private fun source(json: String, fetcher: FakeFetcher = FakeFetcher { ok("{}") }) = DeclarativeSource(SourcePackage.parse(json), fetcher)

    private fun invalid(json: String, contains: String) {
        val e = assertThrows(SourceException.InvalidPackage::class.java) { SourcePackage.parse(json) }
        assertTrue("'${e.reason}' should mention '$contains'", e.reason.contains(contains))
    }

    private val pride1005 = CatalogBook("org.archive.librivox", "prideandprejudice_1005_librivox", "Pride and Prejudice", "Jane Austen")

    private fun metadataFetcher(body: String = fixture("archive-metadata-pride-and-prejudice.json")) = FakeFetcher { ok(body) }

    // ---- LibriVox via Internet Archive ----

    @Test fun librivoxSearchMapsMetadataAndCoverTemplate() {
        val b = source(librivox).map(fixture("librivox-api-search-pride.json"))
        assertEquals(2, b.size)
        val first = b[0]
        assertEquals("org.archive.librivox", first.sourceId)
        assertEquals("pride_and_prejudice_librivox", first.id)
        assertEquals("Pride and Prejudice", first.title)
        assertEquals("Jane Austen", first.author)
        assertEquals("https://archive.org/services/img/pride_and_prejudice_librivox", first.coverUrl)
        assertEquals(47_204_000L, first.durationMs)
        assertNull(first.audioUrl)
    }

    @Test fun librivoxDetailsAddsSizeAndKeepsSearchMetadata() = runBlocking {
        val f = metadataFetcher()
        val d = source(librivox, f).details(pride1005.copy(durationMs = 40_193_000L))
        assertEquals("https://archive.org/metadata/prideandprejudice_1005_librivox", f.requests.single())
        assertEquals(pride1005.id, d.id)
        assertEquals("Pride and Prejudice", d.title)
        assertEquals(40_193_000L, d.durationMs)
        assertEquals(1_762_962_824L, d.sizeBytes)
    }

    @Test fun librivoxResolvesFullOriginalMp3ListWithoutDuplicates() = runBlocking {
        val f = metadataFetcher()
        val plan = source(librivox, f).resolve(pride1005)
        assertEquals(1, f.requests.size)
        plan as AcquisitionPlan.Ready
        assertEquals("org.archive.librivox:prideandprejudice_1005_librivox", plan.locator)
        val base = "https://archive.org/download/prideandprejudice_1005_librivox/"
        assertEquals((1..4).map { "${base}prideandprejudice_0${it}_austen.mp3" }, plan.items.map { (it as TransferItem.HttpFile).url })
        val first = plan.items.first() as TransferItem.HttpFile
        assertEquals("org.archive.librivox", first.sourceId)
        assertEquals("01 - Chapter 01", first.displayName)
        assertEquals(5_251_200L, first.expectedBytes)
        // no 64kb derivatives, m4b, jpg or ogg
        assertTrue(plan.items.none { (it as TransferItem.HttpFile).url.let { u -> "64kb" in u || u.endsWith(".m4b") || u.endsWith(".ogg") || u.endsWith(".jpg") } })
    }

    @Test fun resolveSortsNaturallyAndPrefersFirstListedFormat() = runBlocking {
        val body = """{"files":[
          {"name":"t10.mp3","source":"original","format":"VBR MP3","size":"10"},
          {"name":"t2.mp3","source":"original","format":"VBR MP3","size":"2"},
          {"name":"t1.mp3","source":"original","format":"VBR MP3","size":"1"},
          {"name":"t1_128.mp3","source":"original","format":"128Kbps MP3","size":"1"},
          {"name":"t1_64.mp3","source":"derivative","format":"VBR MP3","size":"1"}]}"""
        val plan = source(librivox, metadataFetcher(body)).resolve(pride1005) as AcquisitionPlan.Ready
        assertEquals(listOf("t1.mp3", "t2.mp3", "t10.mp3"), plan.items.map { (it as TransferItem.HttpFile).url.substringAfterLast('/') })
    }

    @Test fun resolveFallsBackToSecondFormatOnlyWhenFirstAbsent() = runBlocking {
        val body = """{"files":[{"name":"a.mp3","source":"original","format":"128Kbps MP3"},{"name":"b.mp3","source":"original","format":"64Kbps MP3"}]}"""
        val plan = source(librivox, metadataFetcher(body)).resolve(pride1005) as AcquisitionPlan.Ready
        assertEquals(listOf("a.mp3"), plan.items.map { (it as TransferItem.HttpFile).url.substringAfterLast('/') })
    }

    @Test fun resolveEncodesFileNamesAndSkipsEscapingOnes() = runBlocking {
        val body = """{"files":[
          {"name":"disc 1/ch 01#.mp3","source":"original","format":"VBR MP3"},
          {"name":"../../evil.mp3","source":"original","format":"VBR MP3"},
          {"name":"a//b.mp3","source":"original","format":"VBR MP3"},
          {"name":"ok.mp3","source":"original","format":"VBR MP3"},
          {"name":"ok.mp3","source":"original","format":"VBR MP3"}]}"""
        val plan = source(librivox, metadataFetcher(body)).resolve(pride1005) as AcquisitionPlan.Ready
        assertEquals(
            listOf(
                "https://archive.org/download/prideandprejudice_1005_librivox/disc%201/ch%2001%23.mp3",
                "https://archive.org/download/prideandprejudice_1005_librivox/ok.mp3",
            ),
            plan.items.map { (it as TransferItem.HttpFile).url },
        )
    }

    @Test fun bookIdCannotEscapeThePath() = runBlocking {
        val f = metadataFetcher("{}")
        val hostile = pride1005.copy(id = "../../x?y#z/w")
        source(librivox, f).details(hostile)
        assertEquals("https://archive.org/metadata/..%2F..%2Fx%3Fy%23z%2Fw", f.requests.single())
        // a bare dot-segment id is refused outright, no request made
        val g = metadataFetcher("{}")
        val plan = source(librivox, g).resolve(pride1005.copy(id = ".."))
        assertTrue(g.requests.isEmpty())
        assertTrue(plan is AcquisitionPlan.Unavailable)
    }

    @Test fun noMp3sFallsBackToExactProductPage() = runBlocking {
        val body = """{"files":[{"name":"x.m4b","source":"original","format":"Audiobook"}]}"""
        val plan = source(librivox, metadataFetcher(body)).resolve(pride1005) as AcquisitionPlan.ExternalAction
        assertEquals("https://archive.org/details/prideandprejudice_1005_librivox", plan.url)
        assertEquals("Open on archive.org", plan.label)
        // archive.org answers 200 {} for unknown identifiers
        assertTrue(source(librivox, metadataFetcher("{}")).resolve(pride1005) is AcquisitionPlan.ExternalAction)
    }

    @Test fun transientFailuresAreRetryableUnavailableAndNeverThrow() = runBlocking {
        fun plan(reply: () -> FetchResult) = runBlocking { source(librivox, FakeFetcher { reply() }).resolve(pride1005) }
        assertEquals(true, (plan { FetchResult(503, "") } as AcquisitionPlan.Unavailable).retryable)
        assertEquals(true, (plan { FetchResult(429, "", 30) } as AcquisitionPlan.Unavailable).retryable)
        assertEquals(true, (plan { throw SourceException.Network(IOException("offline")) } as AcquisitionPlan.Unavailable).retryable)
        assertTrue(plan { FetchResult(401, "") } is AcquisitionPlan.ExternalAction)
        assertTrue(plan { FetchResult(404, "") } is AcquisitionPlan.ExternalAction)
        assertTrue(plan { ok("<html>") } is AcquisitionPlan.ExternalAction)
    }

    @Test fun detailsFallsBackToSearchMetadataOnFailure() = runBlocking {
        val book = pride1005.copy(durationMs = 5)
        for (reply in listOf<() -> FetchResult>({ FetchResult(500, "") }, { ok("not json") }, { ok("[]") }, { throw SourceException.Network(IOException("x")) })) {
            assertEquals(book, source(librivox, FakeFetcher { reply() }).details(book))
        }
    }

    @Test fun foreignBookIsRejected() {
        assertThrows(SourceException.SourceNotFound::class.java) { runBlocking { source(librivox).details(pride1005.copy(sourceId = "other")) } }
        assertTrue(runBlocking { source(librivox).resolve(pride1005.copy(sourceId = "other")) } is AcquisitionPlan.Unavailable)
    }

    @Test fun tooManyFilesIsUnavailableNotTruncated() = runBlocking {
        val files = (1..301).joinToString(",") { """{"name":"c$it.mp3","source":"original","format":"VBR MP3"}""" }
        val plan = source(librivox, metadataFetcher("""{"files":[$files]}""")).resolve(pride1005)
        assertEquals(false, (plan as AcquisitionPlan.Unavailable).retryable)
    }

    // ---- Open Library ----

    @Test fun openLibraryMapsCoverTemplateAndMetadataOnly() {
        val b = source(openLibrary).map(fixture("openlibrary-search.json"))
        assertEquals("org.openlibrary.metadata", b[0].sourceId)
        assertEquals("/works/OL66554W", b[0].id)
        assertEquals("Pride and Prejudice", b[0].title)
        assertEquals("Jane Austen", b[0].author)
        assertEquals("https://covers.openlibrary.org/b/id/14348537-L.jpg", b[0].coverUrl)
        assertNull(b[0].audioUrl)
        assertTrue(b[0].tags.isNotEmpty())
        assertTrue(openLibrary.contains("Metadata only"))
        assertNull(source(openLibrary).map("""{"docs":[{"key":"/works/OL1W","title":"No cover"}]}""").single().coverUrl)
    }

    @Test fun openLibraryResolvesToExactWorkPageWithoutNetwork() = runBlocking {
        val f = FakeFetcher { error("no request expected") }
        val s = source(openLibrary, f)
        assertTrue(s.supportsResolution)
        assertFalse(s.supportsDetails)
        val plan = s.resolve(s.map(fixture("openlibrary-search.json"))[0]) as AcquisitionPlan.ExternalAction
        assertEquals("https://openlibrary.org/works/OL66554W", plan.url)
        assertTrue(plan.label.contains("metadata only"))
        assertTrue(f.requests.isEmpty())
        assertEquals(listOf("catalog.search", "acquisition.resolve"), SourcePackage.parse(openLibrary).permissions.capabilities)
    }

    @Test fun openLibraryRejectsEscapingWorkKeys() = runBlocking {
        val s = source(openLibrary)
        val bad = CatalogBook("org.openlibrary.metadata", "/works/../../account", "t", "")
        assertTrue(s.resolve(bad) is AcquisitionPlan.Unavailable)
        assertTrue(s.resolve(bad.copy(id = "/works//x")) is AcquisitionPlan.Unavailable)
    }

    // ---- schema validation, legacy ----

    @Test fun shippedPluginsDeclareHonestCapabilities() {
        assertEquals(listOf("catalog.search", "catalog.details", "acquisition.resolve"), SourcePackage.parse(librivox).permissions.capabilities)
        assertEquals(listOf("librivox.org", "archive.org"), SourcePackage.parse(librivox).permissions.domains)
    }

    @Test fun legacySearchOnlyPackageStillWorks() = runBlocking {
        val s = source(packageJson())
        assertFalse(s.supportsResolution)
        assertFalse(s.supportsDetails)
        assertEquals(listOf("catalog.search"), SourcePackage.parse(packageJson()).permissions.capabilities)
        val book = s.map("""{"items":[{"id":"1","title":"T","cover":"https://cdn.example.org/c.jpg"}]}""").single()
        assertEquals(0L, book.durationMs); assertEquals(0L, book.sizeBytes); assertNull(book.releaseDate); assertNull(book.narrator)
        assertEquals(book, s.details(book))
        assertTrue(s.resolve(book) is AcquisitionPlan.Unavailable)
    }

    @Test fun unknownAndMismatchedCapabilitiesAreRejected() {
        invalid(packageJson().replace("[\"catalog.search\"]", "[\"catalog.search\", \"download.torrent\"]"), "unsupported capability")
        invalid(packageJson().replace("[\"catalog.search\"]", "[\"catalog.search\", \"catalog.search\"]"), "duplicates")
        invalid(packageJson().replace("[\"catalog.search\"]", "[\"catalog.search\", \"acquisition.resolve\"]"), "requires an acquisition block")
        invalid(packageJson().replace("[\"catalog.search\"]", "[\"catalog.search\", \"catalog.details\"]"), "requires a details block")
        invalid(withBlocks(caps = "\"catalog.search\", \"catalog.details\""), "requires capability acquisition.resolve")
        invalid(withBlocks(caps = "\"catalog.search\", \"acquisition.resolve\""), "requires capability catalog.details")
        invalid(withBlocks(auth = "bearer"), "authentication")
    }

    private val details = """"details": {"url": "https://api.example.org/books/{id}", "fields": {"title": "title", "narrator": "narrator", "durationMs": "ms", "sizeBytes": "bytes", "releaseDate": "date"}}"""
    private val files = """"acquisition": {"type": "files", "filesPath": "files", "fileFields": {"name": "name"},
        "fileUrl": "https://cdn.example.org/a/{id}/{name:path}"}"""

    private fun withBlocks(
        caps: String = "\"catalog.search\", \"catalog.details\", \"acquisition.resolve\"",
        auth: String = "none",
        detailsJson: String = details,
        acquisitionJson: String = files,
        search: String = "",
    ): String = packageJson(auth = auth, extra = search)
        .replace("[\"catalog.search\"]", "[$caps]")
        .replaceFirst("\"search\":", "$detailsJson, $acquisitionJson, \"search\":")

    @Test fun newFieldsMapWithBoundsAndNormalization() {
        val s = source(packageJson(fields = "\"id\": \"id\", \"title\": \"title\", \"durationMs\": \"ms\", \"sizeBytes\": \"bytes\", \"releaseDate\": \"date\", \"narrator\": \"reader\""))
        val b = s.map("""{"items":[
          {"id":"1","title":"A","ms":3600000,"bytes":"1234","date":"2020-02-03T10:00:00Z","reader":" <b>Reader</b> One "},
          {"id":"2","title":"B","ms":-5,"bytes":"abc","date":"2020","reader":""},
          {"id":"3","title":"C","ms":1e99,"bytes":-1,"date":"2020-13-40"}]}""")
        assertEquals(3_600_000L, b[0].durationMs); assertEquals(1234L, b[0].sizeBytes)
        assertEquals("2020-02-03", b[0].releaseDate); assertEquals("Reader One", b[0].narrator)
        assertEquals(0L, b[1].durationMs); assertEquals(0L, b[1].sizeBytes); assertNull(b[1].releaseDate); assertNull(b[1].narrator)
        assertEquals(0L, b[2].durationMs); assertEquals(0L, b[2].sizeBytes); assertNull(b[2].releaseDate)
    }

    @Test fun clockDurations() {
        assertEquals(43071.0, Values.clockSeconds("11:57:51")!!, 0.0)
        assertEquals(90.0, Values.clockSeconds("1:30")!!, 0.0)
        assertEquals(90.5, Values.clockSeconds("90.5")!!, 0.0)
        assertEquals(991.09, Values.clockSeconds("16:31.09")!!, 0.001)
        assertNull(Values.clockSeconds("1:2:3:4")); assertNull(Values.clockSeconds("a:b")); assertNull(Values.clockSeconds("-5")); assertNull(Values.clockSeconds("1.5:20"))
    }

    @Test fun fieldTemplatesUseDeclaredVarsAndDropUnsafeValues() {
        val s = source(
            packageJson(
                extra = """"vars": {"cid": "cover.id"}, "templates": {"cover": "https://cdn.example.org/c/{cid}-L.jpg?id={id}"},""",
                fields = "\"id\": \"id\", \"title\": \"title\", \"cover\": \"cover.url\"",
            ),
        )
        val b = s.map("""{"items":[
          {"id":"a b","title":"1","cover":{"id":"77"}},
          {"id":"2","title":"2","cover":{"id":"../x"}},
          {"id":"3","title":"3"},
          {"id":"4","title":"4","cover":{"id":"9","url":"https://cdn.example.org/direct.jpg"}},
          {"id":"5","title":"5","cover":{"id":"9","url":"https://tracker.evil.net/p.gif"}}]}""")
        assertEquals("https://cdn.example.org/c/77-L.jpg?id=a%20b", b[0].coverUrl)
        assertEquals("https://cdn.example.org/c/..%2Fx-L.jpg?id=2", b[1].coverUrl) // encoded into one segment, cannot escape
        assertNull(b[2].coverUrl)
        assertEquals("https://cdn.example.org/direct.jpg", b[3].coverUrl)
        assertEquals("https://cdn.example.org/c/9-L.jpg?id=5", b[4].coverUrl)
    }

    @Test fun invalidTemplatesRejectedAtInstall() {
        fun cover(t: String) = packageJson(extra = """"vars": {"c": "c"}, "templates": {"cover": "$t"},""")
        SourcePackage.parse(cover("https://cdn.example.org/c/{c}.jpg"))
        invalid(cover("http://cdn.example.org/c/{c}.jpg"), "https")
        invalid(cover("https://cdn.example.org{c}"), "path after the host")
        invalid(cover("https://{c}.example.org/x"), "host")
        invalid(cover("https://evil.example.net/{c}"), "declared domain")
        invalid(cover("https://cdn.example.org/{nope}"), "unknown placeholder")
        invalid(cover("https://cdn.example.org/{c}#f"), "fragment")
        invalid(cover("https://cdn.example.org/x?{c}=1"), "whole parameter value")
        invalid(cover("https://cdn.example.org/x?a={c}x"), "whole parameter value")
        invalid(cover("https://cdn.example.org/x{c:path}"), "whole last path segments")
        invalid(cover("https://cdn.example.org/{c:path}/x"), "whole last path segments")
        invalid(cover("https://cdn.example.org/x?a={c:path}"), "only allowed in the path")
        invalid(cover("https://cdn.example.org/{c"), "malformed")
        invalid(cover("https://u:p@cdn.example.org/{c}"), "credentials")
        invalid(packageJson(extra = """"templates": {"title": "https://cdn.example.org/x"},"""), "not allowed")
        invalid(packageJson(extra = """"vars": {"id": "x"},"""), "reserved")
    }

    @Test fun detailsAndAcquisitionBlocksValidatedEagerly() {
        SourcePackage.parse(withBlocks())
        invalid(withBlocks(detailsJson = details.replace("https://api.example.org/books/{id}", "https://evil.example.net/{id}")), "declared domain")
        invalid(withBlocks(detailsJson = details.replace("{id}", "{book}")), "unknown placeholder")
        invalid(withBlocks(detailsJson = details.replace("\"url\"", "\"cmd\": \"x\", \"url\"")), "not a known key")
        invalid(withBlocks(acquisitionJson = files.replace("cdn.example.org", "evil.example.net")), "declared domain")
        invalid(withBlocks(acquisitionJson = files.replace("\"files\"", "\"scripts\"")), "must be \"files\" or \"external\"")
        invalid(withBlocks(acquisitionJson = files.replace("\"fileFields\": {\"name\": \"name\"}", "\"fileFields\": {\"size\": \"size\"}")), "must map name")
        invalid(withBlocks(acquisitionJson = files.replace("{name:path}", "{other}")), "unknown placeholder")
        invalid(withBlocks(acquisitionJson = files.replace("\"fileFields\"", "\"maxFiles\": 9999, \"fileFields\"")), "maxFiles")
        invalid(withBlocks(acquisitionJson = files.replace("\"fileFields\"", "\"exec\": \"x\", \"fileFields\"")), "not valid for type")
        invalid(withBlocks(acquisitionJson = """"acquisition": {"type": "external"}"""), "externalUrl is required")
        invalid(withBlocks(acquisitionJson = """"acquisition": {"type": "external", "externalUrl": "https://evil.example.net/{id}"}"""), "declared domain")
        invalid(withBlocks(detailsJson = """"details": "x""""), "details must be an object")
    }

    @Test fun genericFilesPluginResolvesAndDetailsMergeKeepsIdentity() = runBlocking {
        val replies = mapOf(
            "https://api.example.org/books/b1" to """{"title":"Detailed","narrator":"N. Arrator","ms":1000,"bytes":"5","date":"2021-05-06","id":"hijack","files":[{"name":"x.mp3"}]}""",
        )
        val f = FakeFetcher { ok(replies[it] ?: """{"files":[{"name":"x.mp3"}]}""") }
        val s = source(withBlocks(), f)
        assertTrue(s.supportsDetails && s.supportsResolution)
        val base = CatalogBook("org.example.books", "b1", "Short", "Au", description = "keep", durationMs = 0)
        val d = s.details(base)
        assertEquals("org.example.books", d.sourceId); assertEquals("b1", d.id)
        assertEquals("Detailed", d.title); assertEquals("Au", d.author); assertEquals("keep", d.description)
        assertEquals("N. Arrator", d.narrator); assertEquals(1000L, d.durationMs); assertEquals(5L, d.sizeBytes); assertEquals("2021-05-06", d.releaseDate)
        val plan = s.resolve(base) as AcquisitionPlan.Ready
        assertEquals("https://cdn.example.org/a/b1/x.mp3", (plan.items.single() as TransferItem.HttpFile).url)
        // no `acquisition.url` -> reuses details.url
        assertEquals("https://api.example.org/books/b1", f.requests.last())
    }

    @Test fun filesWithoutExternalFallbackAreUnavailableWhenEmpty() = runBlocking {
        val s = source(withBlocks(), FakeFetcher { ok("""{"files":[]}""") })
        val plan = s.resolve(CatalogBook("org.example.books", "b1", "t", "")) as AcquisitionPlan.Unavailable
        assertFalse(plan.retryable)
        assertNotNull(plan.reason)
    }
}
