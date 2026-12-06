package app.mybooks.sources.hoopla

import android.content.Context
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID

/**
 * Opaque durable reference for `TransferKind.OFFLINE_DRM` jobs: `bookId~titleId~requestUuid`.
 * Fits within `UrlRules.SET_REFERENCE` (<= 200 characters after `hoopla:`).
 */
internal object HooplaOfflineReference {
    private val BOOK_ID_REGEX = Regex("[A-Za-z0-9._-]{1,120}")

    fun encode(
        bookId: String,
        titleId: String,
        request: String = UUID.randomUUID().toString(),
    ): String {
        val cleanBook = bookId.trim()
        val cleanTitle = titleId.trim()
        val cleanRequest = request.trim()
        require(BOOK_ID_REGEX.matches(cleanBook) && HooplaIds.isValidTitleId(cleanTitle)) {
            "Invalid Hoopla offline download identity."
        }
        require(runCatching { UUID.fromString(cleanRequest) }.isSuccess) {
            "Invalid Hoopla offline request identity."
        }
        val encoded = "$cleanBook~$cleanTitle~$cleanRequest"
        require(encoded.length <= 200) { "Hoopla offline reference exceeds maximum length." }
        return encoded
    }

    fun decode(payload: String): Pair<String, String> {
        val pieces = payload.split('~')
        require(pieces.size == 3) { "Invalid Hoopla offline reference." }
        encode(pieces[0], pieces[1], pieces[2])
        return pieces[0] to pieces[1]
    }
}

internal data class HooplaOfflineRecord(
    val titleId: String,
    val jobId: String,
    val mediaKey: String,
    val circulationId: String,
    val patronId: String,
    val accountScope: String,
    val manifestUrl: String,
    val dueAtEpochMs: Long? = null,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val chapters: List<HooplaChapter> = emptyList(),
    val ready: Boolean = false,
)

/**
 * App-private durable journal for Hoopla offline Widevine packages.
 * Record metadata lives in `noBackupFilesDir/hoopla-offline/records`; opaque Widevine `keySetId`
 * handles live in [SecretStore] under `hoopla.offline.key.<titleId>`. Never stores plaintext keys.
 */
