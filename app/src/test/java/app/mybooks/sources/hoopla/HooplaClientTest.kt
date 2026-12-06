package app.mybooks.sources.hoopla

import app.mybooks.sources.SourceException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HooplaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HooplaClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = HooplaClient(
            client = OkHttpClient(),
            gatewayBaseUrl = server.url("/"),
            allowCustomGatewayForTests = true,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun searchAudiobooksSendsGraphQlHeadersAndParsesMetadata() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": {
                        "search": {
                          "found": 2,
                          "hits": [
                            {
                              "id": "17345678",
                              "title": "The Dispossessed",
                              "subtitle": "An Ambiguous Utopia",
                              "artKey": "abc_123-Cover",
                              "status": "LIVE",
                              "licenseType": "PPU",
                              "abridged": false,
                              "releaseDate": "2023-08-15T00:00:00Z",
                              "isbn": "9780060512750",
                              "seconds": 44580,
                              "kind": { "id": "8", "name": "AUDIOBOOK" },
                              "primaryArtist": { "name": "Ursula K. Le Guin" },
                              "authors": [{ "name": "Ursula K. Le Guin" }],
                              "readers": [{ "name": "Don Leslie" }],
                              "series": { "name": "Hainish Cycle #5" }
                            },
                            {
                              "id": "99999",
                              "title": "Ebook Version",
                              "kind": { "id": "5", "name": "EBOOK" },
                              "authors": [{ "name": "Ursula K. Le Guin" }]
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val result = client.searchAudiobooks("The Dispossessed", page = 1, pageSize = 24, token = null)
        assertEquals(2, result.found)
        assertEquals(1, result.titles.size)
        val hit = result.titles.single()
        assertEquals("17345678", hit.id)
        assertEquals("The Dispossessed", hit.title)
        assertEquals("An Ambiguous Utopia", hit.subtitle)
        assertEquals("abc_123-Cover", hit.artKey)
        assertEquals(listOf("Ursula K. Le Guin"), hit.authors)
        assertEquals(listOf("Don Leslie"), hit.readers)
        assertEquals(listOf("Hainish Cycle #5"), hit.series)
        assertEquals(44580L, hit.durationSeconds)
        assertEquals("9780060512750", hit.isbn)
        assertEquals("PPU", hit.licenseType)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/graphql", recorded.path)
        assertNull(recorded.getHeader("Authorization"))
        assertEquals("https://www.hoopladigital.com", recorded.getHeader("Origin"))
        assertEquals("https://www.hoopladigital.com/", recorded.getHeader("Referer"))
        assertEquals("true", recorded.getHeader("binge-pass-external-enabled"))
        assertEquals("true", recorded.getHeader("binge-pass-internal-enabled"))
        assertEquals("true", recorded.getHeader("external-promos-enabled"))
        assertEquals("true", recorded.getHeader("traditional-manga-enabled"))

        val reqJson = JSONObject(recorded.body.readUtf8())
        assertTrue(reqJson.getString("query").contains("SearchAudiobooks"))
        val criteria = reqJson.getJSONObject("variables").getJSONObject("criteria")
        assertEquals("The Dispossessed", criteria.getString("q"))
        assertEquals(8, criteria.getInt("kindId"))
        assertEquals(24, criteria.getJSONObject("pagination").getInt("pageSize"))
    }

    @Test
    fun genresAndBrowseGenreSendExpectedGraphQlPayloads() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"data":{"genres":[{"id":"202070","name":"Science Fiction"},{"id":"202071","name":"Mystery"}]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"data":{"search":{"found":1,"hits":[{"id":"5511","title":"Dune","kind":{"id":"8","name":"AUDIOBOOK"},"authors":[{"name":"Frank Herbert"}],"seconds":75600}]}}}""",
            ),
        )

        val genres = client.genres()
        assertEquals(2, genres.size)
        assertEquals(HooplaGenre("202070", "Science Fiction"), genres[0])

        val browsed = client.browseGenre("202070")
        assertEquals(1, browsed.titles.size)
        assertEquals("Dune", browsed.titles.single().title)

        val genresReq = JSONObject(server.takeRequest().body.readUtf8())
        assertTrue(genresReq.getString("query").contains("GetAudioGenres"))

        val browseReq = JSONObject(server.takeRequest().body.readUtf8())
        val criteria = browseReq.getJSONObject("variables").getJSONObject("criteria")
        assertEquals(8, criteria.getInt("kindId"))
        assertEquals("202070", criteria.getString("genreId"))
    }

    @Test
    fun titleDetailAndCurrentlyBorrowedParseChaptersCirculationAndRemainingBorrows() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "title": {
                      "id": "188811",
                      "title": "Project Hail Mary",
                      "synopsis": "A lone astronaut must save Earth.",
                      "artKey": "phm_art_01",
                      "seconds": 57960,
                      "abridged": false,
                      "year": 2021,
                      "releaseDate": "2021-05-04",
                      "isbn": "9780593395561",
                      "licenseType": "PPU",
                      "status": "LIVE",
                      "lendingMessage": "Available",
                      "mediaKey": "media_key_9988",
                      "kind": { "id": "8", "name": "AUDIOBOOK" },
                      "authors": [{ "name": "Andy Weir" }],
                      "readers": [{ "name": "Ray Porter" }],
                      "publisher": { "name": "Audible Studios" },
                      "chapters": [
                        { "chapter": "2", "title": "Chapter 2", "start": 120.5, "duration": 300.0, "ordinal": 2 },
                        { "chapter": "1", "title": "Chapter 1", "start": 0.0, "duration": 120.5, "ordinal": 1 }
                      ],
                      "circulation": {
                        "id": "circ-777",
                        "borrowedDate": "2026-11-20T12:00:00Z",
                        "dueDate": "2026-12-11T12:00:00Z",
                        "isRenewable": true,
                        "licenseType": "PPU",
                        "patron": { "id": "patron-42" }
                      }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": {
                    "currentlyBorrowed": [
                      {
                        "id": "188811",
                        "title": "Project Hail Mary",
                        "kind": { "id": "8", "name": "AUDIOBOOK" },
                        "authors": [{ "name": "Andy Weir" }],
                        "seconds": 57960,
                        "mediaKey": "media_key_9988",
                        "circulation": { "id": "circ-777", "dueDate": "2026-12-11T12:00:00Z", "isRenewable": true, "patron": { "id": "patron-42" } }
                      },
                      {
                        "id": "222222",
                        "title": "Some Comic",
                        "kind": { "id": "10", "name": "COMIC" },
                        "circulation": { "id": "circ-888" }
                      }
                    ],
                    "remainingBorrows": {
                      "borrowsRemaining": 4,
                      "borrowsRemainingMessage": "4 borrows left",
                      "flexBorrowsRemaining": 2,
                      "flexBorrowsRemainingMessage": "2 flex borrows left",
                      "instantBorrowsRemaining": 4,
                      "instantBorrowsRemainingMessage": "4 instant borrows left"
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val detail = client.titleDetail("188811", token = "fixture-bearer", patronId = "patron-42")
        assertEquals("media_key_9988", detail.mediaKey)
        assertEquals("circ-777", detail.circulation?.id)
        assertEquals("patron-42", detail.circulation?.patronId)
        assertEquals("Audible Studios", detail.publisher)
        val audioChapters = detail.toAudioChapters()
        assertEquals(2, audioChapters.size)
        assertEquals("Chapter 1", audioChapters[0].title)
        assertEquals(0L, audioChapters[0].startMs)
        assertEquals(120_500L, audioChapters[0].endMs)
        assertEquals("Chapter 2", audioChapters[1].title)
        assertEquals(120_500L, audioChapters[1].startMs)
        assertEquals(420_500L, audioChapters[1].endMs)

        val borrowed = client.currentlyBorrowed("fixture-bearer", patronId = "patron-42")
        assertEquals(1, borrowed.borrowed.size)
        assertEquals("188811", borrowed.borrowed.single().id)
        assertEquals(4, borrowed.remainingBorrows?.instantBorrowsRemaining)
        assertEquals(2, borrowed.remainingBorrows?.flexBorrowsRemaining)

        // Authenticated reads are scoped to the selected patron like the borrow/renew/return mutations.
        val detailReq = server.takeRequest()
        assertEquals("Bearer fixture-bearer", detailReq.getHeader("Authorization"))
        assertEquals("patron-42", detailReq.getHeader("patron-id"))
        val borrowedReq = server.takeRequest()
        assertEquals("patron-42", borrowedReq.getHeader("patron-id"))
    }

    @Test
    fun restCoreAuthUserBorrowRenewReturnAndUpfrontTokenEndpoints() = runBlocking {
        // 1. plain text token signIn
        server.enqueue(MockResponse().setBody("plain-token-abc"))
        // 2. JSON token signIn
        server.enqueue(MockResponse().setBody("""{"access_token":"json-token-xyz"}"""))
        // 3. GET /core/users
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "id": "user-1",
                  "email": "listener@example.test",
                  "patrons": [
                    { "id": "p1", "library": { "id": "lib1", "name": "City Library" } },
                    { "id": "p2", "libraryId": "lib2", "libraryName": "County Library" }
                  ]
                }
                """.trimIndent(),
            ),
        )
        // 4. borrow
        server.enqueue(MockResponse().setBody("""{"id":"circ-9","dueDate":"2026-12-20","isRenewable":false}"""))
        // 5. renew
        server.enqueue(MockResponse().setBody("""{"id":"circ-9","dueDate":"2026-12-27","isRenewable":false}"""))
        // 6. return
        server.enqueue(MockResponse().setResponseCode(204))
        // 7. upfront auth token (JSON)
        server.enqueue(MockResponse().setBody("""{"authToken":"upfront-drm-token"}"""))

        assertEquals("plain-token-abc", client.signIn("listener@example.test", "secret-pw"))
        assertEquals("json-token-xyz", client.signIn("listener@example.test", "secret-pw"))
        val user = client.user("json-token-xyz")
        assertEquals("user-1", user.userId)
        assertEquals(2, user.patrons.size)
        assertEquals("City Library", user.patrons[0].libraryName)
        assertEquals("County Library", user.patrons[1].libraryName)

        val circ = client.borrowTitle("json-token-xyz", "user-1", "p1", "188811")
        assertEquals("circ-9", circ?.id)
        val renewed = client.renewTitle("json-token-xyz", "user-1", "p1", "188811")
        assertEquals("2026-12-27", renewed?.dueDate)
        client.returnTitle("json-token-xyz", "user-1", "p1", "188811")
        val upfront = client.upfrontAuthToken("json-token-xyz", "media123", "dev-uuid", "circ-9", "p1")
        assertEquals("upfront-drm-token", upfront)

        val tokenReq = server.takeRequest()
        assertEquals("POST", tokenReq.method)
        assertEquals("/core/tokens", tokenReq.path)
        assertEquals("WWW", tokenReq.getHeader("app"))
        assertEquals("2.1", tokenReq.getHeader("ws-api"))
        assertEquals("5.13.4", tokenReq.getHeader("hoopla-version"))
        assertTrue(tokenReq.body.readUtf8().contains("username=listener%40example.test&password=secret-pw"))

        server.takeRequest() // 2nd signIn
        val userReq = server.takeRequest()
        assertEquals("/core/users", userReq.path)
        assertEquals("Bearer json-token-xyz", userReq.getHeader("Authorization"))

        val borrowReq = server.takeRequest()
        assertEquals("POST", borrowReq.method)
        assertEquals("/core/v2/users/user-1/patrons/p1/borrowed-titles/188811?returnBorrowedTitles=true", borrowReq.path)
        assertEquals("p1", borrowReq.getHeader("patron-id"))

        val renewReq = server.takeRequest()
        assertEquals("POST", renewReq.method)
        assertEquals("/core/v2/users/user-1/patrons/p1/borrowed-titles/188811/renew", renewReq.path)

        val returnReq = server.takeRequest()
        assertEquals("DELETE", returnReq.method)
        assertEquals("/core/users/user-1/patrons/p1/borrowed-titles/188811", returnReq.path)

        val upfrontReq = server.takeRequest()
        assertEquals("GET", upfrontReq.method)
        assertEquals("/license/castlabs/upfront-auth-tokens/media123/dev-uuid/circ-9", upfrontReq.path)
        assertEquals("Bearer json-token-xyz", upfrontReq.getHeader("Authorization"))
    }

    @Test
    fun productionClientRejectsForeignAndCleartextGateways() {
        try {
            HooplaClient(OkHttpClient(), "http://patron-api-gateway.hoopladigital.com/".toHttpUrl(), allowCustomGatewayForTests = false)
            fail("Expected cleartext gateway rejection")
        } catch (_: IllegalArgumentException) {
        }
        try {
            HooplaClient(OkHttpClient(), "https://evil.test/".toHttpUrl(), allowCustomGatewayForTests = false)
            fail("Expected foreign gateway rejection")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun errorResponsesAreSanitizedAndTyped() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("Invalid password for secret@user.test"))
        try {
            client.signIn("secret@user.test", "hunter2")
            fail()
        } catch (err: SourceException.AuthRequired) {
            assertEquals(401, err.httpStatus)
            assertFalse(err.message.orEmpty().contains("hunter2"))
            assertFalse(err.message.orEmpty().contains("secret@user.test"))
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":null,"errors":[{"message":"Unauthorized","extensions":{"code":"UNAUTHENTICATED"}}]}"""))
        try {
            client.currentlyBorrowed("fixture-token")
            fail()
        } catch (err: SourceException.AuthRequired) {
            assertEquals(401, err.httpStatus)
        }
    }
}
