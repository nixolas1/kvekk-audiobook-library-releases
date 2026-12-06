package app.mybooks.sources.plugins

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.DeclarativeSource
import app.mybooks.sources.FakeFetcher
import app.mybooks.sources.FetchResult
import app.mybooks.sources.OLD_LIBRIVOX_SHA256
import app.mybooks.sources.SourceStore
import app.mybooks.sources.replaceBundledPackageIfExact
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourcePackage
import app.mybooks.sources.TransferItem
import app.mybooks.sources.ok
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Internet Archive audiobooks plugin and the LibriVox-API package, against trimmed real responses (15 Nov 2026). */
class ArchiveAudiobookPluginsTest {
    private fun fixture(name: String) = checkNotNull(javaClass.classLoader.getResource("fixtures/plugins/$name")) { "missing fixture $name" }.readText()
    private fun example(name: String): String {
        val dir = listOf("examples/sources", "../examples/sources").map(::File).first { it.isDirectory }
        return File(dir, name).readText()
    }
    private val ia get() = example("internet-archive-audiobooks.source.json")
    private val librivoxApi get() = example("librivox-archive.source.json")
    private fun source(json: String, f: FakeFetcher = FakeFetcher { ok("{}") }) = DeclarativeSource(SourcePackage.parse(json), f)
    private fun files(plan: AcquisitionPlan) = (plan as AcquisitionPlan.Ready).items.map { (it as TransferItem.HttpFile).url.substringAfterLast('/') }

    // ---- Internet Archive audiobooks ----

    @Test fun iaSearchExcludesLibrivoxLendingAndRestrictedItems() = runBlocking {
        val f = FakeFetcher { ok(fixture("archive-audiobooks-search.json")) }
        source(ia, f).search("dune")
        val url = java.net.URLDecoder.decode(f.requests.first(), "UTF-8")
        assertTrue(url, "subject:(audiobook OR audiobooks)" in url)
        assertTrue(url, "-collection:librivoxaudio" in url)
        assertTrue(url, "-collection:(inlibrary OR printdisabled)" in url)
        assertTrue(url, "-access-restricted-item:true" in url)
        assertTrue(url, "sort[]=downloads desc" in url)
    }

    @Test fun iaSearchMapsFields() {
        val b = source(ia).map(fixture("archive-audiobooks-search.json"))
        assertEquals(4, b.size)
        val dune = b.first { it.id == "dune-part-ii" }
        assertEquals("org.archive.audiobooks", dune.sourceId)
        assertEquals("Dune, Book 1 (Audiobook)", dune.title)
        assertEquals("Frank Herbert", dune.author)
        assertEquals(2_465_687_204L, dune.sizeBytes)
        assertEquals("1965-01-01", dune.releaseDate)
        assertEquals("https://archive.org/services/img/dune-part-ii", dune.coverUrl)
        assertNull(dune.audioUrl)
    }

    @Test fun iaAcquisitionPicksOneMp3FormatSortedAndSkipsOtherRenditions() = runBlocking {
        val f = FakeFetcher { ok(fixture("archive-metadata-dune-audiobook.json")) }
        val plan = source(ia, f).resolve(CatalogBook("org.archive.audiobooks", "dune-part-ii", "Dune", "Frank Herbert"))
        assertEquals(listOf("Dune%20-%20Part%20I.mp3", "Dune%20-%20Part%20II.mp3", "Dune%20-%20Part%20III.mp3", "Dune%20-%20Part%20IV.mp3"), files(plan))
        assertEquals("org.archive.audiobooks:dune-part-ii", (plan as AcquisitionPlan.Ready).locator)
        assertTrue(f.requests.single().startsWith("https://archive.org/metadata/dune-part-ii"))
    }

    @Test fun iaAcquisitionAcceptsDerivativeMp3ButNeverMetadataFiles() = runBlocking {
        val body = """{"files":[
          {"name":"a.flac","source":"original","format":"Flac"},
          {"name":"b.mp3","source":"derivative","format":"VBR MP3"},
          {"name":"a.mp3","source":"derivative","format":"VBR MP3"},
          {"name":"x_archive.torrent","source":"metadata","format":"Archive BitTorrent"},
          {"name":"x_meta.mp3","source":"metadata","format":"VBR MP3"}]}"""
        val plan = source(ia, FakeFetcher { ok(body) }).resolve(CatalogBook("org.archive.audiobooks", "x", "T", "A"))
        assertEquals(listOf("a.mp3", "b.mp3"), files(plan))
    }

    // ---- LibriVox via its own API ----

    @Test fun librivoxApiSearchMapsNarratorsDurationLanguageGenresAndIaId() {
        val b = source(librivoxApi).map(fixture("librivox-api-search-pride.json"))
        val pride = b.first { it.title == "Pride and Prejudice" }
        assertEquals("pride_and_prejudice_librivox", pride.id) // archive.org id keeps downloads and covers working
        assertEquals("Jane Austen", pride.author)
        assertEquals("Chris Goringe, Kara Shallenberg (1969-2023), Kristen McQuillin", pride.narrator)
        assertEquals(47_204_000L, pride.durationMs) // 13h06m44s
        assertEquals("English", pride.language)
        assertEquals(listOf("Romance"), pride.tags)
        assertEquals("https://archive.org/services/img/pride_and_prejudice_librivox", pride.coverUrl)
        assertTrue(pride.description.isNotEmpty() && '<' !in pride.description)
        val play = b.first { it.id == "prideandprejudice_1212_librivox" } // url_iarchive without www
        assertEquals(4, play.narrator!!.split(", ").size) // max 4
    }

