package app.mybooks.sources.plugins.html

import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.AcquisitionPlanner
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceException
import app.mybooks.sources.TransferItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The JSON-only AudiobookBay plugin against the real-page fixtures the compiled source was built on. */
class HtmlAudiobookBayPluginTest {
    private val site = AbbSite()
    private val secrets = HtmlMemorySecrets()
    private val pkg = abbPackage()
    private var now = 1_000_000L
    private fun source(store: HtmlMemorySecrets = secrets) = HtmlCatalogSource(pkg, store, site.site) { now }
    private val base = "https://audiobookbay.lu/".toHttpUrl()

    // ---- search ----

    @Test fun searchParsesRealCards() = runBlocking {
        val books = source().search("  Harry   Potter ")
        assertEquals("https://audiobookbay.lu/?s=harry+potter", site.site.requests.single().url.toString())
        assertEquals(3, books.size)
        val b = books[2]
        assertEquals("audiobookbay", b.sourceId)
        assertEquals("/abss/harry-pyotter-complete-series-chapterized-full-cast-edition-jk-rowling/", b.id)
        assertEquals("Harry Potter, Complete Series, Chapterized (Full-Cast Edition)", b.title)
        assertEquals("J.K. Rowling", b.author)
        assertEquals("https://files.catbox.moe/lm3wtn.jpg", b.coverUrl) // Public, unmodified img[src].
        assertEquals(listOf("Adventure", "Fantasy", "Full Cast", "Teen & Young Adult", "Harry Potter", "Magic", "Witchcraft", "Wizardry"), b.tags)
        assertTrue(b.description.startsWith("Language: English · Posted: 17 May 2026"))
        assertTrue(b.description.contains("Opus") && b.description.contains("File Size: 4.63 GBs"))
        assertEquals((4.63 * (1L shl 30)).toLong(), b.sizeBytes)
        assertEquals("https://audiobookbay.lu" + b.id, b.sourceUrl)
        assertEquals("English", b.language)
        assertEquals("2026-05-17", b.uploadDate)
        assertNull(b.releaseDate)
        assertNull(b.seeders)
        assertEquals((7.42 * (1L shl 30)).toLong(), books[0].sizeBytes)
        // The site's "Direct Download" ad links are never surfaced as audio.
        assertTrue(books.all { it.audioUrl == null && it.audioKind == null })
        assertEquals("/abss/harry-potter-simplified-chinese-jk-rowling-jk-%e7%bd%97%e7%90%b3/", books[1].id)
        assertEquals("J.K. Rowling, J.K. 罗琳", books[1].author)
        assertFalse(source().isAuthenticated())
    }

    @Test fun optionalHtmlCountsPreserveZeroAndRejectUnreportedValues() {
        // Synthetic explicit metadata exercises the generic runtime; real ABB fixtures report no seed count.
        val manifest = example("audiobookbay.source.json").replace(
            "\"sizeBytes\": {", "\"seeders\": { \"selector\": \"[data-seeders]\", \"attr\": \"data-seeders\" }, \"sizeBytes\": {")
        val configured = HtmlSourcePackage.parse(manifest)
        fun book(seed: String?, date: String = "17 May 2026"): CatalogBook {
            val card = """<div class="post" ${seed?.let { "data-seeders=\"$it\"" }.orEmpty()}><div class="postTitle"><h2><a href="/abss/test/">Title - Author</a></h2></div><p style="text-align:center">Posted: $date<br>Format: MP3</p></div>"""
            return HtmlContentParser.parseSearch(configured, HtmlContentParser.parseDocument(card, base), base).single()
        }
        assertEquals(0, book("0").seeders)
        assertEquals(12, book("12").seeders)
        listOf(null, "", "-1", "1.5", "unknown", "2147483648").forEach { assertNull(book(it).seeders) }
        assertNull(book(null, "31 Feb 2026").uploadDate)
        assertNull(book(null, "unknown").uploadDate)
        assertNull(book(null).releaseDate)
    }

