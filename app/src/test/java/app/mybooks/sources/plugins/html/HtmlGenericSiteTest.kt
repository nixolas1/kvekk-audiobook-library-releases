package app.mybooks.sources.plugins.html

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.AcquisitionPlanner
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceException
import app.mybooks.sources.TransferItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A second, differently shaped HTML site driven purely by another JSON config: the runtime has no per-site code.
 * Different domain, selectors, id path rule, query encoding, hidden CSRF field, button submit and verification evidence.
 */
class HtmlGenericSiteTest {
    private val manifest = """
    {
      "id": "shelf.books", "name": "Shelf", "description": "Another HTML site", "version": "2.1.0",
      "protocolVersion": 1, "execution": "declarative-html",
      "capabilities": ["catalog.search", "acquisition.resolve", "account.sign-in"],
      "domains": ["shelf.example.org", "cdn.shelf.example.org"],
      "baseUrl": "https://shelf.example.org/",
      "coverPolicy": "declared",
      "bookPath": { "prefix": "/books/", "maxSegment": 80 },
      "search": {
        "url": "https://shelf.example.org/find?title={query}",
        "recognize": "ul#results",
        "item": "ul#results > li.book",
        "maxResults": 2,
        "fields": {
          "id": { "selector": "a.t", "attr": "href" },
          "title": "a.t",
          "author": { "selector": "span.by", "transforms": [{ "type": "stripPrefix", "text": "by " }] },
          "series": { "selector": "span.series", "transforms": [{ "type": "splitFirst", "separator": " #", "part": "before" }] },
          "cover": { "selector": "img", "attr": "data-cover" },
          "tags": { "selector": "ul.tags li", "pick": "all", "transforms": [{ "type": "lowercase" }] },
          "sizeBytes": { "selector": "span.meta", "transforms": [{ "type": "sizeToBytes" }] }
        }
      },
      "detail": {
        "recognize": "h1.name", "title": "h1.name", "magnet": "a.mag",
        "table": { "rows": "dl.facts > div", "label": "dt", "value": "dd" },
        "infoHashLabels": ["btih"], "trackerLabels": ["announce"], "trackerSchemes": ["udp"], "maxTrackers": 1
      },
      "authentication": {
        "type": "html-form",
        "cookieHosts": ["shelf.example.org"],
        "loginUrl": "https://shelf.example.org/account/signin",
        "form": { "selector": "form#signin", "username": "input[type=email][name]" },
        "verify": {
          "url": "https://shelf.example.org/account/home",
          "loginHints": ["/account/signin"],
          "loginForms": ["form#signin:has(input[type=password])"],
          "authenticated": [{ "selector": "a.signout" }]
        },
        "logout": { "linkSelector": "a.signout" }
      }
    }
    """.trimIndent()

    private val hash = "9cd778a0c2bfd6973d17d054352964a5a67400dc"
    private val secrets = HtmlMemorySecrets()
    private var csrf = "tok123"
    private val site = FakeSite { route(it) }
    private val pkg = HtmlSourcePackage.parse(manifest)
    private fun source() = HtmlCatalogSource(pkg, secrets, site) { 1_000L }

