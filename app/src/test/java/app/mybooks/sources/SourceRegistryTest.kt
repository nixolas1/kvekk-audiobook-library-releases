package app.mybooks.sources

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import app.mybooks.sources.libby.LibbyCard
import app.mybooks.sources.marketplace.Marketplace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

class SourceRegistryTest {
    /** Minimal in-memory SharedPreferences standing in for the platform store. */
    private class MemoryPrefs(val values: MutableMap<String, Any> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values
        override fun getString(k: String, d: String?) = values[k] as? String ?: d
        override fun getStringSet(k: String, d: MutableSet<String>?) = values[k] as? MutableSet<String> ?: d
        override fun getInt(k: String, d: Int) = values[k] as? Int ?: d
        override fun getLong(k: String, d: Long) = values[k] as? Long ?: d
        override fun getFloat(k: String, d: Float) = values[k] as? Float ?: d
        override fun getBoolean(k: String, d: Boolean) = values[k] as? Boolean ?: d
        override fun contains(k: String) = k in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any>()
            override fun putString(k: String, v: String?) = apply { pending[k] = v ?: "" }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { if (v != null) pending[k] = v }
            override fun putInt(k: String, v: Int) = apply { pending[k] = v }
            override fun putLong(k: String, v: Long) = apply { pending[k] = v }
            override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
            override fun remove(k: String) = apply { values.remove(k) }
            override fun clear() = apply { values.clear() }
            override fun commit(): Boolean { values.putAll(pending); return true }
            override fun apply() { values.putAll(pending) }
        }
    }

    private fun registry(prefs: MemoryPrefs): SourceRegistry {
        val files = Files.createTempDirectory("kvekk-source-registry").toFile()
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
            override fun getFilesDir(): File = files
            override fun getNoBackupFilesDir(): File = files
            override fun getAssets(): AssetManager = throw IOException("No assets in this test")
        }
        return SourceRegistry(context)
    }

    private fun card(id: String, key: String, name: String) =
        LibbyCard(cardId = id, cardName = "Card $id", libraryKey = key, libraryName = name, websiteId = null)

    @Test fun `a deliberately removed library stays removed when its card syncs again`() {
        val prefs = MemoryPrefs(mutableMapOf(
            "libraries" to """[{"key":"deichman","name":"Deichman","location":"Oslo"},{"key":"oakville","name":"Oakville","location":""}]""",
        ))
        val registry = registry(prefs)

        registry.removeLibbyLibrary("oakville")
        assertEquals(listOf("deichman"), registry.libbyLibraries.value.map { it.key })

        registry.syncConnectedLibbyLibraries(listOf(card("1", "deichman", "Deichman"), card("2", "oakville", "Oakville")))
        assertEquals(listOf("deichman"), registry.libbyLibraries.value.map { it.key })
    }

    @Test fun `sync still adds newly connected card libraries`() {
        val prefs = MemoryPrefs(mutableMapOf(
            "libraries" to """[{"key":"deichman","name":"Deichman","location":"Oslo"}]""",
        ))
        val registry = registry(prefs)

        registry.syncConnectedLibbyLibraries(listOf(card("1", "deichman", "Deichman"), card("2", "mpl", "Moreton Bay")))
        assertEquals(listOf("deichman", "mpl"), registry.libbyLibraries.value.map { it.key })
    }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun `bundledPackageAssetPath accepts both root and marketplace catalog bases`() {
        assertEquals("plugins/librivox-archive.source.json", bundledPackageAssetPath(
            "https://raw.githubusercontent.com/nixolas1/myaudiobooks-sources/main/plugins/librivox-archive.source.json",
        ))
        assertEquals("plugins/librivox-archive.source.json", bundledPackageAssetPath(
            "https://raw.githubusercontent.com/nixolas1/kvekk-audiobook-library-releases/main/marketplace/plugins/librivox-archive.source.json",
        ))
    }

    @Test fun `installBundledMarketplace skips optional audiobookbay on fresh install while installing ordinary sources`() {
        val abbJson = """{"id":"audiobookbay","name":"AudiobookBay","version":"1.1.0","protocolVersion":1,"execution":"declarative-html","capabilities":["catalog.search"],"domains":["audiobookbay.lu"],"search":{"url":"https://audiobookbay.lu/?s={query}","item":"div.post","fields":{"id":{"selector":"a","attr":"href"},"title":{"selector":"a"}}},"detail":{"magnet":"a[href^=magnet:]"}}"""
        val libJson = """{"id":"org.openlibrary.metadata","name":"Open Library","version":"1.0.0","protocolVersion":1,"execution":"declarative-json","capabilities":["catalog.search","acquisition.resolve"],"domains":["openlibrary.org"],"baseUrl":"https://openlibrary.org/","authentication":{"type":"none"},"search":{"url":"https://openlibrary.org/search.json?q={query}","resultsPath":"docs","fields":{"id":"key","title":"title"}},"acquisition":{"type":"external","externalUrl":"https://openlibrary.org/{id:path}"}}"""
        val catalogJson = """
            {"catalogVersion":1,"name":"Kvekk sources","plugins":[
              {"id":"audiobookbay","name":"AudiobookBay","description":"Community index","version":"1.1.0","kind":"Torrent downloads","package":"plugins/audiobookbay.source.json","sha256":"${sha256(abbJson)}"},
              {"id":"org.openlibrary.metadata","name":"Open Library","description":"Metadata","version":"1.0.0","kind":"Metadata only","package":"plugins/openlibrary-metadata.source.json","sha256":"${sha256(libJson)}"}
            ]}
        """.trimIndent()
        val assets = mapOf(
            "marketplace.json" to catalogJson,
            "plugins/audiobookbay.source.json" to abbJson,
            "plugins/openlibrary-metadata.source.json" to libJson,
        )
        val dir = Files.createTempDirectory("kvekk-bundled-fresh").toFile()
        val prefs = MemoryPrefs()
        val selectionPrefs = MemoryPrefs()
        val store = SourceStore(dir, HttpFetcher { _, _ -> FetchResult(200, "") }) { json ->
            if ("\"declarative-html\"" in json) {
                object : CatalogSource {
                    override val info = SourceInfo("audiobookbay", "AudiobookBay", "", false)
                    override val permissions = SourcePermissions(listOf("audiobookbay.lu"), listOf("catalog.search"))
                    override suspend fun search(query: String) = emptyList<CatalogBook>()
                }
            } else {
                DeclarativeSource(SourcePackage.parse(json), HttpFetcher { _, _ -> FetchResult(200, "") })
            }
        }
        installBundledMarketplace(
            readAsset = { path -> assets.getValue(path) },
            dir = dir,
            store = store,
            prefs = prefs,
            selection = DiscoverySelection(object : android.content.ContextWrapper(null) {}, selectionPrefs),
        )
        assertFalse(store.sources.value.any { it.id == "audiobookbay" })
        assertTrue(store.sources.value.any { it.id == "org.openlibrary.metadata" })
        assertTrue(prefs.getBoolean("audiobookbay", false))
    }
}
