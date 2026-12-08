package app.mybooks.sources.plugins.html

import app.mybooks.sources.SourceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSourcePackageTest {
    private val abb = example("audiobookbay.source.json")

    private fun rejects(json: String, containing: String) {
        val e = assertThrows(SourceException.InvalidPackage::class.java) { HtmlSourcePackage.parse(json) }
        assertTrue("'${e.reason}' should mention '$containing'", e.reason.contains(containing))
    }

    @Test fun audiobookBayExampleIsAValidPackage() {
        val p = HtmlSourcePackage.parse(abb)
        assertEquals("audiobookbay", p.id)
        assertEquals(listOf("audiobookbay.lu", "www.audiobookbay.lu"), p.permissions.domains)
        assertEquals(listOf("catalog.search", "acquisition.resolve", "account.sign-in"), p.permissions.capabilities)
        assertEquals(false, p.info.builtIn)
        assertEquals(CoverPolicy.ANY_HTTPS, p.coverPolicy)
    }

    @Test fun executionAndProtocolAreExact() {
        rejects(abb.replace("declarative-html", "declarative-json"), "execution")
        rejects(abb.replace("declarative-html", "javascript"), "execution")
        rejects(abb.replace("\"protocolVersion\": 1", "\"protocolVersion\": 2"), "protocolVersion")
    }

    @Test fun capabilitiesMustMatchDeclaredSections() {
        rejects(abb.replace("\"account.sign-in\"", "\"catalog.search2\""), "unsupported capability")
        rejects(abb.replace(", \"account.sign-in\"", ""), "authentication")
        rejects(abb.replace("\"capabilities\": [\"catalog.search\", \"acquisition.resolve\", ", "\"capabilities\": [\"catalog.search\", "), "detail")
    }

    @Test fun selectorsAreBoundedAndRegexFree() {
        rejects(abb.replace("\"div.post\"", "\"div[class~=(a+)+$]\""), "regular-expression")
        rejects(abb.replace("\"div.post\"", "\"div:matches((a+)+$)\""), "regular-expression")
        rejects(abb.replace("\"div.post\"", "\"div:matchesOwn(x)\""), "regular-expression")
        rejects(abb.replace("\"div.post\"", "\"${"a".repeat(HtmlSelector.MAX_LENGTH + 1)}\""), "longer than")
        rejects(abb.replace("\"div.post\"", "\"div[\""), "valid CSS selector")
        rejects(abb.replace("\"div.post\"", "\"a:has(b:has(c:has(d)))\""), "deeply")
    }

    @Test fun transformsAreStaticAndBounded() {
        rejects(abb.replace("\"sizeToBytes\"", "\"eval\""), "unknown transform")
        rejects(abb.replace("\"splitLast\"", "\"regex\""), "unknown transform")
        rejects(abb.replace("\"selector\": \"p.center img[src]\", \"attr\": \"src\"", "\"selector\": \"p.center img[src]\", \"attr\": \"src onerror\""), "attribute name")
    }

    @Test fun urlsAreHttpsOnDeclaredDomainsOnly() {
        rejects(abb.replace("\"baseUrl\": \"https://audiobookbay.lu/\"", "\"baseUrl\": \"http://audiobookbay.lu/\""), "https")
        rejects(abb.replace("\"url\": \"https://audiobookbay.lu/?s={query}\"", "\"url\": \"https://evil.example/?s={query}\""), "declared domain")
        rejects(abb.replace("\"url\": \"https://audiobookbay.lu/?s={query}\"", "\"url\": \"https://audiobookbay.lu/{query}/?s=x\""), "{query}")
        rejects(abb.replace("\"loginUrl\": \"https://audiobookbay.lu/member/login.php\"", "\"loginUrl\": \"https://evil.example/login\""), "declared domain")
        rejects(abb.replace("\"loginUrl\": \"https://audiobookbay.lu/member/login.php\"", "\"loginUrl\": \"https://www.audiobookbay.lu/member/login.php\""), "cookieHosts")
        rejects(abb.replace("\"cookieHosts\": [\"audiobookbay.lu\"]", "\"cookieHosts\": [\"evil.example\"]"), "not a declared domain")
        rejects(abb.replace("\"domains\": [\"audiobookbay.lu\", \"www.audiobookbay.lu\"]", "\"domains\": [\"audiobookbay.lu\", \"10.0.0.1\"]"), "IP")
    }

    @Test fun loginCredentialsGoOnlyToAnHtmlFormTypeAndFixedSecretKey() {
        rejects(abb.replace("\"html-form\"", "\"basic\""), "html-form")
        // There is no manifest knob for the secret key: it is always "<id>.session", so a plugin cannot read another provider's secrets.
        assertEquals("audiobookbay.session", abbPackage().auth!!.secretKey(abbPackage().id))
    }

    @Test fun protectedBuiltInIdsAndBadIdsAreRejected() {
        assertThrows(SourceException.ProtectedSource::class.java) { HtmlSourcePackage.parse(abb.replace("\"id\": \"audiobookbay\"", "\"id\": \"audiobookdb\"")) }
        assertThrows(SourceException.ProtectedSource::class.java) { HtmlSourcePackage.parse(abb.replace("\"id\": \"audiobookbay\"", "\"id\": \"audible\"")) }
        rejects(abb.replace("\"id\": \"audiobookbay\"", "\"id\": \"A\""), "id")
    }

    @Test fun packageSizeIsCapped() {
        rejects(abb + " ".repeat(HtmlSourcePackage.MAX_PACKAGE_BYTES + 1), "larger than")
        rejects("[]", "object")
        rejects("{", "JSON")
    }

    @Test fun idAndTitleFieldsAreRequiredAndUnknownFieldsRejected() {
        rejects(abb.replace("\"id\": { \"selector\": \"div.postTitle h2 a[href]\", \"attr\": \"href\" },", ""), "map id")
        rejects(abb.replace("\"sizeBytes\": {", "\"audioUrl\": \"a\", \"sizeBytes\": {"), "unknown field")
    }

    @Test fun bookPathRuleIsStrict() {
        val p = abbPackage()
        assertEquals("/abss/a-b/", p.bookId("/abss/a-b/"))
        assertEquals("/abss/a-b/", p.bookId("https://audiobookbay.lu/abss/a-b/"))
        assertEquals("/abss/a-b/", p.bookId("https://www.audiobookbay.lu/abss/a-b/"))
        assertEquals(null, p.bookId("https://evil.example/abss/a-b/"))
        assertEquals(null, p.bookId("http://audiobookbay.lu/abss/a-b/"))
        assertEquals(null, p.bookId("//evil.example/abss/a-b/"))
        assertEquals(null, p.bookId("/dload-now?ll=1"))
        assertEquals(null, p.bookId("/abss/a-b/?x=1"))
        assertEquals(null, p.bookId("/abss/a-b/#x"))
        assertEquals(null, p.bookId("/abss/../admin/"))
        assertEquals(null, p.bookId("/abss/%2e%2e/"))
        assertEquals(null, p.bookId("/abss/a%2fb/"))
        assertEquals(null, p.bookId("/abss/a/b/"))
        assertEquals(null, p.bookId("/abss//"))
        assertEquals(null, p.bookId("https://user:pw@audiobookbay.lu/abss/a/"))
        assertEquals(null, p.bookId("https://audiobookbay.lu:8443/abss/a/"))
        assertTrue(p.isBookId("/abss/a-b/"))
        assertTrue(!p.isBookId("https://audiobookbay.lu/abss/a/"))
        assertTrue(!p.isBookId("//evil.example/abss/a/"))
    }
    @Test fun bookPathCannotResolveAsAnAuthority() {
        rejects(abb.replace("\"prefix\": \"/abss/\"", "\"prefix\": \"//other.example/\""), "bookPath.prefix")
    }
    @Test fun transformExpansionFailsBeforeOversizedOutput() {
        val replace = HtmlTransform.Replace("a", "a".repeat(120))
        assertThrows(SourceException.SourceChanged::class.java) { replace.apply("a".repeat(200)) }
        assertEquals(listOf("Example title"), HtmlTransform.Replace("_", " ").apply("Example_title"))
        val split = HtmlTransform.Split(listOf(","))
        assertThrows(SourceException.SourceChanged::class.java) { split.apply("a,".repeat(201)) }
    }
    @Test fun onlyUnmodifiedImageAttributesQualifyAsPublicCovers() {
        val doc = org.jsoup.Jsoup.parse("<img src='https://images.example.org/cover.jpg'><input value='private'>")
        val image = HtmlFieldSpec.parse(app.mybooks.sources.SourceJson.parse("""{"selector":"img","attr":"src"}"""), "cover")
        assertEquals("https://images.example.org/cover.jpg", image.unmodifiedImageSource(doc))
        val text = HtmlFieldSpec.parse(app.mybooks.sources.SourceJson.parse("""{"selector":"input","attr":"value"}"""), "cover")
        assertEquals(null, text.unmodifiedImageSource(doc))
        val transformed = HtmlFieldSpec.parse(app.mybooks.sources.SourceJson.parse("""{"selector":"img","attr":"src","transforms":["trim"]}"""), "cover")
        assertEquals(null, transformed.unmodifiedImageSource(doc))
    }
    @Test fun matchedValuesAndJoinAreBudgetedBeforeAllocation() {
        val spec = HtmlFieldSpec.parse(app.mybooks.sources.SourceJson.parse("""{"selector":"p","pick":"all","join":" "}"""), "field")
        val ordinary = org.jsoup.Jsoup.parse("<p>One</p><p>Two</p>")
        assertEquals("One Two", spec.first(ordinary))
        val large = org.jsoup.Jsoup.parse("<p>" + "a".repeat(15_000) + "</p><p>" + "b".repeat(15_000) + "</p>")
        assertThrows(SourceException.SourceChanged::class.java) { spec.values(large) }
        val image = HtmlFieldSpec.parse(app.mybooks.sources.SourceJson.parse("""{"selector":"img","attr":"src"}"""), "cover")
        assertEquals("https://images.example.org/cover.jpg", image.unmodifiedImageSource(org.jsoup.Jsoup.parse("<img src='  https://images.example.org/cover.jpg  '>")))
    }
}
