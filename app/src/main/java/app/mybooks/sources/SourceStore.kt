package app.mybooks.sources

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Registry logic over a directory of installed package JSON files. Android-free so it is unit
 * testable; [SourceRegistry] wraps it with a filesDir location.
 */
class SourceStore(private val dir: File, private val fetcher: HttpFetcher, extraBuiltIns: List<CatalogSource> = emptyList(),
    private val bundledPackages: List<String>? = null,
    private val packageFactory: (String) -> CatalogSource = { DeclarativeSource(SourcePackage.parse(it), fetcher) },
) {
    private val lock = Any()
    private val builtIns = (listOf(AudiobookDbSource(fetcher)) + extraBuiltIns).associateBy { it.info.id }
    private val protectedIds = builtIns.keys + setOf("audible.owned")
    private val installed = LinkedHashMap<String, CatalogSource>()
    /** Where each installed package came from (see [ORIGIN_BUNDLED] etc.). Missing entries read as [ORIGIN_UNKNOWN]. */
    private val origins = LinkedHashMap<String, String>()

    /** Files that failed to load (id/file name to reason); the files are left on disk untouched. */
    val loadProblems = mutableListOf<String>()

    private val _list = kotlinx.coroutines.flow.MutableStateFlow<List<SourceInfo>>(emptyList())
    val sources: kotlinx.coroutines.flow.StateFlow<List<SourceInfo>> get() = _list

    init {
        // Restricted distributions never parse cached packages, even if they use a shipped id.
        // Keep their files untouched so returning to the direct distribution preserves sources.
        bundledPackages?.forEach { json ->
            val source = checkedPackage(json)
            require(source.info.id !in protectedIds) { "Bundled source replaces a native provider" }
            installed[source.info.id] = source
            origins[source.info.id] = ORIGIN_BUNDLED
        }
        if (bundledPackages == null) dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) }?.sortedBy { it.name }?.forEach { f ->
            try {
                // Retire the adapter only. Saved books, listening state and audio live elsewhere.
                if (f.name == fileName(RETIRED_GUILD_ID)) return@forEach
                if (f.length() > SourcePackage.MAX_PACKAGE_BYTES) throw SourceException.InvalidPackage("file too large")
                val source = packageFactory(f.readText())
                val pkg = source.info
                if (pkg.id == RETIRED_GUILD_ID) return@forEach
                if (pkg.id in protectedIds) throw SourceException.ProtectedSource(pkg.id)
                if (fileName(pkg.id) != f.name) throw SourceException.InvalidPackage("file name does not match id")
                installed[pkg.id] = source
            } catch (e: Exception) {
                loadProblems += "${f.name}: ${e.message}"
            }
        }
        if (bundledPackages == null) loadOrigins()
        publish()
    }

    private fun originsFile() = File(dir, ORIGINS_FILE)

    private fun loadOrigins() {
        val f = originsFile()
        if (!f.isFile || f.length() > 64 * 1024) return
        runCatching {
            app.mybooks.sources.SourceJson.parse(f.readText()).jsonObject.forEach { (id, v) ->
                val o = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (o != null && o.length <= 600) origins[id] = o
            }
        }
    }

    private fun saveOrigins() {
        val tmp = File(dir, ORIGINS_FILE + ".tmp")
        try {
            tmp.writeText(JsonObject(origins.mapValues { JsonPrimitive(it.value) }).toString())
            if (!tmp.renameTo(originsFile())) throw IOException("Cannot write $ORIGINS_FILE")
        } finally {
            tmp.delete()
        }
    }

    /** Origin of an installed (non built-in) package, [ORIGIN_UNKNOWN] when none was recorded; null if not installed. */
    fun originOf(id: String): String? = synchronized(lock) { if (id in installed) origins[id] ?: ORIGIN_UNKNOWN else null }

    /** What installing [json] would replace, or null when its id is not installed. */
    fun replacementOf(json: String): InstalledSummary? {
        val id = checkedPackage(json).info.id
        return synchronized(lock) {
            val source = installed[id] ?: return null
            val version = runCatching {
                app.mybooks.sources.SourceJson.parse(if (bundledPackages != null) json else File(dir, fileName(id)).readText()).jsonObject["version"]?.jsonPrimitive?.content
            }.getOrNull().orEmpty()
            InstalledSummary(id, source.info.name, version, origins[id] ?: ORIGIN_UNKNOWN)
        }
    }

    private fun checkedPackage(json: String): CatalogSource {
        if (bundledPackages != null && json !in bundledPackages) {
            throw SourceException.InvalidPackage("Only sources included with this app are available.")
        }
        return packageFactory(json).also {
            if (it.info.id == RETIRED_GUILD_ID) throw SourceException.InvalidPackage("This source is no longer supported.")
        }
    }

    fun preview(json: String): SourcePermissions = checkedPackage(json).permissions

    fun install(json: String, origin: String = ORIGIN_UNKNOWN): SourceInfo {
        val source = checkedPackage(json)
        val pkg = source.info
        synchronized(lock) {
            if (bundledPackages != null) return pkg
            if (pkg.id in protectedIds) throw SourceException.ProtectedSource(pkg.id)
            if (installed.size >= MAX_INSTALLED && pkg.id !in installed) {
                throw SourceException.InvalidPackage("too many sources installed (max $MAX_INSTALLED)")
            }
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.path}")
            val target = File(dir, fileName(pkg.id))
            val tmp = File(dir, target.name + ".tmp")
            try {
                tmp.writeText(json)
                if (!tmp.renameTo(target)) throw IOException("Cannot write ${target.name}")
            } finally {
                tmp.delete()
            }
            installed[pkg.id] = source
            origins[pkg.id] = origin.take(600)
            runCatching { saveOrigins() }
            publish()
        }
        return pkg
    }

    fun remove(id: String) {
        synchronized(lock) {
            if (bundledPackages != null || id in protectedIds) throw SourceException.ProtectedSource(id)
            if (id !in installed) throw SourceException.SourceNotFound(id)
            val file = File(dir, fileName(id))
            if (file.exists() && !file.delete()) throw IOException("Cannot remove the source package. Try again.")
            installed.remove(id)
            if (origins.remove(id) != null) runCatching { saveOrigins() }
            publish()
        }
    }

    fun source(id: String): CatalogSource = synchronized(lock) {
        builtIns[id] ?: installed[id] ?: throw SourceException.SourceNotFound(id)
    }

    fun allSources(): List<CatalogSource> = synchronized(lock) { builtIns.values.toList() + installed.values.toList() }

    suspend fun search(query: String, sourceId: String): List<CatalogBook> = source(sourceId).search(query).map { it.normalizedMetadata() }

    fun refreshInfo() = synchronized(lock) { publish() }

    private fun publish() {
        _list.value = builtIns.values.map { it.info } + installed.values.map { it.info }
    }

    companion object {
        internal const val RETIRED_GUILD_ID = "com.audiobookguild.store"
        const val EXT = ".source.json"
        private const val ORIGINS_FILE = "origins.json"
        const val ORIGIN_UNKNOWN = "unknown"
        const val ORIGIN_BUNDLED = "bundled"
        const val ORIGIN_FILE = "file"
        fun catalogOrigin(packageUrl: String) = "catalog:$packageUrl"
        fun linkOrigin(url: String) = "url:$url"
        /** Short human description of an origin for the install notice. */
        fun originLabel(origin: String): String = when {
            origin == ORIGIN_BUNDLED -> "the bundled catalog"
            origin == ORIGIN_FILE -> "a local file"
            origin.startsWith("catalog:") -> "catalog " + origin.removePrefix("catalog:").substringBefore('?')
            origin.startsWith("url:") -> "link " + origin.removePrefix("url:").substringBefore('?')
            else -> "an unknown origin"
        }
        const val MAX_INSTALLED = 32
        // Ids are validated by SourcePackage to [a-z0-9._-]; no path separators can occur.
        fun fileName(id: String) = id + EXT
    }
}

class InstalledSummary(val id: String, val name: String, val version: String, val origin: String)
