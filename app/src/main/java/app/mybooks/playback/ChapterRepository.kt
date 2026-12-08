package app.mybooks.playback

import android.content.Context
import android.net.Uri
import app.mybooks.media.NativeAudio
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.MediaInformationSession
import com.arthenica.ffmpegkit.Level
import com.arthenica.ffmpegkit.LogCallback
import com.arthenica.ffmpegkit.LogRedirectionStrategy
import com.arthenica.ffmpegkit.MediaInformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** One playlist item as the chapter loader sees it. */
data class ChapterTrack(val index: Int, val uri: String, val name: String, val durationMs: Long = 0, val sizeBytes: Long = 0, val offlinePackage: Boolean = false, val chapters: List<RawChapter> = emptyList())

/** What a metadata probe read from one file. [durationMs] is the container duration, null when unknown. */
data class ProbeResult(val durationMs: Long?, val chapters: List<RawChapter>)

interface ChapterProbe {
    /** Null when the file could not be read (a transient failure; never cached). */
    suspend fun probe(track: ChapterTrack): ProbeResult?
    /** Current size of the file in bytes, 0 when unknown. Cheap; part of the cache key so replaced files are re-probed. */
    fun currentSize(track: ChapterTrack): Long
}

/**
 * Loads chapter lists for a book. Embedded chapters (M4B/MP4/Matroska/...) are read with a bounded local probe and cached
 * on disk under [cacheDir] (app-private) keyed by track URI, size, duration and acquisition id; entries for replaced files
 * simply stop matching and the oldest entries are pruned. With a null [cacheDir] results are only kept in a small
 * in-memory LRU. Files that cannot be probed (network URIs, offline packages, read failures) fall back to one chapter per file.
 */
class ChapterRepository(
    private val cacheDir: File?,
    private val probe: ChapterProbe,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val memoryEntries: Int = 64,
    private val maxDiskEntries: Int = 300,
    private val maxAgeMs: Long = 180L * 24 * 3600 * 1000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val offlineChapters: (String) -> List<AudioChapter> = { emptyList() },
) {
    private val memory = object : LinkedHashMap<String, ProbeResult>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProbeResult>?) = size > memoryEntries
    }
    private val diskLock = Any()

    /** Chapters of the whole book in playback order. Cancellable; never throws for unreadable metadata. */
    suspend fun load(acquisitionId: String?, tracks: List<ChapterTrack>): List<AudioChapter> = withContext(dispatcher) {
        val all = ArrayList<AudioChapter>()
        for (track in tracks) {
            ensureActive()
            if (track.uri.startsWith("audible-offline:")) {
                val native = offlineChapters(track.uri)
                if (native.isNotEmpty()) {
                    all += native.map { it.copy(trackIndex = track.index) }
                    continue
                }
            }
            val result = if (track.chapters.isNotEmpty()) ProbeResult(track.durationMs, track.chapters) else if (probeable(track)) resultFor(acquisitionId, track) else null
            val duration = result?.durationMs?.takeIf { it > 0 } ?: track.durationMs.takeIf { it > 0 }
            all += ChapterBuilder.forFile(track.index, track.name, duration, result?.chapters.orEmpty())
        }
        ChapterBuilder.assemble(all)
    }

    private fun probeable(track: ChapterTrack) = !track.offlinePackage && (track.uri.startsWith("file:") || track.uri.startsWith("content:"))

    private suspend fun resultFor(acquisitionId: String?, track: ChapterTrack): ProbeResult? {
        val size = runCatching { probe.currentSize(track) }.getOrDefault(0L).takeIf { it > 0 } ?: track.sizeBytes
        val key = cacheKey(acquisitionId, track, size)
        synchronized(memory) { memory[key] }?.let { return it }
        readDisk(key)?.let { hit -> synchronized(memory) { memory[key] = hit }; return hit }
        val fresh = probe.probe(track) ?: return null
        synchronized(memory) { memory[key] = fresh }
        writeDisk(key, fresh)
        return fresh
    }

    internal fun cacheKey(acquisitionId: String?, track: ChapterTrack, size: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$VERSION|${track.uri}|$size|${track.durationMs}|${acquisitionId.orEmpty()}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun entryFile(key: String) = File(cacheDir, "$key.json")

    private fun readDisk(key: String): ProbeResult? {
        if (cacheDir == null) return null
        return synchronized(diskLock) {
            val file = entryFile(key)
            try {
                if (!file.isFile) return@synchronized null
                if (file.length() > MAX_ENTRY_BYTES || clock() - file.lastModified() > maxAgeMs) { file.delete(); return@synchronized null }
                val json = JSONObject(file.readText())
                if (json.getInt("v") != VERSION || json.getString("key") != key) { file.delete(); return@synchronized null }
                val array = json.getJSONArray("chapters")
                if (array.length() > ChapterBuilder.MAX_CHAPTERS_PER_FILE) { file.delete(); return@synchronized null }
                val chapters = (0 until array.length()).map { i ->
                    array.getJSONObject(i).let { RawChapter(it.optString("t", ""), it.getLong("s"), it.optLong("e", -1).takeIf { e -> e >= 0 }) }
                }
                file.setLastModified(clock())
                ProbeResult(json.optLong("d", -1).takeIf { it >= 0 }, chapters)
            } catch (_: Exception) {
                runCatching { file.delete() }
                null
            }
        }
    }

    private fun writeDisk(key: String, result: ProbeResult) {
        val dir = cacheDir ?: return
        synchronized(diskLock) {
            try {
                if (!dir.isDirectory && !dir.mkdirs()) return
                val json = JSONObject().put("v", VERSION).put("key", key).put("d", result.durationMs ?: -1L)
                    .put("chapters", JSONArray().also { array ->
                        result.chapters.take(ChapterBuilder.MAX_CHAPTERS_PER_FILE).forEach {
                            array.put(JSONObject().put("t", ChapterBuilder.cleanTitle(it.title)).put("s", it.startMs).put("e", it.endMs ?: -1L))
                        }
                    })
                val text = json.toString()
                if (text.length > MAX_ENTRY_BYTES / 4) return
                val tmp = File(dir, "$key.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(entryFile(key))) tmp.delete()
                prune(dir)
            } catch (_: Exception) {
                // The cache is an optimisation only.
            }
        }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".json") || f.name.endsWith(".tmp")) } ?: return
        val now = clock()
        val (stale, fresh) = files.partition { it.name.endsWith(".tmp") && now - it.lastModified() > 3_600_000 || now - it.lastModified() > maxAgeMs }
        stale.forEach { it.delete() }
        fresh.filter { it.name.endsWith(".json") }.sortedByDescending { it.lastModified() }.drop(maxDiskEntries).forEach { it.delete() }
    }

    companion object {
        private const val VERSION = 1
        private const val MAX_ENTRY_BYTES = 1_000_000L
        @Volatile private var instance: ChapterRepository? = null

        /** Process-wide repository so the in-memory cache survives Activity recreation. */
        fun get(context: Context): ChapterRepository = instance ?: synchronized(this) {
            instance ?: ChapterRepository(File(context.applicationContext.filesDir, "chapter-cache"), FfprobeChapterProbe(context.applicationContext),
                offlineChapters = { uri -> (context.applicationContext as? app.mybooks.AudiobookApp)?.audibleOffline?.chapters(uri).orEmpty() }).also { instance = it }
        }
    }
}

