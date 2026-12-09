package app.mybooks.sources

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class SourceStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fetcher = FakeFetcher { ok("""{"items":[{"id":"1","title":"Hit"}]}""") }
    private fun store(dir: File = File(tmp.root, "sources")) = SourceStore(dir, fetcher)

    @Test fun bundledOnlyIgnoresCachedPackagesAndKeepsFilesUntouched() {
        val dir = File(tmp.root, "sources").apply { mkdirs() }
        val shipped = packageJson()
        val old = shipped.replace("Example", "Untrusted cached source")
        val cached = File(dir, SourceStore.fileName("org.example.books")).apply { writeText(old) }
        val custom = File(dir, SourceStore.fileName("org.custom.books")).apply {
            writeText(packageJson(id = "org.custom.books"))
        }
        val origins = File(dir, "origins.json").apply { writeText("{\"org.example.books\":\"file\"}") }
        val parsed = mutableListOf<String>()
        val restricted = SourceStore(dir, fetcher, packageFactory = {
            parsed += it
            DeclarativeSource(SourcePackage.parse(it), fetcher)
        }, bundledPackages = listOf(shipped))

        assertEquals(listOf(shipped), parsed)
        assertEquals(listOf("audiobookdb", "org.example.books"), restricted.sources.value.map { it.id })
        assertEquals(SourceStore.ORIGIN_BUNDLED, restricted.originOf("org.example.books"))
        assertEquals(old, cached.readText())
        assertTrue(custom.isFile)
        assertEquals("{\"org.example.books\":\"file\"}", origins.readText())
        assertThrows(SourceException.SourceNotFound::class.java) { restricted.source("org.custom.books") }
        assertThrows(SourceException.InvalidPackage::class.java) { restricted.preview(old) }
        assertThrows(SourceException.InvalidPackage::class.java) { restricted.install(old) }
        assertEquals(listOf(shipped), parsed)
        restricted.install(shipped)
        assertEquals(old, cached.readText())
        assertThrows(SourceException.ProtectedSource::class.java) { restricted.remove("org.example.books") }
        assertEquals(old, cached.readText())
    }

    @Test fun bundledOnlyUsesShippedPackageWithoutCreatingSourceDirectory() {
        val dir = File(tmp.root, "fresh-sources")
        val shipped = packageJson()
        val restricted = SourceStore(dir, fetcher, bundledPackages = listOf(shipped))
        assertTrue(restricted.sources.value.any { it.id == "org.example.books" })
        assertEquals(SourceStore.ORIGIN_BUNDLED, restricted.originOf("org.example.books"))
        assertFalse(dir.exists())
    }

    @Test fun startsWithBuiltInOnly() {
        val s = store()
        assertEquals(listOf("audiobookdb"), s.sources.value.map { it.id })
        assertTrue(s.sources.value.single().builtIn)
    }

    @Test fun retiredSourceIsNotLoadedOrReinstallableAndOtherFilesAreKept() {
        val dir = File(tmp.root, "sources").apply { mkdirs() }
        val retired = packageJson(id = SourceStore.RETIRED_GUILD_ID)
        val packageFile = File(dir, SourceStore.fileName(SourceStore.RETIRED_GUILD_ID)).apply { writeText(retired) }
        val renamedPackage = File(dir, "legacy.source.json").apply { writeText(retired) }
        val s = store(dir)
        assertFalse(s.sources.value.any { it.id == SourceStore.RETIRED_GUILD_ID })
        assertTrue(s.loadProblems.isEmpty())
        assertEquals(retired, packageFile.readText())
        assertEquals(retired, renamedPackage.readText())
        assertThrows(SourceException.InvalidPackage::class.java) { s.preview(retired) }
        assertThrows(SourceException.InvalidPackage::class.java) { s.install(retired) }
    }

    @Test fun installedPackageCannotReplaceAnAuthenticatedProvider() {
        val provider = object : CatalogSource {
            override val info = SourceInfo("audible", "Audible", "Account provider", true)
            override val permissions = SourcePermissions(listOf("audible.com"), listOf("search"))
            override suspend fun search(query: String) = emptyList<CatalogBook>()
        }
        val dir = File(tmp.root, "sources").apply { mkdirs() }
        File(dir, "audible.source.json").writeText(packageJson(id = "audible"))
        val s = SourceStore(dir, fetcher, listOf(provider))
        assertEquals("Audible", s.source("audible").info.name)
        assertEquals(1, s.loadProblems.size)
        assertThrows(SourceException.ProtectedSource::class.java) { s.install(packageJson(id = "audible")) }
        assertThrows(SourceException.ProtectedSource::class.java) { s.remove("audible") }
    }

    @Test fun installPersistsAndReloads() {
        val s = store()
        val info = s.install(packageJson())
        assertEquals("org.example.books", info.id)
        assertEquals(listOf("audiobookdb", "org.example.books"), s.sources.value.map { it.id })
        val reloaded = store()
        assertEquals(listOf("audiobookdb", "org.example.books"), reloaded.sources.value.map { it.id })
        assertEquals("Hit", runBlocking { reloaded.search("q", "org.example.books") }.single().title)
    }

    @Test fun updateReplacesSameId() {
        val s = store()
        s.install(packageJson())
        s.install(packageJson().replace("\"name\": \"Example\"", "\"name\": \"Renamed\""))
        assertEquals("Renamed", s.sources.value.last().name)
        assertEquals(2, s.sources.value.size)
    }

    @Test fun bundledUpgradeOnlyReplacesExactInstalledBytes() {
        val s = store()
        val old = packageJson()
        val updated = old.replace("\"name\": \"Example\"", "\"name\": \"Updated\"")
        val custom = old.replace("\"name\": \"Example\"", "\"name\": \"Custom\"")
        val file = File(tmp.root, "sources/org.example.books.source.json")
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(old.toByteArray())
            .joinToString("") { "%02x".format(it) }

        assertFalse(replaceBundledPackageIfExact(file, fingerprint, updated, s::install))
        s.install(old)
        assertTrue(replaceBundledPackageIfExact(file, fingerprint, updated, s::install))
        assertEquals("Updated", s.source("org.example.books").info.name)
        assertFalse(replaceBundledPackageIfExact(file, fingerprint, old, s::install))
        s.install(custom)
        assertFalse(replaceBundledPackageIfExact(file, fingerprint, updated, s::install))
        assertEquals("Custom", s.source("org.example.books").info.name)
    }

    @Test fun invalidInstallLeavesNothingBehind() {
        val s = store()
        assertThrows(SourceException.InvalidPackage::class.java) { s.install(packageJson(searchUrl = "http://api.example.org/s?q={query}")) }
        assertEquals(1, s.sources.value.size)
        assertEquals(0, File(tmp.root, "sources").listFiles()?.size ?: 0)
    }

    @Test fun removeDeletesFileAndRejectsBuiltInAndUnknown() {
        val s = store()
        s.install(packageJson())
        s.remove("org.example.books")
        assertEquals(1, s.sources.value.size)
        assertFalse(File(tmp.root, "sources/org.example.books.source.json").exists())
        assertThrows(SourceException.ProtectedSource::class.java) { s.remove("audiobookdb") }
        assertThrows(SourceException.SourceNotFound::class.java) { s.remove("org.example.books") }
    }

    @Test fun searchUnknownSourceThrows() {
        assertThrows(SourceException.SourceNotFound::class.java) { runBlocking { store().search("q", "nope") } }
    }

    @Test fun corruptFileIsReportedNotFatal() {
        val dir = File(tmp.root, "sources").apply { mkdirs() }
        File(dir, "org.bad.source.json").writeText("{broken")
        File(dir, "org.example.books.source.json").writeText(packageJson())
        val s = store(dir)
        assertEquals(2, s.sources.value.size)
        assertEquals(1, s.loadProblems.size)
        assertTrue(File(dir, "org.bad.source.json").exists())
    }

    @Test fun fileRenamedToDifferentIdIsNotLoaded() {
        val dir = File(tmp.root, "sources").apply { mkdirs() }
        File(dir, "org.other.source.json").writeText(packageJson(id = "org.example.books"))
        assertEquals(1, store(dir).loadProblems.size)
    }

    @Test fun previewShowsPermissionsWithoutInstalling() {
        val s = store()
        assertEquals(listOf("api.example.org", "cdn.example.org"), s.preview(packageJson()).domains)
        assertEquals(1, s.sources.value.size)
    }
}
