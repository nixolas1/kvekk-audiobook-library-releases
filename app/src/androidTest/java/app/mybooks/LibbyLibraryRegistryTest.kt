package app.mybooks

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.AcquisitionPlan
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceRegistry
import app.mybooks.sources.SourceStore
import app.mybooks.sources.libby.LibbyLibrary
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Uses only the isolated QA application's preferences; never signs in or borrows a title. */
@RunWith(AndroidJUnit4::class)
class LibbyLibraryRegistryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext.also {
        check(it.packageName == "app.mybooks.redesignqa") { "Run Libby registry checks only in the isolated redesign QA package" }
    }
    private val sourceId = "no.deichman.libby"

    @Test fun includedAdapterResolvesLegacyTitleAndPreservesPackageBytes() = runBlocking {
        val target = context
        val registry = SourceRegistry(target)
        assertTrue("Included Libby source must be installed", registry.supportsLibbyLibrarySelection())
        val installed = File(File(target.filesDir, "sources"), SourceStore.fileName(sourceId))
        val before = installed.readBytes()
        val plan = registry.resolve(CatalogBook(sourceId, "5821063", "Fugitive Telemetry", "Martha Wells")) as AcquisitionPlan.ExternalAction
        assertEquals("https://libbyapp.com/library/deichman/everything/page-1/5821063", plan.url)
        assertArrayEquals(before, installed.readBytes())
        assertEquals(registry.libbyLibrary.value, SourceRegistry(target).libbyLibrary.value)
    }

    @Test fun liveDirectorySelectionPersistenceAndScopedCatalog() = runBlocking {
        assumeTrue("Explicit liveLibby=true instrumentation argument required", InstrumentationRegistry.getArguments().getString("liveLibby") == "true")
        val target = context
        val preferences = target.getSharedPreferences("libby-library", 0)
        val keys = listOf("key", "name", "location")
        val previous = keys.associateWith { key -> if (preferences.contains(key)) preferences.getString(key, null) else null }
        val registry = SourceRegistry(target)
        assertTrue("Included Libby source must be installed", registry.supportsLibbyLibrarySelection())
        val installed = File(File(target.filesDir, "sources"), SourceStore.fileName(sourceId))
        val before = installed.readBytes()
        try {
            val osloMatches = registry.searchLibbyLibraries("Oslo")
            val oslo = osloMatches.firstOrNull { it.key == "oslo" || it.key == "deichman" }
            assertNotNull("Live directory must return Oslo Public Library", oslo)
            assertTrue("Live directory must return New York libraries", registry.searchLibbyLibraries("New York").isNotEmpty())
            registry.selectLibbyLibrary(oslo!!)
            assertEquals("deichman", registry.libbyLibrary.value.key)
            assertEquals(registry.libbyLibrary.value, SourceRegistry(target).libbyLibrary.value)
            val deichmanBooks = registry.search("Dune", sourceId)
            assertTrue("Live Deichman Dune query must return titles", deichmanBooks.isNotEmpty())
            assertTrue(deichmanBooks.all { it.id.startsWith("deichman:") })
            val retained = deichmanBooks.first()

            registry.selectLibbyLibrary(LibbyLibrary("nsdc", "North Suburban Digital Consortium"))
            val selected = registry.libbyLibrary.value
            assertEquals("nsdc", selected.key)
            val freshRegistry = SourceRegistry(target)
            assertEquals(selected, freshRegistry.libbyLibrary.value)
            assertTrue(freshRegistry.sources.value.first { it.id == sourceId }.name.contains(selected.name))
            val nsdcBooks = freshRegistry.search("Dune", sourceId)
            assertTrue("Live NSDC Dune query must return titles", nsdcBooks.isNotEmpty())
            assertTrue(nsdcBooks.all { it.id.startsWith("nsdc:") })
            val nsdcPlan = freshRegistry.resolve(nsdcBooks.first()) as AcquisitionPlan.ExternalAction
            assertTrue(nsdcPlan.url.startsWith("https://libbyapp.com/library/nsdc/everything/page-1/"))
            val oldPlan = freshRegistry.resolve(retained) as AcquisitionPlan.ExternalAction
            assertTrue("Changing the library must preserve the old result's library", oldPlan.url.startsWith("https://libbyapp.com/library/deichman/everything/page-1/"))
            assertArrayEquals("Selection must not modify installed source JSON", before, installed.readBytes())
        } finally {
            val editor = preferences.edit()
            previous.forEach { (key, value) -> if (value == null) editor.remove(key) else editor.putString(key, value) }
            assertTrue("Restore QA library selection preferences", editor.commit())
            val restored = SourceRegistry(target).libbyLibrary.value
            assertEquals(previous["key"] ?: "deichman", restored.key)
        }
    }
}
