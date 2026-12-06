package app.mybooks.sources.soulseek

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Thread-safe atomic JSON cache for grouped Soulseek offers and pinned active download offers. */
class SoulseekOfferStore(
    private val dir: File,
    private val maxRecent: Int = 200,
) {
    private val lock = Any()
    private val file = File(dir, "offers.json")
    private val offers = LinkedHashMap<String, SoulseekOffer>()
    private val pinned = LinkedHashSet<String>()

    init {
        require(maxRecent >= 1) { "maxRecent must be positive" }
        load()
    }

    fun putAll(items: List<SoulseekOffer>) = synchronized(lock) {
        if (items.isEmpty()) return@synchronized
        for (item in items) {
            offers.remove(item.id)
            offers[item.id] = item
        }
        pruneLocked()
        persistLocked()
    }

    fun get(offerId: String): SoulseekOffer? = synchronized(lock) {
        offers[offerId]
    }

    fun pin(offerId: String) = synchronized(lock) {
        if (pinned.add(offerId)) {
            persistLocked()
        }
    }

    fun unpin(offerId: String) = synchronized(lock) {
        if (pinned.remove(offerId)) {
            pruneLocked()
            persistLocked()
        }
    }

    fun isPinned(offerId: String): Boolean = synchronized(lock) {
        offerId in pinned
    }

    fun all(): List<SoulseekOffer> = synchronized(lock) {
        offers.values.toList()
    }

    private fun pruneLocked() {
        var unpinnedCount = offers.keys.count { it !in pinned }
        if (unpinnedCount <= maxRecent) return
        val iterator = offers.entries.iterator()
        while (iterator.hasNext() && unpinnedCount > maxRecent) {
            val entry = iterator.next()
            if (entry.key !in pinned) {
                iterator.remove()
                unpinnedCount--
            }
        }
    }

    private fun load() = synchronized(lock) {
        if (!file.isFile) return@synchronized
        runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val pinnedArray = root.optJSONArray("pinned")
            if (pinnedArray != null) {
                for (i in 0 until pinnedArray.length()) {
                    val id = pinnedArray.optString(i)
                    if (id.isNotBlank()) pinned += id
                }
            }
            val offersArray = root.optJSONArray("offers")
            if (offersArray != null) {
                for (i in 0 until offersArray.length()) {
                    val obj = offersArray.optJSONObject(i) ?: continue
                    val decoded = decodeOffer(obj) ?: continue
                    offers[decoded.id] = decoded
                }
            }
        }
    }

    private fun persistLocked() {
        if (!dir.exists()) dir.mkdirs()
        val root = JSONObject()
            .put("version", 1)
            .put("pinned", JSONArray().apply { pinned.forEach { put(it) } })
            .put("offers", JSONArray().apply { offers.values.forEach { put(encodeOffer(it)) } })
        val tmp = File(dir, "offers.json.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (file.exists()) file.delete()
                tmp.renameTo(file)
            }
        }
    }

    private fun encodeOffer(offer: SoulseekOffer): JSONObject = JSONObject()
        .put("id", offer.id)
        .put("username", offer.username)
        .put("folderPath", offer.folderPath)
        .put("folderLabel", offer.folderLabel)
        .put("inferredTitle", offer.inferredTitle)
        .put("inferredAuthor", offer.inferredAuthor)
        .put("format", offer.format)
        .put("bitrateKbps", offer.bitrateKbps ?: JSONObject.NULL)
        .put("totalBytes", offer.totalBytes)
        .put("totalDurationMs", offer.totalDurationMs)
        .put("slotAvailable", offer.slotAvailable)
        .put("uploadSpeedBytesPerSec", offer.uploadSpeedBytesPerSec)
        .put("queueLength", offer.queueLength)
        .put("abridged", offer.abridged)
        .put("files", JSONArray().apply {
            offer.files.forEach { f ->
                put(
                    JSONObject()
                        .put("remotePath", f.remotePath)
                        .put("fileName", f.fileName)
                        .put("sizeBytes", f.sizeBytes)
                        .put("bitrateKbps", f.bitrateKbps ?: JSONObject.NULL)
                        .put("durationSeconds", f.durationSeconds ?: JSONObject.NULL),
                )
            }
        })

    private fun decodeOffer(obj: JSONObject): SoulseekOffer? {
        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
        val username = obj.optString("username").takeIf { it.isNotBlank() } ?: return null
        val filesArr = obj.optJSONArray("files") ?: return null
        val files = ArrayList<SoulseekRemoteFile>(filesArr.length())
        for (i in 0 until filesArr.length()) {
            val f = filesArr.optJSONObject(i) ?: continue
            val remotePath = f.optString("remotePath").takeIf { it.isNotBlank() } ?: continue
            val fileName = f.optString("fileName").takeIf { it.isNotBlank() } ?: continue
            files += SoulseekRemoteFile(
                remotePath = remotePath,
                fileName = fileName,
                sizeBytes = f.optLong("sizeBytes", 0L).coerceAtLeast(0L),
                bitrateKbps = if (f.isNull("bitrateKbps")) null else f.optInt("bitrateKbps").takeIf { it > 0 },
                durationSeconds = if (f.isNull("durationSeconds")) null else f.optInt("durationSeconds").takeIf { it > 0 },
            )
        }
        if (files.isEmpty()) return null
        return SoulseekOffer(
            id = id,
            username = username,
            folderPath = obj.optString("folderPath"),
            folderLabel = obj.optString("folderLabel"),
            inferredTitle = obj.optString("inferredTitle"),
            inferredAuthor = obj.optString("inferredAuthor"),
            format = obj.optString("format"),
            bitrateKbps = if (obj.isNull("bitrateKbps")) null else obj.optInt("bitrateKbps").takeIf { it > 0 },
            totalBytes = obj.optLong("totalBytes", 0L).coerceAtLeast(0L),
            totalDurationMs = obj.optLong("totalDurationMs", 0L).coerceAtLeast(0L),
            slotAvailable = obj.optBoolean("slotAvailable", false),
            uploadSpeedBytesPerSec = obj.optLong("uploadSpeedBytesPerSec", 0L).coerceAtLeast(0L),
            queueLength = obj.optInt("queueLength", 0).coerceAtLeast(0),
            files = files,
            abridged = obj.optBoolean("abridged", false),
        )
    }
}
