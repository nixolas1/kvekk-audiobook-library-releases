package app.mybooks.sources.plugins

import app.mybooks.sources.AcquisitionPlanner
import app.mybooks.sources.AudioKinds
import app.mybooks.sources.JsonPath
import app.mybooks.sources.SourceException
import app.mybooks.sources.TextSanitizer
import app.mybooks.sources.TransferItem
import app.mybooks.sources.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `details` block: one GET (URL template over `{id}`) whose JSON maps onto catalog fields. */
internal class DetailSpec(val url: UrlTemplate, val mapping: RecordMapping) {
    companion object {
        private val KEYS = setOf("url", "fields", "vars", "templates", "extract")

        fun parse(block: JsonObject, hosts: Set<String>): DetailSpec {
            block.keys.firstOrNull { it !in KEYS }?.let { bad("details.$it is not a known key") }
            val url = UrlTemplate.parse(block.str("url") ?: bad("details.url must be a string"), hosts, setOf("id"), "details.url")
            return DetailSpec(url, RecordMapping.parse(block, "details", hosts, requireIdAndTitle = false))
        }
    }
}

/**
 * `acquisition` block. `type: "files"` selects HTTP audio files from a JSON listing and returns them
 * as a ready plan (optionally falling back to [external]); `type: "external"` only points at the
 * source's own product page.
 */
internal class AcquisitionSpec(val files: FileSpec?, val external: ExternalSpec?) {
    companion object {
        private val COMMON = setOf("type", "externalUrl", "label")
        private val FILE_KEYS = COMMON + setOf("url", "filesPath", "filters", "formatPreference", "fileFields", "fileUrl", "sort", "maxFiles")

        fun parse(block: JsonObject, hosts: Set<String>, detailsUrl: UrlTemplate?): AcquisitionSpec {
            val type = block.str("type") ?: bad("acquisition.type must be \"files\" or \"external\"")
            val allowed = when (type) {
                "files" -> FILE_KEYS
                "external" -> COMMON
                else -> bad("acquisition.type must be \"files\" or \"external\"")
            }
            block.keys.firstOrNull { it !in allowed }?.let { bad("acquisition.$it is not valid for type \"$type\"") }
            val external = block.str("externalUrl")?.let {
                val label = TextSanitizer.line(block.str("label"), 60).ifEmpty { "Open on the source's website" }
                ExternalSpec(UrlTemplate.parse(it, hosts, setOf("id"), "acquisition.externalUrl"), label)
            }
            if (type == "external") return AcquisitionSpec(null, external ?: bad("acquisition.externalUrl is required for type \"external\""))
            return AcquisitionSpec(FileSpec.parse(block, hosts, detailsUrl), external)
        }
    }
}

internal class ExternalSpec(val url: UrlTemplate, val label: String)

