package app.mybooks.sources.soulseek

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Thread-safe atomic JSON cache for grouped Soulseek offers and pinned active download offers. */
class SoulseekOfferStore(
    private val dir: File,
    private val maxRecent: Int = 200,
    private val loadAsync: Boolean = true,
) {
    private val lock = Any()
    private val file = File(dir, "offers.json")
    private val offers = LinkedHashMap<String, SoulseekOffer>()
    private val pinned = LinkedHashSet<String>()

    private val loaded = CompletableDeferred<Unit>()
    init {
        require(maxRecent in 1..SoulseekLimits.MAX_OFFERS) { "Invalid recent offer limit" }
        if (loadAsync) CoroutineScope(Dispatchers.IO).launch { try { load() } finally { loaded.complete(Unit) } }
        else { load(); loaded.complete(Unit) }
    }
    suspend fun awaitLoaded() { loaded.await() }


    fun putAll(items: List<SoulseekOffer>) = synchronized(lock) {
        if (items.isEmpty()) return@synchronized
        for (item in items.take(SoulseekLimits.MAX_OFFERS)) {
            if (!SoulseekLimits.validOffer(item)) continue
            val previous = offers.remove(item.id)
            offers[item.id] = item
            pruneLocked()
            if (storeBytes() > SoulseekLimits.MAX_STORE_BYTES - 64 * 1024) {
                offers.remove(item.id)
                if (previous != null) offers[item.id] = previous
            }
        }
        pruneLocked()
        persistLocked()
    }

    fun get(offerId: String): SoulseekOffer? = synchronized(lock) {
        offers[offerId]
    }

    fun pin(offerId: String) = synchronized(lock) {
        if (offerId in offers && pinned.size < SoulseekLimits.MAX_OFFERS && pinned.add(offerId)) {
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
        if (unpinnedCount <= maxRecent && offers.size <= SoulseekLimits.MAX_OFFERS) return
        val iterator = offers.entries.iterator()
        while (iterator.hasNext() && (unpinnedCount > maxRecent || offers.size > SoulseekLimits.MAX_OFFERS)) {
            val entry = iterator.next()
            if (entry.key !in pinned) {
                iterator.remove()
                unpinnedCount--
            }
        }
    }

    private fun load() {
        if (!file.isFile || file.length() > SoulseekLimits.MAX_STORE_BYTES) return
        runCatching {
            // Reading is bounded independently of a concurrent replacement of the cache file.
            val bytes = file.inputStream().use { input ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (out.size() <= SoulseekLimits.MAX_STORE_BYTES) {
                    val count = input.read(chunk, 0, minOf(chunk.size, SoulseekLimits.MAX_STORE_BYTES + 1 - out.size()))
                    if (count <= 0) break
                    out.write(chunk, 0, count)
                }
                out.toByteArray()
            }
            if (bytes.size > SoulseekLimits.MAX_STORE_BYTES) return
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            val restored = LinkedHashMap<String, SoulseekOffer>()
            var restoredBytes = 0
            val arr = root.optJSONArray("offers")
            for (i in 0 until minOf(arr?.length() ?: 0, SoulseekLimits.MAX_OFFERS)) {
                val offer = arr?.optJSONObject(i)?.let(::decodeOffer) ?: continue
                if (SoulseekLimits.validOffer(offer)) {
                    val size = encodeOffer(offer).toString().toByteArray(Charsets.UTF_8).size
                    if (restoredBytes + size <= SoulseekLimits.MAX_STORE_BYTES - 64 * 1024) {
                        restored[offer.id] = offer
                        restoredBytes += size
                    }
                }
            }
            val restoredPins = root.optJSONArray("pinned")
            synchronized(lock) {
                for ((id, offer) in restored) if (id !in offers) offers[id] = offer
                for (i in 0 until minOf(restoredPins?.length() ?: 0, SoulseekLimits.MAX_OFFERS)) {
                    restoredPins?.optString(i)?.takeIf { it in offers }?.let { pinned.add(it) }
                }
                pruneLocked()
            }
        }
    }

    private fun storeBytes(): Int = offers.values.sumOf { encodeOffer(it).toString().toByteArray(Charsets.UTF_8).size }

    private fun persistLocked() {
        if (!dir.exists()) dir.mkdirs()
        val root = JSONObject()
            .put("version", 1)
            .put("pinned", JSONArray().apply { pinned.forEach { put(it) } })
            .put("offers", JSONArray().apply { offers.values.forEach { put(encodeOffer(it)) } })
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= SoulseekLimits.MAX_STORE_BYTES) { "Soulseek cache budget exceeded" }
        val tmp = File(dir, "offers.json.tmp")
        tmp.writeBytes(bytes)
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
        if (filesArr.length() !in 1..SoulseekLimits.MAX_FILES) return null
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
