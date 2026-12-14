package app.mybooks.sources.plugins.html

import org.junit.Assert.*
import org.junit.Test

class HtmlSessionIsolationTest {
    private val transport = FakeSite { HtmlResponse(200, "") }
    private fun session(key: String, host: String, blob: String): Pair<HtmlSession, HtmlMemorySecrets> {
        val store = HtmlMemorySecrets().also { it.map[key] = blob }
        return HtmlSession(setOf(host), setOf(host), key, store, transport) to store
    }
    private fun blob(hosts: String = "") = """{"verified":true,$hosts"cookies":[{"n":"session","v":"synthetic","e":9223372036854775807}]}"""
    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()

    @Test fun sameIdPreviewAndReplacementSummaryLeaveInstalledSessionIntact() {
        val secrets = HtmlMemorySecrets()
        val original = example("audiobookbay.source.json")
        val replacement = original.replace("audiobookbay.lu", "another.example.org")
        val store = app.mybooks.sources.SourceStore(temp.newFolder(), { _, _ -> error("Unexpected fetch") }) {
            HtmlCatalogSource(HtmlSourcePackage.parse(it), secrets, transport)
        }
        store.install(original)
        val key = "audiobookbay.session"
        val saved = blob("\"h\":[\"audiobookbay.lu\"],")
        secrets.map[key] = saved
        store.preview(replacement)
        assertEquals(saved, secrets.map[key])
        assertEquals("audiobookbay", store.replacementOf(replacement)?.id)
        assertEquals(saved, secrets.map[key])
        assertTrue((store.source("audiobookbay") as HtmlCatalogSource).isAuthenticated())
        store.install(replacement)
        assertFalse((store.source("audiobookbay") as HtmlCatalogSource).isAuthenticated())
        assertNull(secrets.map[key])
    }

    @Test fun boundSessionCannotMoveToAnotherHostWithTheSamePluginId() {
        val (session, store) = session("example.session", "new.example.org", blob("\"h\":[\"old.example.org\"],"))
        assertFalse(session.isVerified); assertNull(store.map["example.session"])
    }
    @Test fun legacySessionOnlyMigratesAtTheExactFormerAbbOrigin() {
        val (ok, store) = session("audiobookbay.session", "audiobookbay.lu", blob())
        assertTrue(ok.isVerified); assertTrue(store.map["audiobookbay.session"]!!.contains("\"h\":[\"audiobookbay.lu\"]"))
        assertFalse(session("audiobookbay.session", "other.example.org", blob()).first.isVerified)
        assertFalse(session("unrelated.session", "audiobookbay.lu", blob()).first.isVerified)
    }
    @Test fun matchingBoundSessionRestores() {
        assertTrue(session("example.session", "source.example.org", blob("\"h\":[\"source.example.org\"],")).first.isVerified)
    }
}
