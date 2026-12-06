package app.mybooks.sources.marketplace

import app.mybooks.sources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class MarketplaceTest {
    private val pkg = """{"id":"example.source","version":"1.0.0"}"""
    private val sha = MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun index(path: String = "plugins/example.source.json", checksum: String = sha) = """{
      "catalogVersion":1,"name":"Test marketplace","plugins":[{"id":"example.source","name":"Example","description":"Example books","version":"1.0.0","kind":"Downloads","package":"$path","sha256":"$checksum"}]}
    """
    @Test fun sameCatalogWorksOnRawGithubPagesAndCustomHost() {
        listOf("https://raw.githubusercontent.com/user/repo/main/marketplace.json", "https://user.github.io/repo/marketplace.json", "https://catalog.example.org/marketplace.json").forEach { url ->
            val parsed = Marketplace.parse(index(), url)
            assertEquals(url.substringBeforeLast('/') + "/plugins/example.source.json", parsed.entries.single().packageUrl)
            Marketplace.verify(pkg, parsed.entries.single())
        }
    }
    @Test fun githubRepoAndBlobUrlsPreserveExplicitLocations() {
        assertEquals("https://raw.githubusercontent.com/user/repo/main/marketplace.json", Marketplace.catalogUrl("https://github.com/user/repo"))
        assertEquals("https://raw.githubusercontent.com/user/repo/release/catalog/marketplace.json", Marketplace.catalogUrl("https://github.com/user/repo/blob/release/catalog/marketplace.json"))
        assertEquals("https://raw.githubusercontent.com/user/repo/release/catalog/marketplace.json", Marketplace.catalogUrl("https://github.com/user/repo/tree/release/catalog"))
    }
    @Test fun githubPagesAndCustomDirectoryUrlsFindTheirCatalog() {
        assertEquals("https://user.github.io/repo/marketplace.json", Marketplace.catalogUrl("https://user.github.io/repo"))
        assertEquals("https://user.github.io/repo/marketplace.json", Marketplace.catalogUrl("https://user.github.io/repo/"))
        assertEquals("https://sources.example.org/catalog/marketplace.json", Marketplace.catalogUrl("https://sources.example.org/catalog/"))
    }
    @Test fun rejectsUnexpectedOriginsAndUnverifiedPackages() {
        val base = "https://catalog.example.org/marketplace.json"
        listOf("https://other.example.org/plugin.json", "http://catalog.example.org/plugin.json", "https://user:secret@catalog.example.org/plugin.json").forEach { path ->
            assertThrows(Exception::class.java) { Marketplace.parse(index(path), base) }
        }
        assertThrows(Exception::class.java) { Marketplace.parse(index(checksum = ""), base) }
        val e = Marketplace.parse(index(), base).entries.single()
        assertThrows(Exception::class.java) { Marketplace.verify(pkg + " ", e) }
        assertThrows(Exception::class.java) { Marketplace.verify(pkg, e.copy(id = "different.source")) }
        assertThrows(Exception::class.java) { Marketplace.verify(pkg, e.copy(version = "2.0")) }
    }
    @Test fun fetchesCatalogAndExactVerifiedPackage() = runBlocking {
        val fetched = mutableListOf<String>()
        val marketplace = Marketplace(HttpFetcher { url, hosts ->
            assertEquals(setOf("catalog.example.org"), hosts); fetched += url
            FetchResult(200, if (url.endsWith("marketplace.json")) index() else pkg)
        })
        val c = marketplace.catalog("https://catalog.example.org/marketplace.json")
        assertEquals(pkg, marketplace.packageJson(c.entries.single()))
        assertEquals(2, fetched.size)
    }
}