    // ---- bounded extract extensions ----

    @Test fun extractIdAppendAndAfterLastWork() {
        val json = """{"books":[{"u":"https://x/details/abc_1","t":"T","p":[{"f":"Ann","l":"Lee"},{"f":"","l":"Solo"},{"f":"Bo"}]}]}"""
        val pkg = ia.replace("\"fields\": {\n      \"id\": \"identifier\",", "\"extract\": {\"id\": {\"from\": \"u\", \"afterLast\": \"/\"}, \"author\": {\"from\": \"p[]\", \"value\": \"f\", \"append\": \"l\"}},\n    \"fields\": {")
            .replace("\"author\": \"creator\",", "")
            .replace("\"resultsPath\": \"response.docs\"", "\"resultsPath\": \"books\"")
            .replace("\"title\": \"title\",", "\"title\": \"t\",")
        val b = source(pkg).map(json).single()
        assertEquals("abc_1", b.id)
        assertEquals("Ann Lee, Bo", b.author) // entries missing the appended part keep the main value; missing main is skipped
    }

    @Test fun afterLastNeedsTheSeparatorAndBadCombinationsAreRejected() {
        val none = ia.replace("\"fields\": {\n      \"id\": \"identifier\",", "\"extract\": {\"id\": {\"from\": \"u\", \"afterLast\": \"/\"}},\n    \"fields\": {")
            .replace("\"resultsPath\": \"response.docs\"", "\"resultsPath\": \"books\"")
            .replace("\"title\": \"title\",", "\"title\": \"t\",")
        assertTrue(source(none).map("""{"books":[{"u":"noslash","t":"T"}]}""").isEmpty())
        fun invalid(extra: String) = assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(none.replace("\"afterLast\": \"/\"", extra))
        }
        invalid("\"append\": \"x\"") // append needs value
        invalid("\"afterLast\": \"/\", \"stripPrefix\": \"a\"")
        invalid("\"afterLast\": \"\"")
        assertFalse(librivoxApi.isEmpty())
    }

    @Test fun notFoundIsEmptyOnlyForJsonBodiesAndOnlyWhenOptedIn(): Unit = runBlocking {
        val notFound = FetchResult(404, """{"error":"Audiobooks could not be found"}""")
        assertTrue(source(librivoxApi, FakeFetcher { notFound }).search("the hobbit").isEmpty())
        assertThrows(SourceException.BadStatus::class.java) { runBlocking { source(librivoxApi, FakeFetcher { FetchResult(404, "<html>nope</html>") }).search("hobbit") } }
        assertThrows(SourceException.BadStatus::class.java) { runBlocking { source(librivoxApi, FakeFetcher { FetchResult(500, "{}") }).search("hobbit") } }
        assertThrows(SourceException.BadStatus::class.java) { runBlocking { source(ia, FakeFetcher { notFound }).search("hobbit") } }
        assertThrows(SourceException.InvalidPackage::class.java) { SourcePackage.parse(librivoxApi.replace("\"notFoundIsEmpty\": true", "\"notFoundIsEmpty\": \"yes\"")) }
    }

    @Test fun librivoxVariantRetryContinuesAfterJsonNotFound(): Unit = runBlocking {
        val f = FakeFetcher { url -> if ("%5Ehobbit" in url) FetchResult(200, fixture("librivox-api-search-pride.json")) else FetchResult(404, """{"error":"x"}""") }
        val found = source(librivoxApi, f).search("the hobbit")
        assertTrue(f.requests.size >= 2)
        assertTrue(found.isNotEmpty())
    }

    @Test fun librivoxOldPackageIsUpgradedOnlyWhenExactAndNeverResurrected() {
        val dir = java.io.File(java.nio.file.Files.createTempDirectory("lv").toFile(), "sources")
        val s = SourceStore(dir, FakeFetcher { ok("{}") })
        val old = fixture("librivox-archive-1.1.0.source.json")
        val file = java.io.File(dir, SourceStore.fileName("org.archive.librivox"))
        assertFalse(replaceBundledPackageIfExact(file, OLD_LIBRIVOX_SHA256, librivoxApi, s::install)) // deleted: not resurrected
        s.install(old)
        assertTrue(replaceBundledPackageIfExact(file, OLD_LIBRIVOX_SHA256, librivoxApi, s::install))
        assertEquals("LibriVox", s.source("org.archive.librivox").info.name)
        s.install(old.replace("LibriVox (Internet Archive)", "My LibriVox"))
        assertFalse(replaceBundledPackageIfExact(file, OLD_LIBRIVOX_SHA256, librivoxApi, s::install)) // user-modified
        assertEquals("My LibriVox", s.source("org.archive.librivox").info.name)
    }
}