/**
 * Reads container duration and chapters from local file:// and content:// (SAF) audio with FFprobe. Never touches the network:
 * only those two schemes are handed to FFmpeg. Probes share [NativeAudio.lock] with the converter because FFmpegKit's log and
 * session state is process-wide; sessions are cleared afterwards and logging is silenced so nothing is retained.
 */
internal class FfprobeChapterProbe(private val context: Context, private val timeoutMs: Long = 20_000) : ChapterProbe {
    override fun currentSize(track: ChapterTrack): Long = try {
        val uri = Uri.parse(track.uri)
        when (uri.scheme) {
            "file" -> uri.path?.let { File(it).length() } ?: 0L
            "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0) } ?: 0L
            else -> 0L
        }
    } catch (_: Exception) { 0L }

    override suspend fun probe(track: ChapterTrack): ProbeResult? {
        val uri = Uri.parse(track.uri)
        return NativeAudio.lock.withLock {
            val path = try {
                when (uri.scheme) {
                    "file" -> uri.path
                    "content" -> FFmpegKitConfig.getSafParameterForRead(context, uri)
                    else -> null
                }
            } catch (_: Exception) { null } ?: return@withLock null
            runProbe(path)
        }
    }

    private suspend fun runProbe(path: String): ProbeResult? {
        FFmpegKitConfig.setLogLevel(Level.AV_LOG_QUIET)
        FFmpegKitConfig.setLogRedirectionStrategy(LogRedirectionStrategy.NEVER_PRINT_LOGS)
        FFmpegKitConfig.enableLogCallback(null)
        FFmpegKitConfig.enableStatisticsCallback(null)
        val done = CompletableDeferred<com.arthenica.ffmpegkit.MediaInformationSession>()
        try {
            // A local file may itself be a playlist. Limit nested protocols too, so probing
            // imported content can never follow an embedded HTTP URL or trigger a download.
            val args = arrayOf("-v", "quiet", "-protocol_whitelist", "file,pipe,saf", "-probesize", "2000000",
                "-analyzeduration", "3000000", "-print_format", "json", "-show_entries",
                "format=duration:chapter=start_time,end_time,start,end,time_base:chapter_tags=title", "-i", path)
            val outputChars = AtomicInteger()
            val sessionRef = AtomicReference<MediaInformationSession>()
            val session = MediaInformationSession.create(args, { done.complete(it) }, LogCallback { log ->
                if (outputChars.addAndGet(log.message.length) > 1_000_000) sessionRef.get()?.cancel()
            })
            sessionRef.set(session)
            FFmpegKitConfig.asyncGetMediaInformationExecute(session, timeoutMs.toInt())
            val finished = try {
                withTimeoutOrNull(timeoutMs) { done.await() }
            } catch (e: CancellationException) {
                session.cancel()
                // The lock must not be released while native code may still be reading the file.
                withContext(NonCancellable) { done.await() }
                throw e
            }
            if (finished == null) {
                session.cancel()
                withContext(NonCancellable) { done.await() }
                return null
            }
            if (outputChars.get() > 1_000_000) return null
            return finished.mediaInformation?.let(::toResult)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            FFmpegKitConfig.clearSessions()
        }
    }

    private fun toResult(info: MediaInformation): ProbeResult {
        val chapters = info.chapters.orEmpty().take(ChapterBuilder.MAX_CHAPTERS_PER_FILE).mapNotNull { c ->
            RawChapter.fromFfprobe(c.startTime, c.endTime, c.start, c.end, c.timeBase, titleOf(c.tags))
        }
        return ProbeResult(ChapterBuilder.parseSeconds(info.duration)?.takeIf { it > 0 }, chapters)
    }

    private fun titleOf(tags: JSONObject?): String? {
        tags ?: return null
        val keys = tags.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.equals("title", ignoreCase = true)) return tags.optString(key, "")
        }
        return null
    }
}
