package app.mybooks.companion

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

class CompanionStore(private val baseDir: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun directory(bookId: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(bookId.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(baseDir, key).also { it.mkdirs() }
    }

    fun epubFile(bookId: String): File? = File(directory(bookId), "book.epub").takeIf { it.isFile && it.length() > 0 }
    fun model(bookId: String): CompanionModel? = runCatching {
        json.decodeFromString<CompanionModel>(File(directory(bookId), "model.json").readText()).takeIf { it.bookId == bookId }
    }.getOrNull()
    fun candidates(bookId: String): List<CompanionCandidate> = runCatching {
        json.decodeFromString<List<CompanionCandidate>>(File(directory(bookId), "candidates.json").readText())
    }.getOrDefault(emptyList())

    fun save(bookId: String, model: CompanionModel) {
        require(model.bookId == bookId)
        saveCandidates(bookId, model.alternatives)
        write(File(directory(bookId), "model.json"), json.encodeToString(model))
    }
    fun save(model: CompanionModel) = save(model.bookId, model)
    fun saveCandidates(bookId: String, candidates: List<CompanionCandidate>) = write(File(directory(bookId), "candidates.json"), json.encodeToString(candidates))
    fun clear(bookId: String) { directory(bookId).deleteRecursively() }

    private fun write(file: File, value: String) {
        val temporary = File(file.parentFile, "${file.name}.part")
        temporary.writeText(value)
        check(temporary.renameTo(file)) { "Cannot save companion metadata" }
    }
}
