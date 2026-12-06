package app.mybooks.data

import android.content.Context
import android.util.AtomicFile
import app.mybooks.recommendations.LootTableImport
import app.mybooks.recommendations.SeriesCatalog
import app.mybooks.recommendations.SeriesPicks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** User-requested catalog download; tiers and scoring stay local and separate from book feedback. */
class SeriesPicksRepository(context: Context) {
    private val app = context.applicationContext
    private val prefs by lazy { app.getSharedPreferences("series_picks", Context.MODE_PRIVATE) }
    private val file get() = AtomicFile(File(app.filesDir, "series-picks-${LootTableImport.VERSION}.json"))
    private val mutableRanks = MutableStateFlow<Map<String, Int>>(emptyMap())
    val ranks = mutableRanks.asStateFlow()
    private val mutex = Mutex()
    private var index: SeriesPicks? = null

    /** No network unless the listener explicitly chooses Load catalog. */
    suspend fun load(download: Boolean = false): SeriesPicks? = withContext(Dispatchers.IO) { mutex.withLock {
        index ?: run {
            val cached = runCatching { Json.decodeFromString<SeriesCatalog>(file.readFully().decodeToString()) }.getOrNull()
            val data = cached ?: if (download) downloadCatalog().also { store(it) } else return@withLock null
            SeriesPicks(data).also { loaded ->
                mutableRanks.value = prefs.all.mapNotNull { (key, value) ->
                    (value as? Int)?.takeIf { it in 0..5 && key in loaded.works }?.let { key to it }
                }.toMap()
                index = loaded
            }
        }
    } }

    private fun store(data: SeriesCatalog) {
        val atomic = file
        val stream = atomic.startWrite()
        try { stream.write(Json.encodeToString(data).toByteArray()); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
    }

    private fun downloadCatalog(): SeriesCatalog {
        val client = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).build()
        val bytes = client.newCall(Request.Builder().url(LootTableImport.URL).build()).execute().use { response ->
            check(response.isSuccessful) { "Catalog download failed" }
            val body = checkNotNull(response.body)
            require(body.contentLength() <= 6_000_000)
            body.byteStream().use { input ->
                val result = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val size = input.read(chunk)
                    if (size == -1) break
                    require(result.size() + size <= 6_000_000) { "Catalog is too large" }
                    result.write(chunk, 0, size)
                }
                result.toByteArray()
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(digest == LootTableImport.SHA256) { "Catalog version could not be verified" }
        return LootTableImport.parse(bytes.decodeToString())
    }

    suspend fun rate(id: String, tier: Int?) = withContext(Dispatchers.IO) { mutex.withLock {
        require(index?.works?.containsKey(id) == true)
        require(tier == null || tier in 0..5)
        val edit = prefs.edit()
        if (tier == null) edit.remove(id) else edit.putInt(id, tier)
        check(edit.commit()) { "Your ranking could not be saved" }
        mutableRanks.value = if (tier == null) mutableRanks.value - id else mutableRanks.value + (id to tier)
    } }
}
