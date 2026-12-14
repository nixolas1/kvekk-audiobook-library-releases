package app.mybooks.sources.libby

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class LibbyProtocolTest {
    @Test fun chapterCountAndDecodedTitlesAreBoundedBeforeStaging() {
        val book = JSONObject("""{"spine":[{"path":"one.mp3","-odread-original-path":"one.mp3","audio-duration":6000,"-odread-spine-position":0}]}""")
        val limit = app.mybooks.playback.ChapterBuilder.MAX_CHAPTERS_PER_FILE
        val toc = org.json.JSONArray()
        for (index in 0..limit) {
            val title = if (index == 0) "  A&#10;B  " + "界".repeat(500) else "Chapter $index"
            toc.put(JSONObject().put("title", title).put("path", "one.mp3#$index"))
        }
        book.put("nav", JSONObject().put("toc", toc))
        val plan = LibbyProtocol.audio(book, "https://dewey-fixture.listen.libbyapp.com/".toHttpUrl())
        assertEquals(limit, plan.chapters.size)
        assertEquals("A B " + "界".repeat(196), plan.chapters.first().title)
    }

    @Test fun dueDateStaysWithExactCardAndMalformedDateIsOmitted() {
        val loans = LibbyProtocol.loans(JSONObject("""{"cards":[{"cardId":"a","library":{"name":"Deichman","preferredKey":"deichman"}},{"cardId":"b","library":{"name":"Other"}}],"loans":[
            {"id":"42","cardId":"a","title":"Fixture","type":"audiobook","expireDate":"2026-11-12T12:00:00Z"},
            {"id":"42","cardId":"b","title":"Fixture","type":"audiobook","expireDate":"invalid"}
        ]}"""))
        assertEquals(java.time.Instant.parse("2026-11-12T12:00:00Z").toEpochMilli(), loans[0].dueAtEpochMs)
        assertEquals("Deichman", loans[0].libraryName)
        assertNull(loans[1].dueAtEpochMs)
        assertEquals("Other", loans[1].libraryName)
    }

    @Test fun realSyncCardAdvantageKeyAndNestedWebsiteStayWithExactLoan() {
        val loans = LibbyProtocol.loans(JSONObject("""{"cards":[
            {"cardId":"a","advantageKey":"bergen","library":{"name":"Bergen fixture","websiteId":9}},
            {"cardId":"b","advantageKey":"deichman","library":{"name":"Deichman fixture","websiteId":10}}
        ],"loans":[
            {"id":"42","cardId":"a","title":"Same title","type":"audiobook"},
            {"id":"42","cardId":"b","title":"Same title","type":"audiobook"},
            {"id":"42","cardId":"missing","title":"Same title","type":"audiobook"}
        ]}"""))
        assertEquals("bergen", loans[0].libraryKey)
        assertEquals("9", loans[0].websiteId)
        assertEquals("Bergen fixture", loans[0].libraryName)
        assertEquals("deichman", loans[1].libraryKey)
        assertEquals("10", loans[1].websiteId)
        assertNull(loans[2].libraryKey)
        assertNull(loans[2].websiteId)
    }

    @Test fun syncedEditionUuidIsOptionalNormalizedAndNeverSharedAcrossLoans() {
        val loans = LibbyProtocol.loans(JSONObject("""{"loans":[
            {"id":"42","cardId":"a","title":"Same title","type":"audiobook","reserveId":"ABCDEF12-3456-4789-ABCD-0123456789EF"},
            {"id":"42","cardId":"b","title":"Same title","type":"audiobook","reserveId":"12345678-ABCD-4ABC-8ABC-123456789ABC"},
            {"id":"43","cardId":"a","title":"No edition","type":"audiobook"},
            {"id":"44","cardId":"a","title":"Invalid edition","type":"audiobook","reserveId":"1-2-3-4-5"}
        ]}"""))
        assertEquals("abcdef12-3456-4789-abcd-0123456789ef", loans[0].reserveId)
        assertEquals("12345678-abcd-4abc-8abc-123456789abc", loans[1].reserveId)
        assertNull(loans[2].reserveId)
        assertNull(loans[3].reserveId)
        assertNull(normalizeLibbyReserveId("https://example.test/abcdef12-3456-4789-abcd-0123456789ef"))
    }

    @Test fun syncKeepsAudiobooksAndCardScopedIdentity() {
        val loans = LibbyProtocol.loans(JSONObject("""{"loans":[
          {"id":"42","cardId":"a","title":"Fixture","firstCreatorName":"Author","type":{"id":"audiobook"},"covers":{"small":{"href":"https://example.com/s","width":50},"large":{"href":"https://example.com/l","width":500}}},
          {"id":"42","cardId":"b","title":"Fixture","type":{"id":"audiobook"}},
          {"id":"1","cardId":"a","title":"Ebook","type":{"id":"ebook"}}
        ]}"""))
        assertEquals(2, loans.size)
        assertEquals(listOf("a", "b"), loans.map { it.cardId })
        assertEquals("https://example.com/l", loans.first().cover)
    }

    @Test fun spineOrderControlsFilesAndChapterOffsets() {
        val plan = LibbyProtocol.audio(JSONObject("""{
          "spine":[
            {"path":"two.mp3","-odread-original-path":"two.mp3","audio-duration":20.0,"-odread-spine-position":1,"-odread-file-bytes":20},
            {"path":"one.mp3","-odread-original-path":"one.mp3","audio-duration":10.5,"-odread-spine-position":0,"-odread-file-bytes":10}],
          "-odread-cmpt-params":["x=first","x=second"],
          "nav":{"toc":[{"title":"First","path":"one.mp3#0"},{"title":"Second","path":"two.mp3#1.25"}]}
        }"""), "https://dewey-fixture.listen.libbyapp.com/".toHttpUrl())
        assertEquals("one.mp3", plan.parts.first().url.pathSegments.last())
        assertEquals("second", plan.parts.last().url.queryParameter("x"))
        assertEquals(11750L, plan.chapters.last().startMs)
    }

    @Test fun chapterLabelsDecodeEntitiesOnceWithoutParsingHtml() {
        val encoded = listOf("Don&apos;t Trust Fish", "Fish &amp; Friends", "Don&#39;t &#x1F41F;", "Normal — chapter", "<Fish> &lt;Chips&gt;", "&amp;apos;")
        val expected = listOf("Don't Trust Fish", "Fish & Friends", "Don't 🐟", "Normal — chapter", "<Fish> <Chips>", "&apos;")
        val toc = org.json.JSONArray().apply {
            encoded.forEachIndexed { index, label ->
                put(JSONObject().put("title", label).put("path", "one.mp3#$index"))
            }
        }
        val book = JSONObject("""{"spine":[{"path":"one.mp3","-odread-original-path":"one.mp3","audio-duration":10,"-odread-spine-position":0}]}""")
            .put("nav", JSONObject().put("toc", toc))
        val plan = LibbyProtocol.audio(book, "https://dewey-fixture.listen.libbyapp.com/".toHttpUrl())
        assertEquals(expected, plan.chapters.map { it.title })
        assertEquals(listOf(0L, 1000L, 2000L, 3000L, 4000L, 5000L), plan.chapters.map { it.startMs })
    }

    @Test fun chapterPathsPreserveLiteralPlusAndDirectories() {
        val plan = LibbyProtocol.audio(JSONObject("""{"spine":[{"path":"dir/a+b.mp3","-odread-original-path":"dir/a+b.mp3","audio-duration":10,"-odread-spine-position":0}],"nav":{"toc":[{"title":"Chapter","path":"dir/a%2Bb.mp3#2"}]}}"""), "https://dewey-fixture.listen.libbyapp.com/".toHttpUrl())
        assertEquals(2000L, plan.chapters.single().startMs)
        assertNull(plan.parts.single().url.query)
    }

    @Test fun delimiterInsideObfuscatedStringDoesNotTerminateArrayOrLeakParserErrors() {
        try {
            LibbyProtocol.decodePlayer("window.eData = [\"];\",\"ignored\"]; alert('never execute');", "000")
            fail("Invalid encoded payload must fail safely")
        } catch (error: java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("metadata changed"))
        }
    }

    @Test fun embeddedOpenbookDecoderDoesNotExecuteScript() {
        val payload = Base64.getEncoder().encodeToString("""{"b":{"spine":[]}}""".toByteArray())
        // All-zero key leaves the base64 fixture unchanged.
        val html = "window.eData = [\"$payload\"]; alert('must never execute');"
        assertEquals(0, LibbyProtocol.decodePlayer(html, "000").getJSONArray("spine").length())
    }

    @Test(expected = java.io.IOException::class) fun rejectsAudioOnUnrelatedHost() {
        LibbyProtocol.audio(JSONObject("""{"spine":[{"path":"https://untrusted.example/audio.mp3","-odread-original-path":"audio.mp3","audio-duration":1,"-odread-spine-position":0}]}"""), "https://dewey-fixture.listen.libbyapp.com/".toHttpUrl())
    }

    @Test fun parsesMultiCardMetadataPrecedenceLimitsAndExpiration() {
        val sync = JSONObject("""{"cards":[
            {"cardId":"card-1001","cardName":"My Oslo Card","library":{"baseKey":"deichman","preferredKey":"oslo","name":"Deichman","websiteId":12},"counts":{"loan":2,"hold":1},"limits":{"loan":10,"hold":5},"isSuspended":false,"isVisitingCard":false},
            {"cardId":"card-2002","cardName":"","advantageKey":"nypl-adv","library":{"baseKey":"nypl","preferredKey":"nypl-pref","name":"NYPL"},"websiteId":"77","counts":{"loan":3},"expireTime":"2020-01-01T00:00:00Z","isVisitingCard":true},
            {"cardId":"card-3003","library":{"preferredKey":"bergen","name":"Bergen"},"expireTime":null,"isExpired":false,"isSuspended":true},
            {"cardId":"card-4004","library":{"preferredKey":"valid"},"expireTime":"2099-01-01T00:00:00Z"}
        ]}""")

        val cards = LibbyProtocol.cards(sync, accountId = "chip-abc")
        assertEquals(4, cards.size)

        val first = cards[0]
        assertEquals("card-1001", first.cardId)
        assertEquals("My Oslo Card", first.cardName)
        assertEquals("My Oslo Card", first.displayName)
        assertEquals("deichman", first.libraryKey)
        assertEquals("Deichman", first.libraryName)
        assertEquals("12", first.websiteId)
        assertEquals("chip-abc", first.accountId)
        assertEquals(2, first.loanCount)
        assertEquals(10, first.loanLimit)
        assertEquals(1, first.holdCount)
        assertEquals(5, first.holdLimit)
        assertFalse(first.isExpired)
        assertFalse(first.isSuspended)
        assertFalse(first.isVisiting)

        val second = cards[1]
        assertEquals("Card …2002", second.displayName)
        assertEquals("nypl-adv", second.libraryKey)
        assertEquals("77", second.websiteId)
        assertEquals(3, second.loanCount)
        assertNull(second.loanLimit)
        assertEquals(0, second.holdCount)
        assertNull(second.holdLimit)
        assertTrue(second.isExpired)
        assertTrue(second.isVisiting)

        val third = cards[2]
        assertEquals("bergen", third.libraryKey)
        assertFalse(third.isExpired)
        assertTrue(third.isSuspended)

        val fourth = cards[3]
        assertFalse(fourth.isExpired)
        assertEquals(LibbyCard.DEFAULT_ACCOUNT_ID, LibbyProtocol.cards(sync).first().accountId)
    }

    @Test fun loansPopulateCardNameAccountIdAndBaseKeyFromMatchedCard() {
        val sync = JSONObject("""{"cards":[
            {"cardId":"c1","cardName":"Personal Card","library":{"baseKey":"deichman","name":"Deichman"}},
            {"cardId":"c2","library":{"preferredKey":"nypl","name":"NYPL"}}
        ],"loans":[
            {"id":"11","cardId":"c1","title":"Book 1","type":"audiobook"},
            {"id":"22","cardId":"c2","title":"Book 2","type":"audiobook"}
        ]}""")

        val withAccount = LibbyProtocol.loans(sync, accountId = "chip-1")
        assertEquals("deichman", withAccount[0].libraryKey)
        assertEquals("Personal Card", withAccount[0].cardName)
        assertEquals("chip-1", withAccount[0].accountId)
        assertNull(withAccount[1].cardName)
        assertEquals("chip-1", withAccount[1].accountId)

        val withoutAccount = LibbyProtocol.loans(sync)
        assertEquals("Personal Card", withoutAccount[0].cardName)
        assertNull(withoutAccount[0].accountId)
        assertNull(withoutAccount[1].accountId)

        assertTrue(LibbyProtocol.loans(JSONObject("""{"cards":[{"cardId":"c1"}]}""")).isEmpty())
    }

    @Test fun holdsAttributeCardLibraryAndKeepWaitListPosition() {
        val sync = JSONObject("""{"cards":[
            {"cardId":"c1","cardName":"Personal Card","advantageKey":"deichman","library":{"name":"Deichman"}},
            {"cardId":"c2","library":{"baseKey":"nypl","name":"NYPL"}}
        ],"holds":[
            {"id":"11","cardId":"c1","title":"Held Book","holdListPosition":4,"holdsCount":9,"type":{"id":"audiobook"}},
            {"id":"22","cardId":"c2","title":"Other Hold","type":"audiobook"},
            {"title":"No card"},
            {"id":"33","cardId":"unknown","title":"Unknown card"}
        ]}""")
        val holds = LibbyProtocol.holds(sync)
        assertEquals(3, holds.size)
        assertEquals(LibbyHold("c1", "11", "Held Book", 4, "deichman", "Personal Card", setOf("deichman")), holds[0])
        assertEquals(LibbyHold("c2", "22", "Other Hold", null, "nypl", null, setOf("nypl")), holds[1])
        // A hold whose card is absent from this sync is kept for cardId matching; nothing is invented for it.
        assertEquals(LibbyHold("unknown", "33", "Unknown card", null, null, null), holds[2])
        assertTrue(LibbyProtocol.holds(JSONObject("""{"cards":[]}""")).isEmpty())
    }

    @Test fun cardAliasesAreCarriedOnlyToItsOwnLoansAndHolds() {
        val sync = JSONObject(javaClass.getResource("/fixtures/libby/sync-card-shape.json")!!.readText())
        val aliases = setOf("fixturelibrary", "fixturelib-main")
        assertEquals(aliases, LibbyProtocol.cards(sync).single().libraryKeys)
        assertEquals(aliases, LibbyProtocol.loans(sync).single().libraryKeys)
        assertEquals(aliases, LibbyProtocol.holds(sync).single().libraryKeys)
        sync.getJSONArray("holds").getJSONObject(0).put("cardId", "unrelated-card")
        assertTrue(LibbyProtocol.holds(sync).single().libraryKeys.isEmpty())
    }
    @Test fun rosterSizesAreKeyedBySignedPathAndIgnorePlayerAssetsOrMissingSizes() {
        val roster = org.json.JSONArray("""[
            {"id":"title-map-e870","group":"title-map","version":"9.2.1","entries":[{"url":"https://bflat.listen.libbyshelf.com/_d/bifocal-9.2.1-aa/themes/listen/dewey/theme.js","bytes":526362,"equivalence":"path"}]},
            {"id":"title-content-e870","group":"title-content","version":"1.1.3-1","entries":[
                {"url":"https://dewey-e870.listen.libbyshelf.com/%7B303D3D7F-A7B9-405A-B61D-C7829EB24167%7DFmt425-Part01.mp3?cmpt=eyJzcGluZSI6MH0--one","bytes":186661},
                {"url":"https://dewey-e870.listen.libbyshelf.com/%7B303D3D7F-A7B9-405A-B61D-C7829EB24167%7DFmt425-Part02.mp3?cmpt=eyJzcGluZSI6MX0--two","bytes":0},
                {"url":"https://dewey-e870.listen.libbyshelf.com/%7B303D3D7F-A7B9-405A-B61D-C7829EB24167%7DFmt425-Part03.mp3?cmpt=eyJzcGluZSI6Mn0--three","bytes":2259112},
                {"url":"not a url","bytes":5}]}]""")
        val sizes = LibbyProtocol.rosterSizes(roster)
        val part = "%7B303D3D7F-A7B9-405A-B61D-C7829EB24167%7DFmt425-Part"
        assertEquals(mapOf("/_d/bifocal-9.2.1-aa/themes/listen/dewey/theme.js" to 526362L,
            "/$part" + "01.mp3" to 186661L, "/$part" + "03.mp3" to 2259112L), sizes)
        assertTrue(LibbyProtocol.rosterSizes(org.json.JSONArray("[]")).isEmpty())
    }
}