    @Test fun notFoundIsAnEmptyListingButAForeignPageIsSourceChanged(): Unit = runBlocking {
        assertTrue(source().search("zzq").isEmpty())
        val s = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html("<html><body>Just a moment...</body></html>") })
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { s.search("x") } }
    }

    @Test fun searchPageDemandingLoginIsAuthRequired() {
        val s = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(AbbFixtures.LOGIN) })
        assertThrows(SourceException.AuthRequired::class.java) { runBlocking { s.search("x") } }
    }

    @Test fun queryIsValidatedLikeEveryOtherSource() {
        assertThrows(SourceException.InvalidQuery::class.java) { runBlocking { source().search("   ") } }
        assertThrows(SourceException.InvalidQuery::class.java) { runBlocking { source().search("a".repeat(500)) } }
        assertTrue(site.site.requests.isEmpty())
    }

    @Test fun coverFromAnyPublicHttpsHostIsKeptButUnsafeOnesAreDropped() = runBlocking {
        val page = AbbFixtures.SEARCH
            .replace("https://i.imgur.com/prNjLr5.png", "http://i.imgur.com/prNjLr5.png") // plain http
            .replace("https://i.ibb.co/gZZv3PX5/HARRY-POTTER-1-7-all-Simplified-Chinese.jpg", "https://u:p@i.ibb.co/x.jpg")
        val books = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(page) }).search("harry")
        assertNull(books[0].coverUrl)
        assertNull(books[1].coverUrl)
        assertEquals("https://files.catbox.moe/lm3wtn.jpg", books[2].coverUrl)
    }

    @Test fun cardsWithForeignOrMalformedLinksAreSkipped() = runBlocking {
        val page = AbbFixtures.SEARCH.replace("/abss/complbete-harry-potter-fullcast-opus-51ch-surround-encode-jk-rowling/\" rel", "https://evil.example/abss/x/\" rel")
        assertEquals(2, HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(page) }).search("harry").size)
    }

    // ---- resolve ----

    @Test fun resolveBuildsTorrentPlanFromInfoHashAndTrackerRows() = runBlocking {
        val s = source()
        val book = s.search("harry")[2]
        val plan = s.resolve(book) as AcquisitionPlan.Ready
        val t = plan.items.single() as TransferItem.Torrent
        assertEquals("audiobookbay", t.sourceId)
        assertEquals("9cd778a0c2bfd6973d17d054352964a5a67400dc", t.infoHash)
        val magnet = t.magnetUri!!
        assertEquals("9cd778a0c2bfd6973d17d054352964a5a67400dc", AcquisitionPlanner.magnetInfoHash(magnet))
        assertTrue(magnet.contains("tr=http%3A%2F%2Ftracker2.dler.org%3A80%2Fannounce"))
        assertTrue(magnet.contains("tr=udp%3A%2F%2Fexodus.desync.com%3A6969%2Fannounce"))
        assertEquals(4, "tr=".toRegex().findAll(magnet).count()) // Announce URL row duplicate collapses
        assertFalse(magnet.contains("dload") || magnet.contains("dedl4") || magnet.contains("hi-3dl") || magnet.contains("dodl3"))
        assertNull(t.torrentUrl)
        assertEquals("audiobookbay:${book.id}", plan.locator)
        assertEquals("https://audiobookbay.lu${book.id}", site.site.requests.last().url.toString())
    }

    @Test fun resolveFindsHashAfterHundredsOfTrackerAndFileRows() = runBlocking {
        // ABB's Automatic Noodle page has 418 trackers before its info hash.
        val rows = (1..418).joinToString("") {
            "<tr><td>Tracker:</td><td>udp://tracker$it.example:6969/announce</td></tr>"
        } + (1..240).joinToString("") {
            "<tr><td colspan='2'>Chapter $it.mp3</td></tr>"
        }
        val page = AbbFixtures.DETAIL.replace("<table border='1' border-color='#dfdfdf' style='margin:0;'>",
                "<table border='1' border-color='#dfdfdf' style='margin:0;'>$rows")
        val book = CatalogBook("audiobookbay", "/abss/automatic-noodle-annalee-newitz-2/", "Automatic Noodle", "Annalee Newitz")
        fun resolve(content: String) = runBlocking {
            HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(content) }).resolve(book)
        }
        val transfer = ((resolve(page) as AcquisitionPlan.Ready).items.single() as TransferItem.Torrent)
        assertEquals("9cd778a0c2bfd6973d17d054352964a5a67400dc", transfer.infoHash)
        assertEquals(pkg.detail!!.maxTrackers, "tr=".toRegex().findAll(transfer.magnetUri!!).count())
        assertTrue(transfer.magnetUri!!.contains("tracker1.example"))
        assertFalse(transfer.magnetUri!!.contains("tracker418.example"))
        val conflict = page.replace("<table border='1'", "<a href='magnet:?xt=urn:btih:0000000000000000000000000000000000000000'>m</a><table border='1'")
        assertTrue(resolve(conflict) is AcquisitionPlan.Unavailable)
    }

    @Test fun resolveWithoutHashSuggestsSigningInOnlyWhenSignedOut() = runBlocking {
        val noHash = AbbFixtures.DETAIL.replace("9cd778a0c2bfd6973d17d054352964a5a67400dc", "not-a-hash")
        val book = CatalogBook("audiobookbay", "/abss/x-y/", "t", "a")
        val out = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(noHash) }).resolve(book) as AcquisitionPlan.Unavailable
        assertTrue(out.reason.contains("no torrent info hash") && out.reason.contains("Signing in"))
        assertFalse(out.retryable)
    }

    @Test fun explicitMagnetOnPageWinsButMustAgreeWithTable() = runBlocking {
        val m = "magnet:?xt=urn:btih:9cd778a0c2bfd6973d17d054352964a5a67400dc&dn=x"
        val book = CatalogBook("audiobookbay", "/abss/x-y/", "t", "a")
        fun plan(a: String) = runBlocking {
            HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(AbbFixtures.DETAIL.replace("<table border='1'", "<a href=\"$a\">m</a><table border='1'")) }).resolve(book)
        }
        val ok = plan(m) as AcquisitionPlan.Ready
        assertEquals(m, (ok.items.single() as TransferItem.Torrent).magnetUri)
        val conflict = plan("magnet:?xt=urn:btih:0000000000000000000000000000000000000000")
        assertTrue(conflict is AcquisitionPlan.Unavailable)
        // A non-magnet link in the magnet slot is not a torrent reference.
        assertTrue(plan("https://evil.example/x.torrent") is AcquisitionPlan.Ready) // ignored; table hash still builds the magnet
    }

    @Test fun adLinksAreNeverUsedAsAudio() {
        val detail = HtmlContentParser.parseDetail(pkg, HtmlContentParser.parseDocument(AbbFixtures.DETAIL, base))!!
        assertEquals("Harry Potter, Complete Series, Chapterized (Full-Cast Edition) - J.K. Rowling", detail.title)
        val hrefs = listOf("/dload-now", "/dodl3-no", "/downld0", "/dedl4-now", "/hi-3dl")
        assertTrue(hrefs.none { detail.magnet!!.contains(it) })
    }

    @Test fun resolveRejectsForeignOrMalformedBooksWithoutAnyRequest() = runBlocking {
        val s = source()
        assertTrue(s.resolve(CatalogBook("audiobookbay", "https://evil.example/abss/x/", "t", "a")) is AcquisitionPlan.Unavailable)
        assertTrue(s.resolve(CatalogBook("audiobookbay", "/abss/a/../b/", "t", "a")) is AcquisitionPlan.Unavailable)
        assertTrue(s.resolve(CatalogBook("other", "/abss/x/", "t", "a")) is AcquisitionPlan.Unavailable)
        assertTrue(site.site.requests.isEmpty())
    }

    @Test fun unrecognizedDetailPageIsSourceChangedAndLoginPageIsAuthRequired() {
        val book = CatalogBook("audiobookbay", "/abss/x-y/", "t", "a")
        val odd = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html("<html>nothing</html>") })
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { odd.resolve(book) } }
        val login = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { html(AbbFixtures.LOGIN) })
        assertThrows(SourceException.AuthRequired::class.java) { runBlocking { login.resolve(book) } }
    }

    @Test fun trackersAreSchemeAndLengthValidated() {
        val tampered = AbbFixtures.DETAIL
            .replace("udp://exodus.desync.com:6969/announce", "javascript://x/announce")
            .replace("http://bt.okmp3.ru:2710/announce", "http://bad host/announce")
        val detail = HtmlContentParser.parseDetail(pkg, HtmlContentParser.parseDocument(tampered, base))!!
        assertFalse(detail.magnet!!.contains("javascript"))
        assertFalse(detail.magnet!!.contains("bad"))
        assertTrue(detail.magnet!!.contains("tracker.bt4g.com"))
    }

    // ---- sign-in, session, redirects ----

    @Test fun loginSucceedsOnlyWhenSessionIsVerifiedAndKeepsLegacyStorageShape() = runBlocking {
        val s = source()
        s.login("bob", "hunter2")
        assertTrue(s.isAuthenticated())
        val stored = secrets.map["audiobookbay.session"]!!
        assertTrue(stored.contains("abbsess") && stored.contains("\"verified\":true") && stored.contains("\"n\":") && stored.contains("\"v\":") && stored.contains("\"e\":"))
        assertFalse(stored.contains("hunter2"))
        s.search("harry")
        assertTrue(site.site.requests.last().headers["Cookie"]!!.contains("abbsess=good"))
        // The very request that carried credentials went to the login form action, once, as a form POST.
        val posts = site.site.requests.filter { it.isPost }
        assertEquals(1, posts.size)
        assertEquals("https://audiobookbay.lu/member/login.php", posts[0].url.toString())
        assertEquals(listOf("username" to "bob", "password" to "hunter2"), posts[0].form)
    }

    @Test fun loginReusesPriorCookieFromLoginPageAndSendsHiddenFieldsAndImageCoordinates() = runBlocking {
        site.loginPage = AbbFixtures.LOGIN
            .replace("<table>\n            <tr>", "<input type=\"hidden\" name=\"nonce\" value=\"abc\"><table>\n            <tr>")
            .replace("<input class=\"login-button\" type=\"image\" style=\"width:85px;\" src=\"/images/login.png\" />", "<input class=\"login-button\" type=\"image\" name=\"go\" src=\"/images/login.png\" />")
        source().login("bob", "hunter2")
        val post = site.site.requests.single { it.isPost }
        assertEquals(listOf("nonce" to "abc", "username" to "bob", "password" to "hunter2", "go.x" to "1", "go.y" to "1"), post.form)
        assertTrue(post.headers["Cookie"]!!.contains("PHPSESSID=anon1"))
    }

    @Test fun wrongPasswordIsAnActionableFailureNotSuccess() {
        val s = source()
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { s.login("bob", "nope") } }
        assertEquals(HtmlLoginException.Reason.INVALID_CREDENTIALS, e.reason)
        assertTrue(e.message!!.contains("username or password"))
        assertFalse(e.message!!.contains("nope"))
        assertFalse(s.isAuthenticated())
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun postAcceptedButUnverifiedSessionIsNotSuccess() {
        // The server sets a cookie and redirects, but the protected page still bounces to the login page via <meta refresh>.
        val s = HtmlCatalogSource(pkg, secrets, FakeSite { r ->
            when {
                r.url.encodedPath == "/member/login.php" && !r.isPost -> html(AbbFixtures.LOGIN)
                r.isPost -> redirect("https://audiobookbay.lu/", 302, "abbsess=bogus; path=/")
                r.url.encodedPath.startsWith("/member/users") -> html(AbbFixtures.META_REFRESH_ANON)
                else -> html(AbbFixtures.HOME_ANON)
            }
        })
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { s.login("bob", "hunter2") } }
        assertEquals(HtmlLoginException.Reason.NOT_VERIFIED, e.reason)
        assertTrue(e.diagnostics!!.contains("metaRefresh=yes loginRedirect=yes"))
        assertTrue(e.message!!.contains("/member/users/"))
        assertFalse(e.message!!.contains("bogus") || e.message!!.contains("hunter2"))
        assertEquals(e.diagnostics, s.lastVerificationSummary)
        assertFalse(s.isAuthenticated())
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun httpRedirectToLoginPageIsAnonymousAndSummaryDropsTheQuery() {
        val s = HtmlCatalogSource(pkg, secrets, FakeSite { r ->
            when {
                r.url.encodedPath == "/member/login.php" && !r.isPost && r.url.encodedQuery == null -> html(AbbFixtures.LOGIN)
                r.isPost -> redirect("https://audiobookbay.lu/", 302, "abbsess=x; path=/")
                r.url.encodedPath.startsWith("/member/users") -> redirect("/member/login.php?r=")
                r.url.encodedPath == "/member/login.php" -> html(AbbFixtures.LOGIN)
                else -> html(AbbFixtures.HOME_ANON)
            }
        })
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { s.login("bob", "hunter2") } }
        assertEquals(HtmlLoginException.Reason.NOT_VERIFIED, e.reason)
        assertTrue(e.diagnostics!!.contains("at /member/login.php"))
        assertFalse(e.diagnostics!!.contains("r="))
    }

    @Test fun signedInPublicHeaderStillSayingLoginDoesNotClearTheSession() = runBlocking {
        val s = source()
        s.login("bob", "hunter2")
        assertEquals(3, s.search("harry").size) // the public search page carries the static "Login" header
        assertTrue(s.isAuthenticated())
        assertTrue(s.lastVerificationSummary!!.startsWith("protected page authenticated"))
    }

    @Test fun loginIsVerifiedByAnIndependentProtectedRequestAfterThePost() = runBlocking {
        source().login("bob", "hunter2")
        val reqs = site.site.requests
        val post = reqs.indexOfLast { it.isPost }
        val check = reqs.indexOfLast { it.url.encodedPath.startsWith("/member/users") }
        assertTrue(post in 0 until check)
    }

    @Test fun captchaStopsBeforeAnyCredentialsAreSent() {
        site.loginPage = AbbFixtures.LOGIN.replace("<table>\n            <tr>", "<div class=\"g-recaptcha\"></div><table>\n            <tr>")
        val s = source()
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { s.login("bob", "hunter2") } }
        assertEquals(HtmlLoginException.Reason.CHALLENGE_REQUIRED, e.reason)
        assertTrue(site.site.requests.none { it.isPost })
        assertFalse(s.isAuthenticated())
    }

    @Test fun captchaAfterPostIsReportedAsChallenge() {
        site.challengeOnPost = true
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { source().login("bob", "hunter2") } }
        assertEquals(HtmlLoginException.Reason.CHALLENGE_REQUIRED, e.reason)
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun foreignOrCanonicalNonCookieFormActionNeverReceivesCredentials() {
        for (action in listOf("https://evil.example/steal", "https://www.audiobookbay.lu/member/login.php", "http://audiobookbay.lu/member/login.php")) {
            val a = AbbSite()
            a.loginPage = AbbFixtures.LOGIN.replace("action=\"https://audiobookbay.lu/member/login.php\"", "action=\"$action\"")
            val e = assertThrows(HtmlLoginException::class.java) { runBlocking { HtmlCatalogSource(pkg, HtmlMemorySecrets(), a.site).login("bob", "hunter2") } }
            assertEquals(action, HtmlLoginException.Reason.FORM_CHANGED, e.reason)
            assertTrue(action, a.site.requests.none { it.isPost })
            assertTrue(action, a.site.to("evil.example").isEmpty())
        }
    }

    @Test fun loginPageWithoutAPasswordFormIsFormChanged() {
        site.loginPage = AbbFixtures.HOME_ANON
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { source().login("bob", "hunter2") } }
        assertEquals(HtmlLoginException.Reason.FORM_CHANGED, e.reason)
    }

    @Test fun crossOriginRedirectIsRefusedBeforeARequestAndCookiesNeverLeave() {
        secrets.map["audiobookbay.session"] = """{"verified":true,"cookies":[{"n":"abbsess","v":"good","e":${Long.MAX_VALUE}}]}"""
        val foreign = mutableListOf<HtmlRequest>()
        val s = HtmlCatalogSource(pkg, secrets, FakeSite { r ->
            when {
                r.url.host == "evil.example" -> { foreign += r; html("x") }
                r.url.encodedPath.startsWith("/member/users") -> html(AbbFixtures.DASHBOARD_SIGNED_IN)
                else -> redirect("https://evil.example/loot")
            }
        })
        assertThrows(SourceException.SourceChanged::class.java) { runBlocking { s.search("harry") } }
        assertTrue(foreign.isEmpty())
    }

    @Test fun postRedirectWith307ToAnotherHostDoesNotForwardCredentials() {
        val seenForeign = mutableListOf<HtmlRequest>()
        val s = HtmlCatalogSource(pkg, secrets, FakeSite { r ->
            when {
                r.url.host != "audiobookbay.lu" -> { seenForeign += r; html("x") }
                r.url.encodedPath == "/member/login.php" && !r.isPost -> html(AbbFixtures.LOGIN)
                r.isPost -> redirect("https://www.audiobookbay.lu/member/login.php", 307) // declared domain, but not the origin the form was posted to
                else -> html(AbbFixtures.HOME_ANON)
            }
        })
        val e = assertThrows(SourceException::class.java) { runBlocking { s.login("bob", "hunter2") } }
        assertTrue(e is SourceException.SourceChanged)
        assertTrue(seenForeign.isEmpty())
        assertFalse(e.message!!.contains("hunter2"))
        assertTrue(secrets.map.isEmpty())
        assertFalse(s.isAuthenticated())
    }

    @Test fun postRedirectWith302BecomesABodyLessGet() = runBlocking {
        source().login("bob", "hunter2")
        val afterPost = site.site.requests.dropWhile { !it.isPost }.drop(1)
        assertTrue(afterPost.isNotEmpty() && afterPost.none { it.isPost })
    }

    @Test fun canonicalWwwRedirectIsFollowedWithoutSendingOrStoringCookies() = runBlocking {
        // A www request redirects to the apex: the hop is allowed (declared domain) but only the apex is a cookie host.
        secrets.map["audiobookbay.session"] = """{"verified":true,"cookies":[{"n":"abbsess","v":"good","e":${Long.MAX_VALUE}}]}"""
        val fake = FakeSite { r ->
            if (r.url.host == "www.audiobookbay.lu") redirect("https://audiobookbay.lu/abss/a/", 301, "PHPSESSID=wwwonly; path=/") else html("ok")
        }
        val session = HtmlSession(pkg.hosts, setOf("audiobookbay.lu"), "audiobookbay.session", secrets, fake)
        val page = session.get("https://www.audiobookbay.lu/start".toHttpUrl())
        assertEquals("https://audiobookbay.lu/abss/a/", page.url.toString())
        assertNull(fake.requests[0].headers["Cookie"])
        assertTrue(fake.requests[1].headers["Cookie"]!!.contains("abbsess=good"))
        session.commitVerified()
        assertFalse(secrets.map["audiobookbay.session"]!!.contains("wwwonly"))
    }

    @Test fun legacyCompiledSourceSessionSurvivesAndIsReverifiedBeforeUse() = runBlocking {
        // Exact blob shape written by the compiled AbbSession (org.json): verified flag + cookies {n,v,e}.
        secrets.map["audiobookbay.session"] = """{"verified":true,"cookies":[{"n":"abbsess","v":"good","e":9223372036854775807},{"n":"PHPSESSID","v":"p1","e":9223372036854775807}]}"""
        val s = source()
        assertTrue(s.isAuthenticated())
        s.search("harry")
        val check = site.site.requests.first { it.url.encodedPath.startsWith("/member/users") }
        assertTrue(check.headers["Cookie"]!!.contains("abbsess=good"))
        assertTrue(s.isAuthenticated())
        // Rolling back to the compiled source must still read what this runtime wrote.
        s.login("bob", "hunter2")
        val blob = Json.parseToJsonElement(secrets.map["audiobookbay.session"]!!) as JsonObject
        assertEquals("true", blob["verified"].toString())
        assertTrue((blob["cookies"] as JsonArray).all { c -> (c as JsonObject).keys == setOf("n", "v", "e") })
    }

    @Test fun staleStoredSessionIsDroppedOnlyWhenProtectedPageSaysAnonymous() = runBlocking {
        secrets.map["audiobookbay.session"] = """{"verified":true,"cookies":[{"n":"abbsess","v":"stale","e":${Long.MAX_VALUE}}]}"""
        val s = source()
        s.search("harry") // protected page answers meta-refresh: anonymous
        assertFalse(s.isAuthenticated())
        assertNull(secrets.map["audiobookbay.session"])
    }

    @Test fun inconclusiveProtectedPageNeverSignsTheUserOutAndChecksAreRateLimited() = runBlocking {
        source().login("bob", "hunter2")
        site.dashboardOverride = "<html><body>maintenance</body></html>"
        val again = source()
        again.search("harry")
        assertTrue(again.isAuthenticated()) // unknown is not proof of logout
        assertTrue(again.lastVerificationSummary!!.startsWith("protected page unknown"))
        val before = site.site.requests.count { it.url.encodedPath.startsWith("/member/users") }
        again.search("harry")
        assertEquals(before, site.site.requests.count { it.url.encodedPath.startsWith("/member/users") })
        now += 6 * 60 * 1000
        again.search("harry")
        assertEquals(before + 1, site.site.requests.count { it.url.encodedPath.startsWith("/member/users") })
    }

    @Test fun corruptStoredSessionIsIgnoredAndDeleted() {
        secrets.map["audiobookbay.session"] = "{not json"
        assertFalse(source().isAuthenticated())
        assertNull(secrets.map["audiobookbay.session"])
    }

    @Test fun logoutClearsLocalAndRemoteBestEffort() = runBlocking {
        val s = source()
        s.login("bob", "hunter2")
        s.logout()
        assertFalse(s.isAuthenticated())
        assertTrue(secrets.map.isEmpty())
        assertTrue(site.site.requests.any { it.url.encodedPath == "/member/logout.php" })
        assertFalse(source().isAuthenticated())
    }

    @Test fun logoutSucceedsLocallyWhenOffline() = runBlocking {
        source().login("bob", "hunter2")
        val offline = HtmlCatalogSource(pkg, secrets, FakeSite { throw SourceException.Network(java.io.IOException("down")) })
        offline.logout()
        assertFalse(offline.isAuthenticated())
        assertTrue(secrets.map.isEmpty())
    }

    @Test fun blankCredentialsAreRejectedLocally() {
        val e = assertThrows(HtmlLoginException::class.java) { runBlocking { source().login(" ", "") } }
        assertEquals(HtmlLoginException.Reason.INVALID_INPUT, e.reason)
        assertTrue(site.site.requests.isEmpty())
    }

    @Test fun signedInDashboardWithoutLogoutLinkIsStillVerifiedFromMemberEvidence() = runBlocking {
        site.dashboardOverride = AbbFixtures.DASHBOARD_NO_LOGOUT
        val s = source()
        s.login("bob", "hunter2")
        assertTrue(s.isAuthenticated())
    }

    @Test fun statusCodesMapToSourceErrors() {
        val limited = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { HtmlResponse(429, retryAfterSeconds = 30) })
        assertEquals(30, assertThrows(SourceException.RateLimited::class.java) { runBlocking { limited.search("x") } }.retryAfterSeconds)
        val forbidden = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { HtmlResponse(403) })
        assertThrows(SourceException.AuthRequired::class.java) { runBlocking { forbidden.search("x") } }
        val broken = HtmlCatalogSource(pkg, HtmlMemorySecrets(), FakeSite { HtmlResponse(503) })
        assertEquals(503, assertThrows(SourceException.BadStatus::class.java) { runBlocking { broken.search("x") } }.httpStatus)
    }

    @Test fun requestToStringNeverShowsFormOrCookies() = runBlocking {
        source().login("bob", "hunter2")
        val text = site.site.requests.joinToString { it.toString() }
        assertFalse(text.contains("hunter2") || text.contains("abbsess") || text.contains("PHPSESSID"))
    }
    @Test fun privilegedPagesNeverExportExternalCoverUrls() {
        val doc = HtmlContentParser.parseDocument(AbbFixtures.SEARCH, base)
        assertTrue(HtmlContentParser.parseSearch(pkg, doc, base, privileged = true).all { it.coverUrl == null })
        assertEquals("https://files.catbox.moe/lm3wtn.jpg", HtmlContentParser.parseSearch(pkg, doc, base, privileged = false)[2].coverUrl)
    }
}
