package app.mybooks.sources

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceOriginTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fetcher = FakeFetcher { ok("{}") }
    private val dir get() = File(tmp.root, "sources")
    private fun store() = SourceStore(dir, fetcher)

    @Test fun originPersistsAcrossReload() {
        val s = store()
        s.install(packageJson(), SourceStore.catalogOrigin("https://example.org/a.source.json"))
        assertEquals("catalog:https://example.org/a.source.json", store().originOf("org.example.books"))
    }

    @Test fun existingInstallWithoutMetadataIsUnknownAndStillLoads() {
        dir.mkdirs()
        File(dir, SourceStore.fileName("org.example.books")).writeText(packageJson())
        val s = store()
        assertTrue(s.loadProblems.isEmpty())
        assertEquals(SourceStore.ORIGIN_UNKNOWN, s.originOf("org.example.books"))
        assertNull(s.originOf("not.installed"))
    }

    @Test fun removeForgetsOrigin() {
        val s = store()
        s.install(packageJson(), SourceStore.ORIGIN_FILE)
        s.remove("org.example.books")
        s.install(packageJson())
        assertEquals(SourceStore.ORIGIN_UNKNOWN, store().originOf("org.example.books"))
    }

    @Test fun replacementDescribesInstalledPackage() {
        val s = store()
        assertNull(s.replacementOf(packageJson()))
        s.install(packageJson(), SourceStore.ORIGIN_BUNDLED)
        val r = s.replacementOf(packageJson())!!
        assertEquals(SourceStore.ORIGIN_BUNDLED, r.origin)
        assertTrue(r.version.isNotBlank())
    }

    @Test fun sessionDecisionFollowsOrigin() {
        val j = packageJson()
        assertFalse(sessionBoundaryChanged(j, j, "bundled", "bundled"))
        assertFalse(sessionBoundaryChanged(j, j, "catalog:https://x/y", "catalog:https://x/y"))
        assertTrue(sessionBoundaryChanged(j, j, "bundled", "file"))
        assertTrue(sessionBoundaryChanged(j, j, "catalog:https://a/p", "catalog:https://b/p"))
        assertTrue(sessionBoundaryChanged(j, j, null, "file"))
        assertTrue(sessionBoundaryChanged(j, packageJson(domains = "\"evil.example\""), "file", "file"))
    }
}
