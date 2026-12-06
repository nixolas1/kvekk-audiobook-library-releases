package app.mybooks.sources

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.DistributionChannel
import app.mybooks.sources.marketplace.Marketplace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run only on the disposable test emulator; never instrument a device holding personal accounts. */
@RunWith(AndroidJUnit4::class)
class PluginsDeviceTest {
    @Test fun bundledMarketplaceInstallsRealPluginsAndRemovalPersists(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = SourceRegistry(context)
        val catalog = Marketplace.parse(context.assets.open("marketplace.json").bufferedReader().use { it.readText() }, OFFICIAL_CATALOG_BASE)
        val expectedCount = if (DistributionChannel.isPlayDistribution) 5 else 6
        assertEquals(expectedCount, catalog.entries.size)
        if (!DistributionChannel.isPlayDistribution) {
            assertFalse(registry.sources.value.any { it.id == "audiobookbay" })
        }
        catalog.entries.forEach { entry ->
            if (entry.id !in OPTIONAL_BUNDLED_SOURCES) {
                assertTrue("Missing ${entry.id}: ${registry.loadProblems}", registry.sources.value.any { it.id == entry.id && !it.builtIn })
            }
            val json = context.assets.open(bundledPackageAssetPath(entry.packageUrl)).bufferedReader().use { it.readText() }
            Marketplace.verify(json, entry)
            assertTrue("catalog.search" in registry.preview(json).capabilities)
        }
        val id = "org.openlibrary.metadata"
        val json = context.assets.open("plugins/openlibrary-metadata.source.json").bufferedReader().use { it.readText() }
        try {
            registry.remove(id)
            assertFalse(SourceRegistry(context).sources.value.any { it.id == id })
            registry.install(json)
            assertTrue(SourceRegistry(context).sources.value.any { it.id == id })
        } finally { registry.install(json) }
        assertTrue(registry.sources.value.any { it.id == id })
    }
}