    private fun route(r: HtmlRequest): HtmlResponse {
        val path = r.url.encodedPath
        val signedIn = r.headers["Cookie"]?.contains("shelf=ok") == true
        return when {
            path == "/find" -> html(
                """<ul id="results">
                  <li class="book"><a class="t" href="/books/12-dune">Dune</a><span class="by">by Frank Herbert</span><span class="series">Dune #1</span>
                     <img data-cover="https://cdn.shelf.example.org/c/12.jpg"><span class="meta">512 MB</span><ul class="tags"><li>SciFi</li><li>Classic</li></ul></li>
                  <li class="book"><a class="t" href="https://shelf.example.org/books/13-messiah?ref=x">Messiah</a></li>
                  <li class="book"><a class="t" href="/books/14-children">Children</a><img data-cover="https://tracker.example.net/p.jpg"></li>
                  <li class="book"><a class="t" href="/books/15-heretics">Heretics</a></li></ul>""",
            )
            path == "/books/12-dune" -> html(
                """<h1 class="name">Dune</h1><a class="mag" href="magnet:?xt=urn:btih:$hash&dn=Dune&tr=udp%3A%2F%2Fa.example.net%3A1%2Fannounce">Get</a>
                   <a class="mag" href="https://ads.example.net/offer">Fast download</a>
                   <dl class="facts"><div><dt>BTIH:</dt><dd>$hash</dd></div></dl>""",
            )
            path == "/books/20-table-only" -> html(
                """<h1 class="name">Table</h1><dl class="facts"><div><dt>BTIH</dt><dd>$hash</dd></div>
                   <div><dt>Announce</dt><dd>udp://one.example.net:1/announce</dd></div><div><dt>Announce</dt><dd>udp://two.example.net:2/announce</dd></div>
                   <div><dt>Announce</dt><dd>http://skipped.example.net/announce</dd></div></dl>""",
            )
            path == "/books/21-base32" -> html("""<h1 class="name">B32</h1><a class="mag" href="magnet:?xt=urn:btih:MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U">m</a>""")
            path == "/account/signin" && !r.isPost -> html(
                """<form id="signin" action="/account/signin" method="post"><input type="hidden" name="csrf" value="$csrf">
                   <input type="email" name="email"><input type="password" name="pw"><button>Go</button></form>""",
                "sid=pre; Path=/",
            )
            path == "/account/signin" -> {
                val f = r.form!!.toMap()
                if (f["csrf"] == csrf && f["email"] == "a@b.c" && f["pw"] == "pw1" && r.headers["Cookie"]?.contains("sid=pre") == true) {
                    redirect("/account/home", 303, "shelf=ok; Path=/; Max-Age=3600; Secure")
                } else html("""<form id="signin" action="/account/signin"><input type="password" name="pw"><input type="email" name="email"></form>""")
            }
            path == "/account/home" ->
                if (signedIn) html("""<h1>Welcome</h1><a class="signout" href="/account/signout">Sign out</a>""") else redirect("/account/signin?next=/account/home")
            path == "/account/signout" -> redirect("/")
            else -> HtmlResponse(404)
        }
    }

    @Test fun differentSiteSearchUsesItsOwnSelectorsRulesAndEncoding() = runBlocking {
        val books = source().search("Dune  Messiah")
        assertEquals("https://shelf.example.org/find?title=Dune%20Messiah", site.requests.single().url.toString()) // percent, case kept
        assertEquals(2, books.size) // maxResults
        val dune = books[0]
        assertEquals("shelf.books", dune.sourceId)
        assertEquals("/books/12-dune", dune.id)
        assertEquals("Dune", dune.title)
        assertEquals("Frank Herbert", dune.author)
        assertEquals("Dune", dune.series)
        assertEquals("https://cdn.shelf.example.org/c/12.jpg", dune.coverUrl)
        assertEquals(listOf("scifi", "classic"), dune.tags)
        assertEquals(512L shl 20, dune.sizeBytes)
        assertEquals("/books/14-children", books[1].id) // the ref=x link carries a query, so it is not a book id
    }

    @Test fun absoluteLinkWithQueryIsNotABookButUndeclaredCoverIsDropped() = runBlocking {
        val s = HtmlCatalogSource(HtmlSourcePackage.parse(manifest.replace("\"maxResults\": 2", "\"maxResults\": 5")), secrets, site)
        val books = s.search("x")
        assertEquals(listOf("/books/12-dune", "/books/14-children", "/books/15-heretics"), books.map { it.id })
        assertNull(books[1].coverUrl) // tracker.example.net is not a declared domain and coverPolicy is "declared"
    }

    @Test fun explicitMagnetIsUsedAndAdLinksAreIgnored() = runBlocking {
        val plan = source().resolve(CatalogBook("shelf.books", "/books/12-dune", "Dune", "")) as AcquisitionPlan.Ready
        val t = plan.items.single() as TransferItem.Torrent
        assertEquals(hash, t.infoHash)
        assertTrue(t.magnetUri!!.startsWith("magnet:?xt=urn:btih:$hash"))
        assertFalse(t.magnetUri!!.contains("ads.example"))
        assertEquals("shelf.books:/books/12-dune", plan.locator)
    }

