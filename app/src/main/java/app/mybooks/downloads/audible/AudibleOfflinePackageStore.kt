package app.mybooks.downloads.audible

import app.mybooks.playback.AudioChapter
import app.mybooks.sources.auth.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID

/** All account/license metadata stays encrypted; the no-backup directory contains ciphertext only. */
internal class AudibleOfflinePackageStore(private val directory: File, private val secrets: SecretStore) {
    internal data class Record(val id: String, val asin: String, val accountScope: String, val identity: String,
        val codec: String, val keySetId: ByteArray, val durationMs: Long?, val chapters: List<AudioChapter>,
        val bytes: Long = 0, val decodedSampleRate: Int = 0, val decodedChannels: Int = 0) {
        override fun toString() = "AudibleOfflineRecord(redacted)"
    }
    init { directory.mkdirs() }
    private fun key(id: String) = "audible.offline.package.${NativeAudioPolicy.jobId(id)}"
    fun folder(id: String) = File(directory, NativeAudioPolicy.jobId(id))
    fun media(id: String) = File(folder(id), "media.mp4")
    fun stage(id: String) = File(directory, "${NativeAudioPolicy.jobId(id)}.pending-${UUID.randomUUID()}").apply { check(mkdirs()) }
    private fun pendingKey(stage: File) = "audible.offline.pending.${stage.name.substringAfter(".pending-")}"
    private fun validateStage(stage: File, id: String? = null) {
        val name = Regex("([0-9a-f-]{36})\\.pending-([0-9a-f-]{36})").matchEntire(stage.name) ?: error("Invalid offline stage")
        val owner = NativeAudioPolicy.jobId(name.groupValues[1])
        NativeAudioPolicy.jobId(name.groupValues[2])
        check(id == null || owner == NativeAudioPolicy.jobId(id)) { "Offline stage belongs to another package" }
        check(stage.canonicalFile.parentFile == directory.canonicalFile && stage.isDirectory && !Files.isSymbolicLink(stage.toPath()))
    }
    private fun safeMedia(file: File, parent: File) = file.isFile && !Files.isSymbolicLink(file.toPath()) &&
        parent.canonicalFile.parentFile == directory.canonicalFile && file.canonicalFile.parentFile == parent.canonicalFile
    fun savePending(stage: File, record: Record) {
        validateStage(stage, record.id)
        val lease = File(stage, "lease")
        check(!Files.isSymbolicLink(lease.toPath()))
        secrets.write(pendingKey(stage), encode(record))
        lease.writeText(pendingKey(stage)) // Opaque secret-store identifier only.
    }
    fun pending(stage: File): Record? {
        validateStage(stage)
        return readSecret(pendingKey(stage))?.let(::decodeSafely)
    }
    fun read(id: String): Record? {
        val normalized = NativeAudioPolicy.jobId(id)
        val record = readSecret(key(normalized))?.let(::decodeSafely)
        if (record != null) return record.takeIf { validCompleted(it, normalized) }
        // A crash after rename but before the encrypted pointer write is recoverable, including its grant.
        val lease = File(folder(id), "lease")
        if (!safeMedia(lease, folder(id)) || lease.length() > 256) return null
        val pendingSecret = lease.readText().takeIf { it.matches(Regex("audible\\.offline\\.pending\\.[0-9a-f-]{36}")) } ?: return null
        val recovered = readSecret(pendingSecret)?.let(::decodeSafely) ?: return null
        if (!validCompleted(recovered, normalized)) return null
        secrets.write(key(id), encode(recovered))
        secrets.delete(pendingSecret); lease.delete()
        return recovered
    }
    private fun validCompleted(record: Record, id: String) = record.id == id && record.decodedSampleRate >= 32_000 &&
        record.decodedChannels in 1..2 && record.bytes > 0 && media(id).length() == record.bytes && safeMedia(media(id), folder(id))
    fun commit(stage: File, record: Record) {
        validateStage(stage, record.id)
        check(record.bytes > 0 && record.decodedSampleRate >= 32_000 && record.decodedChannels in 1..2)
        val media = File(stage, "media.mp4")
        check(safeMedia(media, stage) && media.length() == record.bytes)
        check(!folder(record.id).exists()) { "An offline package already exists" }
        savePending(stage, record)
        Files.move(stage.toPath(), folder(record.id).toPath(), StandardCopyOption.ATOMIC_MOVE)
        secrets.write(key(record.id), encode(record))
        secrets.delete(pendingKey(stage)); File(folder(record.id), "lease").delete()
    }
    fun update(record: Record) { check(validCompleted(record, record.id)); secrets.write(key(record.id), encode(record)) }
    fun pendingStages(id: String): List<File> = directory.listFiles()?.filter {
        it.isDirectory && it.name.startsWith("${NativeAudioPolicy.jobId(id)}.pending-") &&
            runCatching { validateStage(it); true }.getOrDefault(false)
    }.orEmpty()
    fun discard(stage: File) {
        validateStage(stage)
        deleteTree(stage)
        secrets.delete(pendingKey(stage))
    }
    fun forget(id: String) {
        val target = folder(id)
        check(target.canonicalFile.parentFile == directory.canonicalFile && !Files.isSymbolicLink(target.toPath()))
        if (target.exists()) deleteTree(target)
        secrets.delete(key(id))
    }
    private fun deleteTree(root: File) {
        Files.walkFileTree(root.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                Files.delete(file); return java.nio.file.FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: java.nio.file.Path, error: java.io.IOException?): java.nio.file.FileVisitResult {
                if (error != null) throw error
                Files.delete(dir); return java.nio.file.FileVisitResult.CONTINUE
            }
        })
    }
    private fun readSecret(key: String): String? = runCatching { secrets.read(key) }.getOrNull()
    private fun encode(record: Record) = JSONObject().put("id", record.id).put("asin", record.asin)
        .put("scope", record.accountScope).put("identity", record.identity).put("codec", record.codec)
        .put("keys", Base64.getEncoder().encodeToString(record.keySetId)).put("duration", record.durationMs ?: -1)
        .put("bytes", record.bytes).put("rate", record.decodedSampleRate).put("channels", record.decodedChannels)
        .put("chapters", JSONArray().apply { record.chapters.forEach { chapter ->
            put(JSONObject().put("title", chapter.title).put("start", chapter.startMs).put("end", chapter.endMs ?: -1))
        } }).toString()
    private fun decodeSafely(raw: String): Record? = runCatching {
        require(raw.length <= 1_048_576)
        val json = JSONObject(raw)
        val id = NativeAudioPolicy.jobId(json.getString("id"))
        val chapters = json.optJSONArray("chapters") ?: JSONArray()
        require(chapters.length() <= 5000)
        Record(id, json.getString("asin"), json.getString("scope"), json.getString("identity"), json.getString("codec"),
            Base64.getDecoder().decode(json.getString("keys")).also { require(it.isNotEmpty() && it.size <= 65_536) },
            json.optLong("duration", -1).takeIf { it >= 0 },
            (0 until chapters.length()).map { index -> chapters.getJSONObject(index).let {
                AudioChapter(it.getString("title"), 0, it.getLong("start"), it.optLong("end", -1).takeIf { end -> end >= 0 })
            } }, json.optLong("bytes"), json.optInt("rate"), json.optInt("channels"))
    }.getOrNull()
}
