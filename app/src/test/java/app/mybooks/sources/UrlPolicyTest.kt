package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class UrlPolicyTest {
    private val hosts = setOf("api.example.org")

    @Test fun acceptsPlainHttps() {
        assertEquals("api.example.org", UrlPolicy.requireAllowedHttps("https://api.example.org/x?y=1", hosts, "u").host)
    }

    @Test fun rejectsBadUrls() {
        listOf(
            "http://api.example.org/",
            "https://user@api.example.org/",
            "https://user:pw@api.example.org/",
            "https://api.example.org@evil.com/",
            "https://evil.com/",
            "https://api.example.org:8443/",
            "https://api.example.org/#frag",
            "https://api.example.org/ x",
            "ftp://api.example.org/",
            "api.example.org",
            "https://sub.api.example.org/",
        ).forEach { u ->
            assertThrows(u, SourceException.InvalidPackage::class.java) { UrlPolicy.requireAllowedHttps(u, hosts, "u") }
        }
    }

    @Test fun rejectsNonPublicDomains() {
        listOf("localhost", "127.0.0.1", "10.0.0.5", "printer.local", "Example.org", "*.example.org", "a.b:80", "nodots", "x.internal")
            .forEach { assertNotNull(it, UrlPolicy.domainProblem(it)) }
        assertNull(UrlPolicy.domainProblem("cdn.example.org"))
    }

    @Test fun searchTemplateAllowsPlaceholderOnlyInQuery() {
        UrlPolicy.validateSearchTemplate("https://api.example.org/s?q={query}&n=1", hosts)
        listOf(
            "https://api.example.org/s",
            "https://api.example.org/{query}?q=1",
            "https://{query}.example.org/?q=1",
            "https://api.example.org/s?q=1",
        ).forEach { t ->
            assertThrows(t, SourceException.InvalidPackage::class.java) { UrlPolicy.validateSearchTemplate(t, hosts) }
        }
    }

    @Test fun queryEncodingEscapesEverythingReserved() {
        assertEquals("a%20b%26c%3Dd%23e%2Ff%3F%25", UrlPolicy.encodeQuery("a b&c=d#e/f?%"))
        assertEquals("caf%C3%A9%20%E2%80%94", UrlPolicy.encodeQuery("café —"))
        assertEquals("AZaz09-._~", UrlPolicy.encodeQuery("AZaz09-._~"))
        // An injected parameter or host cannot escape the query value.
        assertEquals("https://api.example.org/s?q=x%26admin%3D1%20%40evil.com", UrlPolicy.expandSearch("https://api.example.org/s?q={query}", "x&admin=1 @evil.com"))
    }
}