internal class FileSpec private constructor(
    /** Null: reuse `details.url`. */
    val url: UrlTemplate?,
    private val filesPath: JsonPath,
    private val filters: List<Filter>,
    private val preference: Preference?,
    private val fields: Map<String, List<JsonPath>>,
    private val fileUrl: UrlTemplate,
    private val sortByName: Boolean,
    private val maxFiles: Int,
) {
    class Filter(val path: JsonPath, val equals: Set<String>)
    class Preference(val path: JsonPath, val order: List<String>)

    /**
     * Audio files in [root], as validated HTTP items for [bookId]. Selection is exact-match filters
     * then at most one format (the first of the preference list that has files), so renditions of
     * the same track are never mixed. Returns null if more than [maxFiles] files match.
     */
    fun items(root: JsonElement, sourceId: String, bookId: String, hosts: Set<String>): List<TransferItem.HttpFile>? {
        var selected = filesPath.select(root).flatMap { if (it is JsonArray) it else listOf(it) }
            .filterIsInstance<JsonObject>()
            .filter { f -> filters.all { flt -> flt.path.strings(f).any { it in flt.equals } } }
        preference?.let { p ->
            val byFormat = selected.groupBy { p.path.strings(it).firstOrNull() }
            selected = p.order.firstNotNullOfOrNull { byFormat[it] }.orEmpty()
        }
        if (selected.size > maxFiles) return null
        fun field(f: JsonObject, name: String) = fields[name]?.firstNotNullOfOrNull { it.strings(f).firstOrNull() }
        if (sortByName) selected = selected.sortedWith { a, b -> naturalCompare(field(a, "name").orEmpty(), field(b, "name").orEmpty()) }

        val seen = HashSet<String>()
        return selected.mapNotNull { f ->
            val name = field(f, "name")
            val url = fileUrl.expand(hosts) { v -> if (v == "id") bookId else field(f, v) } ?: return@mapNotNull null
            val valid = AcquisitionPlanner.validateReference(url, AudioKinds.HTTP, hosts)?.first ?: return@mapNotNull null
            if (!seen.add(valid)) return@mapNotNull null
            TransferItem.HttpFile(
                sourceId = sourceId,
                url = valid,
                displayName = TextSanitizer.line(field(f, "title") ?: name?.substringAfterLast('/'), 200).ifEmpty { null },
                expectedBytes = Values.nonNegative(field(f, "size"), MAX_FILE_BYTES).takeIf { it > 0 },
            )
        }
    }

    companion object {
        const val MAX_FILES_LIMIT = 500
        const val DEFAULT_MAX_FILES = 300
        private const val MAX_FILE_BYTES = 1L shl 40
        private val FILE_FIELDS = setOf("name", "title", "size")

        fun parse(block: JsonObject, hosts: Set<String>, detailsUrl: UrlTemplate?): FileSpec {
            val url = block.str("url")?.let { UrlTemplate.parse(it, hosts, setOf("id"), "acquisition.url") }
            if (url == null && detailsUrl == null) bad("acquisition.url is required when there is no details block")
            val filesPath = JsonPath.parse(block.str("filesPath").orEmpty(), "acquisition.filesPath")

            val filters = (block["filters"] as? JsonArray ?: if (block["filters"] == null) JsonArray(emptyList()) else bad("acquisition.filters must be an array"))
                .also { if (it.size > 4) bad("acquisition.filters allows at most 4 entries") }
                .map { e ->
                    val o = e as? JsonObject ?: bad("acquisition.filters entries must be objects")
                    o.keys.firstOrNull { it !in setOf("path", "equals") }?.let { bad("acquisition.filters.$it is not a known key") }
                    FileSpec.Filter(JsonPath.parse(o.str("path") ?: bad("acquisition.filters.path is required"), "acquisition.filters.path"), strings(o["equals"], "acquisition.filters.equals").toSet())
                }

            val preference = (block["formatPreference"] as? JsonObject)?.let { o ->
                o.keys.firstOrNull { it !in setOf("path", "order") }?.let { bad("acquisition.formatPreference.$it is not a known key") }
                Preference(JsonPath.parse(o.str("path") ?: bad("acquisition.formatPreference.path is required"), "acquisition.formatPreference.path"), strings(o["order"], "acquisition.formatPreference.order"))
            }
            if (block["formatPreference"] != null && preference == null) bad("acquisition.formatPreference must be an object")

            val rawFields = block["fileFields"] as? JsonObject ?: bad("acquisition.fileFields must be an object")
            rawFields.keys.firstOrNull { it !in FILE_FIELDS }?.let { bad("unknown file field '$it'; allowed: ${FILE_FIELDS.sorted().joinToString()}") }
            val fields = RecordMapping.pathMap(rawFields, "acquisition.fileFields")
            if ("name" !in fields) bad("acquisition.fileFields must map name")

            val fileUrl = UrlTemplate.parse(block.str("fileUrl") ?: bad("acquisition.fileUrl must be a string"), hosts, fields.keys + "id", "acquisition.fileUrl")
            val sort = block.str("sort") ?: "document"
            if (sort != "document" && sort != "name") bad("acquisition.sort must be \"document\" or \"name\"")
            val max = (block["maxFiles"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: if (block["maxFiles"] == null) DEFAULT_MAX_FILES else bad("acquisition.maxFiles must be an integer")
            if (max !in 1..MAX_FILES_LIMIT) bad("acquisition.maxFiles must be 1..$MAX_FILES_LIMIT")
            return FileSpec(url, filesPath, filters, preference, fields, fileUrl, sort == "name", max)
        }

        private fun strings(e: JsonElement?, what: String): List<String> {
            val list = (e as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: bad("$what entries must be strings") }
                ?: bad("$what must be an array of strings")
            if (list.isEmpty() || list.size > 10) bad("$what needs 1..10 entries")
            return list
        }

        /** Compares digit runs numerically so `track2` sorts before `track10`. */
        fun naturalCompare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                if (a[i].isDigit() && b[j].isDigit()) {
                    var ie = i
                    while (ie < a.length && a[ie].isDigit()) ie++
                    var je = j
                    while (je < b.length && b[je].isDigit()) je++
                    val x = a.substring(i, ie).trimStart('0')
                    val y = b.substring(j, je).trimStart('0')
                    val c = if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
                    if (c != 0) return c
                    i = ie
                    j = je
                } else {
                    if (a[i] != b[j]) return a[i].compareTo(b[j])
                    i++
                    j++
                }
            }
            return (a.length - i).compareTo(b.length - j)
        }
    }
}

private fun bad(reason: String): Nothing = throw SourceException.InvalidPackage(reason)
