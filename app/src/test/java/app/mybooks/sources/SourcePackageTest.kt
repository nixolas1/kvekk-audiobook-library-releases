package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class SourcePackageTest {
    private fun invalid(json: String, contains: String) {
        val e = assertThrows(SourceException.InvalidPackage::class.java) { SourcePackage.parse(json) }
        assertTrue("'${e.reason}' should mention '$contains'", e.reason.contains(contains))
    }

    @Test fun parsesValidPackage() {
        val p = SourcePackage.parse(packageJson())
        assertEquals("org.example.books", p.info.id)
        assertEquals(false, p.info.builtIn)
        assertEquals(listOf("api.example.org", "cdn.example.org"), p.permissions.domains)
    }

    @Test fun shippedExamplesAreValid() {
        val dir = listOf("examples/sources", "../examples/sources").map(::File).first { it.isDirectory }
        val files = dir.listFiles { f -> f.name.contains(".source.json") }!!
        assertTrue(files.isNotEmpty())
        files.forEach {
            val json = it.readText()
            if (json.contains("declarative-html")) app.mybooks.sources.plugins.html.HtmlSourcePackage.parse(json) else SourcePackage.parse(json)
        }
    }

    @Test fun standaloneAddonTemplateUsesTheRealRuntimeSchema() {
        val path = "marketplace/templates/community-source/plugins/replace-me.source.json"
        val file = listOf(File(path), File("../$path")).first { it.isFile }
        val source = SourcePackage.parse(file.readText())
        assertEquals("com.example.replace-me", source.info.id)
    }

    @Test fun rejectsBrokenPackages() {
        invalid("[]", "object")
        invalid("{nope", "JSON")
        invalid(packageJson(execution = "javascript"), "execution")
        invalid(packageJson(auth = "bearer"), "authentication")
        invalid(packageJson(searchUrl = "http://api.example.org/s?q={query}"), "https")
        invalid(packageJson(searchUrl = "https://cdn.example.org/s?q={query}"), "must equal baseUrl host")
        invalid(packageJson(searchUrl = "https://evil.example.net/s?q={query}"), "declared domain")
        invalid(packageJson(searchUrl = "https://u:p@api.example.org/s?q={query}"), "credentials")
        invalid(packageJson(baseUrl = "https://api.example.org:444/"), "port")
        invalid(packageJson(domains = "\"127.0.0.1\""), "IP")
        invalid(packageJson(domains = ""), "domains")
        invalid(packageJson(id = "x"), "id must match")
        invalid(packageJson(extra = "\"audioKind\": \"ftp\","), "audioKind")
        invalid(packageJson(fields = "\"id\": \"id\""), "id and title")
        invalid(packageJson(fields = "\"id\": \"id\", \"title\": \"t\", \"onclick\": \"x\""), "unknown field")
        invalid(packageJson(fields = "\"id\": \"id\", \"title\": \"a..b\""), "empty segment")
        invalid(packageJson().replace("\"protocolVersion\": 1", "\"protocolVersion\": 2"), "protocolVersion")
        invalid(packageJson().replace("[\"catalog.search\"]", "[\"catalog.search\", \"download.torrent\"]"), "unsupported capability")
    }

    @Test fun builtInIdIsProtected() {
        assertThrows(SourceException.ProtectedSource::class.java) { SourcePackage.parse(packageJson(id = "audiobookdb")) }
    }

    @Test fun oversizedPackageRejected() {
        invalid(packageJson(extra = "\"pad\": \"" + "x".repeat(70_000) + "\","), "larger than")
    }
    @Test fun jsonPackageCannotTakeLegacyAudiobookBayIdentity() {
        assertThrows(SourceException.ProtectedSource::class.java) {
            SourcePackage.parse(packageJson().replace("org.example.books", "audiobookbay"))
        }
    }
}
