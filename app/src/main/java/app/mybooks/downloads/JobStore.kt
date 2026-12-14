package app.mybooks.downloads

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A file waiting in app-private staging to be published. [path] is relative to the job's staging dir. */
internal data class StagedFile(val path: String, val name: String, val mime: String, val bytes: Long, val durationMs: Long = 0, val chapters: List<app.mybooks.playback.RawChapter> = emptyList())

/** Mutable durable job state. All access is guarded by the coordinator's lock. */
internal class JobRecord(
    val id: String,
    val title: String,
    val source: String,
    val kind: TransferKind,
    val createdAt: Long,
) {
    /** New jobs snapshot the selected route; legacy JSON retains its original Web route. */
    var libbyDownloadMethod = LibbyDownloadMethod.NATIVE
    /** Legacy jobs retain the original joined output. New jobs snapshot the current preference. */
    var libbySingleM4b = true
    var originSourceId: String? = null
    var state: String = TransferStates.QUEUED
    var downloadedBytes = 0L
    var totalBytes = 0L
    var error: String? = null
    var errorCode: TransferErrorCode? = null
    var detail: String? = null
    var files: List<TorrentFileChoice> = emptyList()
    var selected: Set<Int>? = null

    /** "download" -> "publish" -> "library"; lets a restart skip finished stages. */
    var phase = PHASE_DOWNLOAD
    var staged: List<StagedFile> = emptyList()
    var published: List<DownloadedAudio> = emptyList()
    var pendingDoc: String? = null
    var destUri: String? = null
    var bookDir: String = ""

    /** Streaming jobs only know a percentage until the cache reports sizes. Negative = unknown. */
    var fraction = -1f

    // Runtime measurements must not survive a pause/process restart as a stale ETA.
    val remainingTime = RemainingTimeEstimator()
    var estimatedRemainingSeconds: Long? = null
    var preparation: AudioPreparationProgress? = null
    var pipelineStepStartedMs = 0L
    var measuredPipelineStep = 0
    var estimatedTotalRemainingSeconds: Long? = null
    var savingCalibrationEligible = false
    var savingBytes = 0L
    var savingTotalBytes = 0L

    fun toJob() = TransferJob(
        id = id, title = title, source = source, kind = kind, state = state, originSourceId = originSourceId, libbyDownloadMethod = libbyDownloadMethod,
        needsLibbyWebPreparation = kind == TransferKind.LIBBY && libbyDownloadMethod == LibbyDownloadMethod.WEB && phase == PHASE_DOWNLOAD,
        progress = if (state == TransferStates.READY) 1f
        else if (state == TransferStates.PUBLISHING) {
            if (savingTotalBytes > 0) (savingBytes.toDouble() / savingTotalBytes).toFloat().coerceIn(0f, 1f) else 0f
        }
        else if (state == TransferStates.PROCESSING) preparation?.let {
            if (it.durationMs > 0) (it.processedMs.toDouble() / it.durationMs).toFloat().coerceIn(0f, 1f) else 0f
        } ?: 0f
        else if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        else fraction.coerceIn(0f, 1f),
        downloadedBytes = downloadedBytes, totalBytes = totalBytes, error = error, errorCode = errorCode,
        files = files, selectedFiles = selected, detail = detail,
        offlinePackage = kind == TransferKind.HLS || kind == TransferKind.DASH || kind == TransferKind.OFFLINE_DRM || published.any { it.offlinePackage },
        progressKnown = if (state == TransferStates.PUBLISHING) savingTotalBytes > 0
            else if (state == TransferStates.PROCESSING) (preparation?.durationMs ?: 0) > 0
            else state == TransferStates.READY || (kind != TransferKind.HTTP_SET || downloadedBytes > 0) && (totalBytes > 0 || fraction >= 0f),
        preparationStep = preparation?.step?.name,
        estimatedTotalRemainingSeconds = estimatedTotalRemainingSeconds.takeIf { state in TransferStates.active },
        estimatedRemainingSeconds = estimatedRemainingSeconds.takeIf {
            state == TransferStates.DOWNLOADING || state == TransferStates.PROCESSING || state == TransferStates.PUBLISHING
        },
    )

    fun toJson() = JSONObject().apply {
        put("id", id); put("title", title); put("source", source); put("kind", kind.name)
        put("originSourceId", originSourceId ?: JSONObject.NULL)
        put("libbyDownloadMethod", libbyDownloadMethod.name)
        put("libbySingleM4b", libbySingleM4b)
        put("createdAt", createdAt); put("state", state)
        put("downloaded", downloadedBytes); put("total", totalBytes)
        put("errorCode", errorCode?.name ?: JSONObject.NULL); put("error", error ?: JSONObject.NULL); put("detail", detail ?: JSONObject.NULL)
        put("files", JSONArray().also { a ->
            files.forEach { a.put(JSONObject().put("i", it.index).put("n", it.name).put("b", it.bytes)) }
        })
        put("selected", selected?.let { s -> JSONArray().also { a -> s.sorted().forEach(a::put) } } ?: JSONObject.NULL)
        put("phase", phase)
        put("staged", JSONArray().also { a ->
            val encoder = ChapterMetadata.Encoder()
            staged.forEach { a.put(JSONObject().put("p", it.path).put("n", it.name).put("m", it.mime).put("b", it.bytes).put("d", it.durationMs).put("c", encoder.encode(it.chapters))) }
        })
        put("published", JSONArray().also { a ->
            val encoder = ChapterMetadata.Encoder()
            published.forEach {
                a.put(JSONObject().put("u", it.uri).put("n", it.name).put("m", it.mimeType).put("o", it.offlinePackage)
                    .put("d", it.durationMs).put("b", it.sizeBytes).put("c", encoder.encode(it.chapters)))
            }
        })
        put("pendingDoc", pendingDoc ?: JSONObject.NULL)
        put("destUri", destUri ?: JSONObject.NULL)
        put("bookDir", bookDir)
        put("fraction", fraction.toDouble())
    }

    companion object {
        const val PHASE_DOWNLOAD = "download"
        const val PHASE_PUBLISH = "publish"
        const val PHASE_LIBRARY = "library"

        private fun JSONObject.str(k: String): String? = if (isNull(k)) null else getString(k)

        fun fromJson(o: JSONObject): JobRecord {
            val r = JobRecord(
                o.getString("id"), o.getString("title"), o.getString("source"),
                TransferKind.valueOf(o.getString("kind")), o.optLong("createdAt"),
            )
            r.originSourceId = o.str("originSourceId")
            r.libbyDownloadMethod = if (r.kind == TransferKind.LIBBY && !o.has("libbyDownloadMethod")) LibbyDownloadMethod.WEB
                else LibbyDownloadMethod.fromSaved(o.optString("libbyDownloadMethod"))
            r.libbySingleM4b = o.optBoolean("libbySingleM4b", true)
            r.state = o.getString("state")
            r.downloadedBytes = o.optLong("downloaded"); r.totalBytes = o.optLong("total")
            r.errorCode = TransferErrorCode.entries.firstOrNull { it.name == o.str("errorCode") }
            r.error = o.str("error"); r.detail = o.str("detail")
            o.optJSONArray("files")?.let { a ->
                r.files = (0 until a.length()).map { i ->
                    a.getJSONObject(i).let { TorrentFileChoice(it.getInt("i"), it.getString("n"), it.getLong("b")) }
                }
            }
            o.optJSONArray("selected")?.let { a -> r.selected = (0 until a.length()).map(a::getInt).toSet() }
            r.phase = o.optString("phase", PHASE_DOWNLOAD)
            o.optJSONArray("staged")?.let { a ->
                r.staged = (0 until a.length()).map { i ->
                    a.getJSONObject(i).let { StagedFile(it.getString("p"), it.getString("n"), it.getString("m"), it.getLong("b"), it.optLong("d"), ChapterMetadata.decode(it.optJSONArray("c"))) }
                }
            }
            o.optJSONArray("published")?.let { a ->
                r.published = (0 until a.length()).map { i ->
                    a.getJSONObject(i).let {
                        DownloadedAudio(it.getString("u"), it.getString("n"), it.getString("m"), it.optBoolean("o"),
                            durationMs = it.optLong("d").coerceAtLeast(0), sizeBytes = it.optLong("b").coerceAtLeast(0), chapters = ChapterMetadata.decode(it.optJSONArray("c")))
                    }
                }
            }
            r.pendingDoc = o.str("pendingDoc"); r.destUri = o.str("destUri")
            r.bookDir = o.optString("bookDir", "")
            r.fraction = o.optDouble("fraction", -1.0).toFloat()
            return r
        }
    }
}

/** One atomic JSON file with a schema version. Corrupt or newer files are set aside, never overwritten. */
internal class JobStore(private val file: File) {
    fun load(): List<JobRecord> {
        if (!file.isFile) return emptyList()
        return try {
            val root = JSONObject(file.readText())
            val schema = root.optInt("schema", -1)
            if (schema !in 1..SCHEMA) {
                setAside("schema$schema")
                return emptyList()
            }
            val arr = root.getJSONArray("jobs")
            (0 until arr.length()).mapNotNull { runCatching { JobRecord.fromJson(arr.getJSONObject(it)) }.getOrNull() }
        } catch (_: Exception) {
            setAside("corrupt")
            emptyList()
        }
    }

    fun save(records: Collection<JobRecord>) {
        file.parentFile?.mkdirs()
        val json = JSONObject().put("schema", SCHEMA).put("jobs", JSONArray().also { a -> records.forEach { a.put(it.toJson()) } })
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(json.toString().toByteArray())
            out.flush()
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun setAside(why: String) {
        runCatching { file.renameTo(File(file.parentFile, "${file.name}.$why")) }
    }

    companion object {
        const val SCHEMA = 1
    }
}
