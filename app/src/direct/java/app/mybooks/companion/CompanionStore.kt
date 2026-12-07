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

    private fun currentDirectory(bookId: String): File {
        val root = directory(bookId)
        val generation = File(root, "current").takeIf { it.isFile }?.readText()?.trim()
        return if (generation != null && Regex("generation-[a-f0-9-]+").matches(generation)) File(root, generation) else root
    }

    fun epubFile(bookId: String): File? = File(currentDirectory(bookId), "book.epub").takeIf { it.isFile && it.length() > 0 }
    fun epubFile(model: CompanionModel): File? {
        val generation = model.epubGeneration ?: return epubFile(model.bookId)
        if (!Regex("generation-[a-f0-9-]+").matches(generation)) return null
        return File(File(directory(model.bookId), generation), "book.epub").takeIf { it.isFile && it.length() > 0 }
    }
    fun model(bookId: String): CompanionModel? = runCatching {
        json.decodeFromString<CompanionModel>(File(currentDirectory(bookId), "model.json").readText()).takeIf { it.bookId == bookId }
    }.getOrNull()
    fun candidates(bookId: String): List<CompanionCandidate> = runCatching {
        json.decodeFromString<List<CompanionCandidate>>(File(directory(bookId), "candidates.json").readText())
    }.getOrDefault(emptyList())

    /** The pointer is replaced only once both immutable generation files exist. */
    fun publish(pending: File, model: CompanionModel): CompanionModel {
        val root = directory(model.bookId)
        val generation = File(root, "generation-${java.util.UUID.randomUUID()}")
        check(generation.mkdir())
        val published = model.copy(epubGeneration = generation.name)
        try {
            pending.copyTo(File(generation, "book.epub"))
            write(File(generation, "model.json"), json.encodeToString(published))
            saveCandidates(model.bookId, model.alternatives)
            write(File(root, "current"), generation.name)
            return published
        } catch (error: Exception) {
            generation.deleteRecursively()
            throw error
        }
    }

    fun save(bookId: String, model: CompanionModel) {
        require(model.bookId == bookId)
        saveCandidates(bookId, model.alternatives)
        write(File(currentDirectory(bookId), "model.json"), json.encodeToString(model))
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