    @Test fun tableLabelsBuildAMagnetWithSchemeFilteredAndBoundedTrackers() = runBlocking {
        val plan = source().resolve(CatalogBook("shelf.books", "/books/20-table-only", "t", "")) as AcquisitionPlan.Ready
        val magnet = (plan.items.single() as TransferItem.Torrent).magnetUri!!
        assertEquals(hash, AcquisitionPlanner.magnetInfoHash(magnet))
        assertEquals(1, "&tr=".toRegex().findAll(magnet).count()) // maxTrackers 1, http scheme not allowed by this config
        assertTrue(magnet.contains("one.example.net"))
        assertFalse(magnet.contains("skipped"))
    }

    @Test fun base32MagnetWithoutATableIsAccepted() = runBlocking {
        val plan = source().resolve(CatalogBook("shelf.books", "/books/21-base32", "t", "")) as AcquisitionPlan.Ready
        assertEquals("MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U", (plan.items.single() as TransferItem.Torrent).infoHash)
    }

    @Test fun signInWithHiddenTokenIsVerifiedAndStoredUnderThePluginsOwnKey() = runBlocking {
        val s = source()
        s.login("a@b.c", "pw1")
        assertTrue(s.isAuthenticated())
        assertTrue(secrets.map.keys == setOf("shelf.books.session"))
        val post = site.requests.single { it.isPost }
        assertEquals(listOf("csrf" to "tok123", "email" to "a@b.c", "pw" to "pw1"), post.form)
        // 303 after POST became a GET to the declared host; the cookie came from a host-only Set-Cookie with Max-Age.
        assertTrue(secrets.map.values.single().contains("shelf"))
        assertFalse(secrets.map.values.single().contains("pw1"))
        s.logout()
        assertFalse(s.isAuthenticated())
        assertTrue(site.requests.any { it.url.encodedPath == "/account/signout" })
    }

    @Test fun badPasswordAndMissingProofAreFailuresNotSuccess() {
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { source().login("a@b.c", "wrong") } }
        assertEquals(HtmlLoginException.Reason.INVALID_CREDENTIALS, e.reason)
        assertTrue(secrets.map.isEmpty())
        // Site accepts the POST but never shows a signed-in page: verification fails, nothing stored.
        val accepting = HtmlCatalogSource(pkg, secrets, FakeSite { r ->
            when {
                r.url.encodedPath == "/account/signin" && !r.isPost -> html("""<form id="signin" action="/account/signin"><input type="email" name="email"><input type="password" name="pw"></form>""")
                r.isPost -> redirect("/account/home", 302, "shelf=ok; Path=/")
                else -> html("<html><body>Welcome back, but no proof</body></html>")
            }
        })
        val e2 = assertThrows(HtmlLoginException::class.java) { runBlocking { accepting.login("a@b.c", "pw1") } }
        assertEquals(HtmlLoginException.Reason.NOT_VERIFIED, e2.reason)
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun signInIsUnsupportedWhenThePackageDeclaresNone() {
        val noAuth = manifest
            .replace(", \"account.sign-in\"", "")
            .replace(Regex(",\\s*\"authentication\": \\{.*\\}\\s*\\}\\s*$", RegexOption.DOT_MATCHES_ALL), "\n}")
        val s = HtmlCatalogSource(HtmlSourcePackage.parse(noAuth), secrets, site)
        assertFalse(s.isAuthenticated())
        assertThrows(SourceException.Unsupported::class.java) { runBlocking { s.login("a", "b") } }
        assertTrue(site.requests.isEmpty())
    }

    @Test fun packageRejectsSelectorsThatWouldBeUnboundedOrUnsafe() {
        for (bad in listOf("a:matchesOwn(^(x+)+$)", "a[href~=(.*)*]", "a".repeat(HtmlSelector.MAX_LENGTH + 1))) {
            assertThrows(bad, SourceException.InvalidPackage::class.java) { HtmlSourcePackage.parse(manifest.replace("\"ul#results > li.book\"", "\"$bad\"")) }
        }
    }
}