internal class HooplaOfflineStore internal constructor(
    private val rootDir: File,
    private val secrets: SecretStore,
) {
    constructor(context: Context, secrets: SecretStore = AndroidSecretStore(context.applicationContext)) : this(
        rootDir = File(context.applicationContext.noBackupFilesDir, "hoopla-offline"),
        secrets = secrets,
    )

    private val recordsDir = File(rootDir, "records")
    val cacheDir = File(rootDir, "cache")
    private val ioLock = Any()

    fun saveRecord(record: HooplaOfflineRecord, keySetId: ByteArray? = null) {
        require(HooplaIds.isValidTitleId(record.titleId)) { "Invalid Hoopla title ID." }
        synchronized(ioLock) {
            recordsDir.mkdirs()
            if (keySetId != null) {
                require(keySetId.isNotEmpty()) { "Empty Widevine keySetId." }
                secrets.write(keyAlias(record.titleId), Base64.getEncoder().encodeToString(keySetId))
            }
            val target = recordFile(record.titleId)
            val tmp = File(recordsDir, "${record.titleId}.json.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(encodeRecord(record).toString().toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    fun readRecord(titleId: String): HooplaOfflineRecord? {
        if (!HooplaIds.isValidTitleId(titleId)) return null
        val file = recordFile(titleId)
        val raw = synchronized(ioLock) {
            if (!file.isFile) return null
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        } ?: return null
        return decodeRecord(raw)
    }

    fun readKeySetId(titleId: String): ByteArray? {
        if (!HooplaIds.isValidTitleId(titleId)) return null
        val encoded = synchronized(ioLock) { secrets.read(keyAlias(titleId)) } ?: return null
        return runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun findByJobId(jobId: String): HooplaOfflineRecord? {
        if (jobId.isBlank()) return null
        return allRecords().firstOrNull { it.jobId == jobId }
    }

    fun allRecords(): List<HooplaOfflineRecord> = synchronized(ioLock) {
        if (!recordsDir.isDirectory) return@synchronized emptyList()
        recordsDir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.mapNotNull { file -> runCatching { decodeRecord(file.readText(Charsets.UTF_8)) }.getOrNull() }
            .orEmpty()
    }

    fun delete(titleId: String) {
        if (!HooplaIds.isValidTitleId(titleId)) return
        synchronized(ioLock) {
            secrets.delete(keyAlias(titleId))
            recordFile(titleId).delete()
            File(recordsDir, "$titleId.json.tmp").delete()
        }
    }

    fun clearAll() {
        synchronized(ioLock) {
            if (recordsDir.isDirectory) {
                recordsDir.listFiles()?.forEach { file ->
                    if (file.name.endsWith(".json")) {
                        val titleId = file.name.removeSuffix(".json")
                        if (HooplaIds.isValidTitleId(titleId)) secrets.delete(keyAlias(titleId))
                    }
                    file.delete()
                }
            }
        }
    }

    private fun recordFile(titleId: String): File = File(recordsDir, "$titleId.json")

    companion object {
        private const val KEY_PREFIX = "hoopla.offline.key."

        fun keyAlias(titleId: String): String = "$KEY_PREFIX$titleId"

        fun accountScope(userId: String, patronId: String): String = "$userId:$patronId"

        fun parseDueAtEpochMs(rawDueDate: String?): Long? {
            val trimmed = rawDueDate?.trim()?.takeIf(String::isNotBlank) ?: return null
            runCatching { return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            return HooplaIds.normalizeReleaseDate(trimmed)?.let { isoDate ->
                runCatching {
                    LocalDate.parse(isoDate).plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
                }.getOrNull()
            }
        }

        private fun encodeRecord(record: HooplaOfflineRecord): JSONObject = JSONObject().apply {
            put("titleId", record.titleId)
            put("jobId", record.jobId)
            put("mediaKey", record.mediaKey)
            put("circulationId", record.circulationId)
            put("patronId", record.patronId)
            put("accountScope", record.accountScope)
            put("manifestUrl", record.manifestUrl)
            record.dueAtEpochMs?.let { put("dueAtEpochMs", it) }
            put("durationMs", record.durationMs)
            put("sizeBytes", record.sizeBytes)
            put("ready", record.ready)
            if (record.chapters.isNotEmpty()) {
                put("chapters", JSONArray().apply {
                    record.chapters.forEach { ch ->
                        put(JSONObject().apply {
                            ch.chapter?.let { put("chapter", it) }
                            put("title", ch.title)
                            put("startSeconds", ch.startSeconds)
                            put("durationSeconds", ch.durationSeconds)
                            put("ordinal", ch.ordinal)
                        })
                    }
                })
            }
        }

        private fun decodeRecord(raw: String): HooplaOfflineRecord? = runCatching {
            val obj = JSONObject(raw)
            val titleId = obj.optCleanString("titleId")?.takeIf { HooplaIds.isValidTitleId(it) } ?: return null
            val jobId = obj.optCleanString("jobId") ?: return null
            val mediaKey = obj.optCleanString("mediaKey")?.takeIf { HooplaIds.isValidMediaKey(it) } ?: return null
            val circulationId = obj.optCleanString("circulationId") ?: return null
            val patronId = obj.optCleanString("patronId") ?: return null
            val accountScope = obj.optCleanString("accountScope") ?: return null
            val manifestUrl = obj.optCleanString("manifestUrl") ?: return null
            val dueAtEpochMs = if (obj.has("dueAtEpochMs") && !obj.isNull("dueAtEpochMs")) obj.optLong("dueAtEpochMs") else null
            val chaptersArr = obj.optJSONArray("chapters")
            val chapters = buildList {
                if (chaptersArr != null) {
                    for (i in 0 until minOf(chaptersArr.length(), 5000)) {
                        val ch = chaptersArr.optJSONObject(i) ?: continue
                        add(
                            HooplaChapter(
                                chapter = ch.optCleanString("chapter"),
                                title = ch.optCleanString("title") ?: "Chapter ${i + 1}",
                                startSeconds = ch.optDouble("startSeconds", 0.0).coerceAtLeast(0.0),
                                durationSeconds = ch.optDouble("durationSeconds", 0.0).coerceAtLeast(0.0),
                                ordinal = ch.optInt("ordinal", i),
                            ),
                        )
                    }
                }
            }
            HooplaOfflineRecord(
                titleId = titleId,
                jobId = jobId,
                mediaKey = mediaKey,
                circulationId = circulationId,
                patronId = patronId,
                accountScope = accountScope,
                manifestUrl = manifestUrl,
                dueAtEpochMs = dueAtEpochMs,
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L),
                chapters = chapters,
                ready = obj.optBoolean("ready", false),
            )
        }.getOrNull()
    }
}
