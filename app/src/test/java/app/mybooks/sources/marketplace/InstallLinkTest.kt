package app.mybooks.sources.marketplace

import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class InstallLinkTest {
    private fun link(url: String) = "myaudiobooks://install?url=" + URLEncoder.encode(url, "UTF-8")
    private fun valid(r: InstallLinkResult) = (r as InstallLinkResult.Valid).url
    private fun invalid(r: InstallLinkResult) = assertTrue(r.toString(), r is InstallLinkResult.Invalid)

    @Test fun acceptsEncodedRepositoryCatalogAndPluginUrls() {
        listOf("https://github.com/user/repo", "https://raw.githubusercontent.com/user/repo/main/marketplace.json",
            "https://catalog.example.org/plugins/x.source.json?v=1&b=2").forEach {
            assertEquals(it, valid(InstallLink.parse(link(it))))
        }
    }
    @Test fun acceptsUnencodedSimpleUrlAndKeepsPlus() {
        assertEquals("https://github.com/user/repo", valid(InstallLink.parse("myaudiobooks://install?url=https://github.com/user/repo")))
        assertEquals("https://example.org/a+b/marketplace.json", valid(InstallLink.parse("myaudiobooks://install?url=https%3A%2F%2Fexample.org%2Fa%2Bb%2Fmarketplace.json")))
    }
    @Test fun schemeAndHostAreCaseInsensitive() {
        assertEquals("https://github.com/u/r", valid(InstallLink.parse("MyAudiobooks://INSTALL?url=https%3A%2F%2Fgithub.com%2Fu%2Fr")))
    }
    @Test fun rejectsOtherSchemesHostsAndPaths() {
        invalid(InstallLink.parse("https://install?url=https%3A%2F%2Fgithub.com%2Fu%2Fr"))
        invalid(InstallLink.parse("intent://install#Intent;scheme=myaudiobooks;end"))
        invalid(InstallLink.parse("myaudiobooks://other?url=https%3A%2F%2Fgithub.com%2Fu%2Fr"))
        invalid(InstallLink.parse("myaudiobooks://install/extra?url=https%3A%2F%2Fgithub.com%2Fu%2Fr"))
        invalid(InstallLink.parse("myaudiobooks://user@install?url=https%3A%2F%2Fgithub.com%2Fu%2Fr"))
        invalid(InstallLink.parse("myaudiobooks://install:80?url=https%3A%2F%2Fgithub.com%2Fu%2Fr"))
    }
    @Test fun rejectsMissingEmptyAndDuplicateUrl() {
        invalid(InstallLink.parse(null)); invalid(InstallLink.parse(""))
        invalid(InstallLink.parse("myaudiobooks://install"))
        invalid(InstallLink.parse("myaudiobooks://install?other=1"))
        invalid(InstallLink.parse("myaudiobooks://install?url="))
        invalid(InstallLink.parse("myaudiobooks://install?url=https%3A%2F%2Fgithub.com%2Fa%2Fb&url=https%3A%2F%2Fgithub.com%2Fc%2Fd"))
        invalid(InstallLink.parse("myaudiobooks://install?url=https%3A%2F%2Fgithub.com%2Fa%2Fb&%75rl=https%3A%2F%2Fgithub.com%2Fc%2Fd"))
    }
    @Test fun rejectsUnsafeTargets() {
        listOf("http://github.com/u/r", "ftp://example.org/x.json", "file:///etc/passwd", "javascript:alert(1)", "content://x/y",
            "https://user:pw@github.com/u/r", "https://localhost/marketplace.json", "https://printer.local/m.json",
            "https://192.168.1.5/m.json", "https://127.0.0.1/m.json", "https://example.org:8443/m.json",
            "https://github.com/u/r#frag", "https://github.com/onlyuser", "https://exa mple.org/m.json").forEach {
            invalid(InstallLink.parse(link(it)))
        }
        invalid(InstallLink.parse("myaudiobooks://install?url=%ZZ"))
    }
    @Test fun rejectsHugeLinks() {
        invalid(InstallLink.parse(link("https://example.org/" + "a".repeat(3000))))
        invalid(InstallLink.resolve("https://example.org/" + "a".repeat(3000)))
    }
    @Test fun resolveAcceptsPlainUrlsAndLinks() {
        assertEquals("https://github.com/u/r", valid(InstallLink.resolve("  https://github.com/u/r ")))
        assertEquals("https://github.com/u/r", valid(InstallLink.resolve(link("https://github.com/u/r"))))
        invalid(InstallLink.resolve("")); invalid(InstallLink.resolve(null)); invalid(InstallLink.resolve("not a url"))
    }
}
