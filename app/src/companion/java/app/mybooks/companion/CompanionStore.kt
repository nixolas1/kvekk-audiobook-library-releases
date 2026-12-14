package app.mybooks.companion

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.security.MessageDigest

class CompanionStore(private val baseDir: File) {
    private val json = Json { ignoreUnknownKeys = true }

    init {
        // First store for this cache in this process: no reader can yet hold an old generation.
        synchronized(openedRoots) {
            if (openedRoots.add(baseDir.canonicalPath)) baseDir.listFiles()?.filter { it.isDirectory }?.forEach { root ->
                File(root, "pending.epub").delete()
                File(root, "pending.epub.part").delete()
                val current = File(root, "current").takeIf { it.isFile }?.readText()?.trim()
                root.listFiles()?.filter { it.isDirectory && it.name.startsWith("generation-") && it.name != current }
                    ?.forEach { it.deleteRecursively() }
            }
        }
    }
    private companion object {
        val openedRoots = mutableSetOf<String>()
        const val MAX_MODEL_BYTES = 4 * 1024 * 1024
    }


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
        val generation = model.epubGeneration ?: return File(directory(model.bookId), "book.epub").takeIf { it.isFile && it.length() > 0 }
        if (!Regex("generation-[a-f0-9-]+").matches(generation)) return null
        return File(File(directory(model.bookId), generation), "book.epub").takeIf { it.isFile && it.length() > 0 }
    }
    fun model(bookId: String): CompanionModel? = runCatching {
        val file = File(currentDirectory(bookId), "model.json")
        require(file.length() <= MAX_MODEL_BYTES)
        json.decodeFromString<CompanionModel>(file.readText()).takeIf { it.bookId == bookId }
    }.getOrNull()
    fun candidates(bookId: String): List<CompanionCandidate> = runCatching {
        json.decodeFromString<List<CompanionCandidate>>(File(directory(bookId), "candidates.json").readText())
    }.getOrDefault(emptyList())

    fun rejectedEditions(bookId: String): Set<String> {
        val file = File(directory(bookId), "unreadable.txt")
        return if (file.isFile) file.readLines().toSet() else emptySet()
    }

    fun rejectEdition(bookId: String, md5: String) {
        val rejected = (rejectedEditions(bookId) + md5).toList().takeLast(32)
        write(File(directory(bookId), "unreadable.txt"), rejected.joinToString("\n"))
    }

    /** The pointer is replaced only once both immutable generation files exist. */
    fun prepare(pending: File, model: CompanionModel): CompanionModel {
        val root = directory(model.bookId)
        val generation = File(root, "generation-${java.util.UUID.randomUUID()}")
        check(generation.mkdir())
        val published = model.copy(epubGeneration = generation.name)
        try {
            check(pending.renameTo(File(generation, "book.epub"))) { "Cannot stage companion EPUB" }
            writeModel(generation, published)
            saveCandidates(model.bookId, model.alternatives)
            return published
        } catch (error: Exception) {
            generation.deleteRecursively()
            throw error
        }
    }

    fun activate(model: CompanionModel) {
        val generation = requireNotNull(model.epubGeneration)
        require(Regex("generation-[a-f0-9-]+").matches(generation))
        write(File(directory(model.bookId), "current"), generation)
    }

    fun publish(pending: File, model: CompanionModel): CompanionModel = prepare(pending, model).also(::activate)

    fun save(bookId: String, model: CompanionModel) {
        require(model.bookId == bookId)
        saveCandidates(bookId, model.alternatives)
        writeModel(currentDirectory(bookId), model)
    }
    fun save(model: CompanionModel) = save(model.bookId, model)
    fun saveCandidates(bookId: String, candidates: List<CompanionCandidate>) = write(File(directory(bookId), "candidates.json"), json.encodeToString(candidates))
    fun clear(bookId: String) { directory(bookId).deleteRecursively() }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun writeModel(directory: File, model: CompanionModel) {
        val temporary = File(directory, "model.json.part")
        try {
            temporary.outputStream().use { output ->
                val bounded = object : java.io.OutputStream() {
                    var remaining = MAX_MODEL_BYTES
                    override fun write(b: Int) {
                        require(remaining > 0) { "Companion model too large" }
                        output.write(b)
                        remaining--
                    }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        require(len <= remaining) { "Companion model too large" }
                        output.write(b, off, len)
                        remaining -= len
                    }
                }
                json.encodeToStream(model, bounded)
            }
            check(temporary.renameTo(File(directory, "model.json"))) { "Cannot save companion metadata" }
        } finally { temporary.delete() }
    }

    private fun write(file: File, value: String) {
        val temporary = File(file.parentFile, "${file.name}.part")
        temporary.writeText(value)
        check(temporary.renameTo(file)) { "Cannot save companion metadata" }
    }
}
