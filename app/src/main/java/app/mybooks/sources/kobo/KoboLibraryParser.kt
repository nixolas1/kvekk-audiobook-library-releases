package app.mybooks.sources.kobo

import app.mybooks.downloads.kobo.KoboBackup
import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Manifest URLs are bearer links. Never include one in diagnostics.
class KoboBackupBook(val id: String, val title: String, val author: String, val manifestUrl: String, val coverUrl: String? = null)

object KoboLibraryParser {
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun read(input: InputStream): List<KoboBackupBook> {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(bytes.size() + n <= MAX_BYTES) { "The Kobo library response exceeds 8 MB." }
            bytes.write(buffer, 0, n)
        }
        val events = try { JSONArray(bytes.toString("UTF-8")) }
            catch (_: JSONException) { throw IllegalArgumentException("Kobo returned an unsupported library response.") }
        val books = mutableMapOf<String, KoboBackupBook>()
        val aliases = mutableMapOf<String, String>()
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            val kind = listOf("DeletedEntitlement", "ChangedEntitlement", "NewEntitlement").firstOrNull(event::has) ?: continue
            val item = event.optJSONObject(kind)
            val meta = item?.optJSONObject("AudiobookMetadata")
            val rights = item?.optJSONObject("AudiobookEntitlement") ?: item?.optJSONObject("BookEntitlement")
            val ids = listOfNotNull(meta, rights, item).flatMap { obj ->
                listOf("RevisionId", "CrossRevisionId", "Id").mapNotNull { obj.string(it) }
            } + listOfNotNull(event.string(kind))
            for (id in ids) books.remove(aliases[id] ?: id)
            if (kind == "DeletedEntitlement" || meta == null || rights == null || item.has("BookSubscriptionEntitlement")) continue
            if (rights.string("Accessibility") != "Full" || listOf("IsRemoved", "IsLocked", "IsBorrowed", "IsSubscription").any { rights.optBoolean(it) }) continue
            val id = meta.string("RevisionId") ?: meta.string("Id") ?: continue
            val title = meta.string("Title") ?: continue
            val urls = meta.optJSONArray("DownloadUrls") ?: meta.optJSONArray("ContentUrls") ?: continue
            val url = (0 until urls.length()).mapNotNull { urls.optJSONObject(it) }.firstNotNullOfOrNull { entry ->
                val drm = listOfNotNull(entry.string("DrmType"), entry.string("DRMType"))
                val format = entry.string("Format").orEmpty() + entry.string("UrlFormat").orEmpty()
                if (drm.any { !it.equals("None", true) } || format.contains("sample", true) || format.contains("preview", true)) null
                else (entry.string("DownloadUrl") ?: entry.string("Url"))?.takeIf { KoboBackup.urlProblem(it, true) == null }
            } ?: continue
            val roles = meta.optJSONArray("ContributorRoles")
            val author = (0 until (roles?.length() ?: 0)).mapNotNull { roles?.optJSONObject(it) }
                .filter { it.string("Role") == "Author" }.mapNotNull { it.string("Name") }.joinToString(", ")
            books[id] = KoboBackupBook(id, title, author, url, coverUrl(meta))
            ids.forEach { aliases[it] = id }
        }
        return books.values.sortedBy { it.title.lowercase() }
    }

    internal fun coverUrl(meta: JSONObject): String? {
        val imageId = (meta.string("CoverImageId") ?: meta.string("ImageId"))?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,120}")) }
        return imageId?.let { "https://cdn.kobo.com/book-images/$it/600/600/False/image.jpg" }
    }

    private fun JSONObject.string(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}
