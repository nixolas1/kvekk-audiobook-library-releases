package app.mybooks.sources.plugins

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.DeclarativeSource
import app.mybooks.sources.FakeFetcher
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourcePackage
import app.mybooks.sources.ok
import app.mybooks.sources.packageJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PaidAndLibraryPluginsTest {
    private fun fixture(name: String) = checkNotNull(javaClass.classLoader.getResource("fixtures/plugins/$name")) { "missing fixture $name" }.readText()

    private fun example(name: String): String {
        val dir = listOf("examples/sources", "../examples/sources").map(::File).first { it.isDirectory }
        return File(dir, name).readText()
    }

    private val noRequests = FakeFetcher { error("no request expected") }
    private fun source(json: String, fetcher: FakeFetcher = noRequests) = DeclarativeSource(SourcePackage.parse(json), fetcher)

    private val deichman get() = source(example("deichman-libby.source.json"))
    private val deichmanBooks get() = deichman.map(fixture("deichman-libby-search.json"))

    // ---- Deichman via Libby ----

    @Test fun deichmanMapsRolesCoversDurationAndSeries() {
        val b = deichmanBooks
        assertEquals(listOf("3783062", "9967284"), b.map { it.id })
        val first = b[0]
        assertEquals("no.deichman.libby", first.sourceId)
        assertEquals("All Systems Red", first.title)
        assertEquals("Martha Wells", first.author)
        assertEquals("Kevin R. Free", first.narrator)
        assertEquals("The Murderbot Diaries", first.series)
        assertEquals(11_865_000L, first.durationMs)
        assertEquals(94_920_200L, first.sizeBytes)
        assertEquals("2017-12-01", first.releaseDate)
        assertTrue(first.coverUrl!!.startsWith("https://img1.od-cdn.com/ImageType-100/"))
        assertTrue(first.coverUrl!!.contains("416729FE"))
        assertTrue(b[1].coverUrl!!.startsWith("https://img1.od-cdn.com/"))
        assertFalse(b[1].description.contains('<'))
        assertTrue(b[1].description.isNotEmpty())
        assertNull(first.priceLabel)
    }

    @Test fun deichmanNarratorIsNotAuthorAndViceVersa() {
        for (b in deichmanBooks) assertFalse(b.author.contains("Free"))
        val body = """{"items":[{"id":"1","title":"T","creators":[
            {"name":"A. Author","role":"Author"},{"name":"B. Editor","role":"Editor"},
            {"name":"N. One","role":"Narrator"},{"name":"N. Two","role":"Narrator"},{"name":"N. Two","role":"Narrator"}]}]}"""
        val b = deichman.map(body).single()
        assertEquals("A. Author", b.author)
        assertEquals("N. One, N. Two", b.narrator)
    }

    @Test fun deichmanAvailabilityIsLabelledFromIsAvailable() {
        val b = deichmanBooks
        assertEquals("Not available now: place a hold", b[0].availabilityLabel)
        assertEquals("Available to borrow now", b[1].availabilityLabel)
        assertNull(deichman.map("""{"items":[{"id":"1","title":"T"}]}""").single().availabilityLabel)
    }

    @Test fun deichmanNeverMapsPreviewAsAudio() {
        // The fixture carries sample.href preview links; none may become audio.
        assertTrue(fixture("deichman-libby-search.json").contains("samples.overdrive.com"))
        for (b in deichmanBooks) {
            assertNull(b.audioUrl)
            assertNull(b.audioKind)
        }
        val withAudio = """{"items":[{"id":"1","title":"T","sample":{"href":"https://samples.overdrive.com/x"},"audioUrl":"https://thunder.api.overdrive.com/a.mp3"}]}"""
        assertNull(deichman.map(withAudio).single().audioUrl)
    }

    @Test fun deichmanOpensVerifiedLibbyShareTitleWithoutNetworkOrFakeAuth() = runBlocking {
        val d = deichman
        val plan = d.resolve(deichmanBooks[0]) as AcquisitionPlan.ExternalAction
        assertEquals("https://share.libbyapp.com/title/3783062", plan.url)
        assertEquals("Find this title in Libby", plan.label)
        assertTrue(d.resolve(deichmanBooks[0].copy(id = "..")) is AcquisitionPlan.Unavailable)
        val manifest = example("deichman-libby.source.json")
        assertTrue(manifest.contains("\"type\": \"none\""))
        assertTrue(manifest.contains("library card"))
    }

    @Test fun deichmanSearchUsesAudiobookOnlyLibraryEndpoint() = runBlocking {
        val f = FakeFetcher { ok("""{"items":[]}""") }
        runCatching { source(example("deichman-libby.source.json"), f).search("murderbot") }
        assertEquals(
            "https://thunder.api.overdrive.com/v2/libraries/deichman/media?mediaTypes=audiobook&perPage=24&query=murderbot",
            f.requests.single(),
        )
    }

    // ---- extract: behaviour ----

    private fun mapped(extract: String, record: String, fields: String = "\"id\": \"id\", \"title\": \"title\""): CatalogBook =
        source(packageJson(extra = "\"extract\": {$extract},", fields = fields)).map("""{"items":[$record]}""").single()

    @Test fun tagPrefixKeepsOnlyMatchesStripsAndDedupes() {
        val b = mapped(
            """"tags": {"from": "tags[]", "stripPrefix": "Genre_", "max": 2}""",
            """{"id":"1","title":"T","tags":["Genre_A","Other","Genre_","Genre_A","Genre_B","Genre_C"]}""",
        )
        assertEquals(listOf("A", "B"), b.tags)
    }

    @Test fun roleFilterNeedsValueAndSkipsNonObjects() {
        val b = mapped(
            """"narrator": {"from": "people[]", "where": {"path": "role", "equals": ["Narrator"]}, "value": "name"}""",
            """{"id":"1","title":"T","people":["Narrator", null, 4, {"role":"Narrator"}, {"role":"Narrator","name":"Real"}]}""",
        )
        assertEquals("Real", b.narrator)
    }

    @Test fun labelsMapExactValuesAndPrefixSuffixWrapNumbers() {
        val labelled = """"availabilityLabel": {"from": "ok", "labels": {"true": "Yes", "false": "No"}}"""
        assertEquals("Yes", mapped(labelled, """{"id":"1","title":"T","ok":true}""").availabilityLabel)
        assertEquals("No", mapped(labelled, """{"id":"1","title":"T","ok":false}""").availabilityLabel)
        assertNull(mapped(labelled, """{"id":"1","title":"T","ok":"TRUE"}""").availabilityLabel)
        val price = """"priceLabel": {"from": "p", "numeric": true, "prefix": "NOK ", "suffix": " incl. VAT"}"""
        assertEquals("NOK 159 incl. VAT", mapped(price, """{"id":"1","title":"T","p":159}""").priceLabel)
        assertEquals("NOK 7.99 incl. VAT", mapped(price, """{"id":"1","title":"T","p":"7.99"}""").priceLabel)
        for (bad in listOf("-1", "1e9", "7,99", "1.999", "free", "")) {
            assertNull(mapped(price, """{"id":"1","title":"T","p":"$bad"}""").priceLabel)
        }
    }

    @Test fun extractedTextIsSanitizedAndBounded() {
        val b = mapped(
            """"narrator": {"from": "n"}""",
            """{"id":"1","title":"T","n":"<b>Bold</b>   Name ${"x".repeat(200)}"}""",
        )
        assertFalse(b.narrator!!.contains('<'))
        assertTrue(b.narrator!!.length <= 80)
    }

    @Test fun absentExtractLeavesFieldsBehaviourUnchanged() {
        val fields = "\"id\": \"id\", \"title\": \"title\", \"author\": \"author\", \"tags\": \"tags[]\""
        val b = source(packageJson(fields = fields)).map("""{"items":[{"id":"1","title":"T","author":"A","tags":["x"]}]}""").single()
        assertEquals("A", b.author)
        assertEquals(listOf("x"), b.tags)
        assertNull(b.priceLabel)
        assertNull(b.availabilityLabel)
    }

    // ---- extract: eager validation ----

    private fun invalid(extract: String, contains: String, fields: String = "\"id\": \"id\", \"title\": \"title\"") {
        val e = assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(packageJson(extra = "\"extract\": {$extract},", fields = fields))
        }
        assertTrue("'${e.reason}' should mention '$contains'", e.reason.contains(contains))
    }

    @Test fun extractIsValidatedAtInstall() {
        invalid(""""title": {"from": "t"}""", "not allowed")
        invalid(""""narrator": {"from": "t", "regex": "x"}""", "not a known key")
        invalid(""""narrator": {"stripPrefix": "N_"}""", "from is required")
        invalid(""""narrator": {"from": "t[", "stripPrefix": "N_"}""", "extract.narrator.from")
        invalid(""""narrator": {"from": "t", "where": {"path": "r", "equals": ["x"]}}""", "requires value")
        invalid(""""narrator": {"from": "t", "value": "n", "where": {"path": "r", "equals": []}}""", "1..5")
        invalid(""""narrator": {"from": "t", "value": "n", "where": {"path": "r", "equals": ["x"], "or": 1}}""", "not a known key")
        invalid(""""priceLabel": {"from": "p", "labels": {"a": "b"}, "numeric": true}""", "cannot be combined")
        invalid(""""priceLabel": {"from": "p", "labels": {"a": "b"}, "stripPrefix": "x"}""", "cannot be combined")
        invalid(""""priceLabel": {"from": "p", "labels": {}}""", "labels needs")
        invalid(""""priceLabel": {"from": "p", "prefix": "${"x".repeat(21)}"}""", "prefix")
        invalid(""""narrator": {"from": "t", "max": 11}""", "max")
        invalid(""""narrator": {"from": "t", "max": "3"}""", "max")
        invalid(""""narrator": {"from": "t", "numeric": "yes"}""", "numeric")
        invalid(""""narrator": "tags[]"""", "must be an object")
        invalid(""""narrator": {"from": "t", "stripPrefix": ""}""", "stripPrefix")
        invalid(""""narrator": {"from": "t"}""", "both fields and extract", "\"id\": \"id\", \"title\": \"title\", \"narrator\": \"n\"")
    }

    @Test fun extractMustBeAnObject() {
        val e = assertThrows(SourceException.InvalidPackage::class.java) {
            SourcePackage.parse(packageJson(extra = "\"extract\": [],"))
        }
        assertTrue(e.reason.contains("extract must be an object"))
    }

    @Test fun shippedLibraryExampleIsSmallAndSearchable() {
        for (name in listOf("deichman-libby.source.json")) {
            val json = example(name)
            assertTrue(json.length < 4_000)
            val s = source(json)
            assertTrue(s.supportsResolution)
            assertFalse(s.supportsDetails)
        }
    }
}
