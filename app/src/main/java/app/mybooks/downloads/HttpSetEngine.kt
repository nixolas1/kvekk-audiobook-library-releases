package app.mybooks.downloads

import app.mybooks.data.naturalOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Downloads an ordered set of HTTPS audio files (the chapters of one book) into private staging, one after
 * the other. Everything after that (verified publish, library) is the coordinator's normal path.
 *
 * Safety rules:
 *  - The file URLs come from the caller on every run and live only in this call's stack frames; nothing
 *    here persists a URL or header. [HttpDownloader] keeps only validators next to a partial file.
 *  - Every URL must pass [validUrl] (https, no credentials, no IP literals or local names) before any request.
 *  - Files are put in stable natural order (so "Chapter 2" precedes "Chapter 10"); staged names carry a
 *    zero-padded position prefix, so any later name-based sort keeps that order.
 *  - Each file must sniff as audio, match its expected byte count when one is given, and match its SHA-256
 *    when one is given.
 *  - Resume: a manifest in [dir] records a digest of the ordered file descriptors (names, sizes, hashes; no
 *    URLs) and the finished files. If the source's list changed, all earlier partial data is discarded rather
 *    than mixed with the new list.
 *  - Remote names are never used as paths: staging files are named by position.
 */
internal open class HttpSetEngine(
    private val http: HttpDownloader,
    private val validUrl: (String) -> Boolean = { UrlRules.httpsUrl(it) != null },
    private val spaceReserve: Long = 64L * 1024 * 1024,
) {
    private class Entry(val order: Int, val url: String, val name: String, val bytes: Long?, val sha: String?, val sequence: Int?, val transport: ScopedHttpTransport?, val identity: String?)

    private class Done(val name: String, val mime: String, val bytes: Long)

    open suspend fun download(
        inputs: List<HttpFileInput>, dir: File,
        onStatus: (String) -> Unit, onProgress: (done: Long, total: Long) -> Unit,
    ): List<StagedFile> {
        val entries = prepare(inputs)
        dir.mkdirs()
        val digest = descriptor(entries)
        val manifestFile = File(dir, MANIFEST)
        val done = HashMap<Int, Done>()
        val saved = readManifest(manifestFile)
        if (saved != null && saved.first == digest) {
            done += saved.second
        } else {
            clearStaging(dir)
            writeManifest(manifestFile, digest, done)
        }

        val knownTotal = if (entries.all { it.bytes != null }) entries.sumOf { it.bytes!! } else 0L
        val remaining = entries.withIndex().filter { (i, _) -> !isComplete(dir, i, done[i]) }.sumOf { it.value.bytes ?: 0L }
        if (remaining > 0 && dir.usableSpace < remaining + spaceReserve) {
            throw TransferFailure("Free more storage to download these files, then tap Resume. Downloaded data is kept.")
        }

        var finished = 0L
        var finishedCount = 0
        fun total() = knownTotal.takeIf { it > 0 } ?: if (finishedCount > 0) finished / finishedCount * entries.size else 0L
        onProgress(0, knownTotal)
        for ((i, e) in entries.withIndex()) {
            currentCoroutineContext().ensureActive()
            val final = finalFile(dir, i)
            val have = done[i]
            if (have != null && isComplete(dir, i, have)) {
                finished += have.bytes; finishedCount++; onProgress(finished, total()); continue
            }
            done.remove(i)
            final.delete()
            onStatus("Downloading file ${i + 1} of ${entries.size}")
            val part = File(dir, "set-${pad(i)}.part")
            val base = finished
            val res = try {
                http.download(e.url, part, e.name, { d, _ -> onProgress(base + d, total()) }, transport = e.transport)
            } catch (f: TransferFailure) {
                if (f.httpStatus == 401 || f.httpStatus == 403) {
                    throw TransferFailure("The source refused a download link. Tap resume to request new ones.", retryable = true)
                }
                throw f
            }
            val meta = File(part.path + ".meta")
            if (e.bytes != null && res.bytes != e.bytes) {
                part.delete(); meta.delete()
                throw TransferFailure("A downloaded file had an unexpected size. Tap resume to download it again.")
            }
            if (e.sha != null && sha256Hex(part) != e.sha) {
                part.delete(); meta.delete()
                throw TransferFailure("A downloaded file failed its integrity check. Tap resume to download it again.")
            }
            Files.move(part.toPath(), final.toPath(), StandardCopyOption.REPLACE_EXISTING)
            meta.delete()
            val sniffed = FileNames.sniff(final) ?: run {
                final.delete()
                throw TransferFailure("A download is not a recognised audio file.")
            }
            done[i] = Done(fileName(e.name, sniffed, i, entries.size), sniffed.mimeType, final.length())
            writeManifest(manifestFile, digest, done)
            finished += final.length(); finishedCount++
            onProgress(finished, total())
        }
        return entries.indices.map { i ->
            val d = done.getValue(i)
            StagedFile(finalFile(dir, i).name, d.name, d.mime, d.bytes)
        }
    }

    /** Validates the whole list up front (so nothing is fetched for a bad list) and puts it in natural order. */
    private fun prepare(inputs: List<HttpFileInput>): List<Entry> {
        if (inputs.isEmpty()) throw TransferFailure("The source returned no audio files for this book.")
        if (inputs.size > MAX_FILES) throw TransferFailure("This book has more than $MAX_FILES files, which is not supported.")
        val entries = inputs.distinctBy { it.url }.mapIndexed { i, f ->
            if (f.transport?.let { runCatching { it.validate(f.url) }.isFailure } ?: !validUrl(f.url)) throw TransferFailure("The source returned an unusable download address.")
            val bytes = f.expectedBytes
            if (bytes != null && bytes !in 1..MAX_FILE_BYTES) throw TransferFailure("The source reported an invalid file size.")
            val sha = f.sha256?.trim()?.lowercase()
            if (sha != null && !SHA_RE.matches(sha)) throw TransferFailure("The source reported an invalid file checksum.")
            val name = FileNames.sanitize(f.name.trim(), fallback = "Chapter ${i + 1}")
            Entry(i, f.url, name, bytes, sha, f.sequence, f.transport, f.stableIdentity)
        }
        // Explicit playlist order wins over chapter titles, which can be non-numeric.
        if (entries.all { it.sequence != null }) {
            if (entries.map { it.sequence }.distinct().size != entries.size || entries.any { it.sequence!! < 0 }) throw TransferFailure("The source returned an invalid chapter order.")
            return entries.sortedBy { it.sequence }
        }
        return entries.sortedWith(
            Comparator<Entry> { a, b -> naturalOrder.compare(sourcePathOrder(a.name), sourcePathOrder(b.name)) }.thenBy { it.order },
        )
    }

    /** Identifies the ordered list by names, sizes and hashes only: signed URLs change between runs. */
    private fun descriptor(entries: List<Entry>): String {
        val md = MessageDigest.getInstance("SHA-256")
        entries.forEach { md.update("${it.identity.orEmpty()}\u0000${it.name}\u0000${it.bytes ?: -1}\u0000${it.sha.orEmpty()}\n".toByteArray()) }
        return md.digest().toHex()
    }

    private fun finalFile(dir: File, i: Int) = File(dir, "set-${pad(i)}.audio")

    private fun pad(i: Int) = i.toString().padStart(3, '0')

    /** Completed only if the file is still there at the recorded size and still sniffs as audio. */
    private fun isComplete(dir: File, i: Int, d: Done?): Boolean {
        if (d == null) return false
        val f = finalFile(dir, i)
        return f.isFile && f.length() == d.bytes && FileNames.sniff(f) != null
    }

    /** `001 - Name.mp3`: the prefix makes names unique and keeps natural sorting in book order. */
    private fun fileName(name: String, sniffed: FileNames.Sniffed, i: Int, count: Int): String {
        val ext = FileNames.extension(name)
        val fixed = when {
            ext !in FileNames.audioExtensions -> "${name.trimEnd('.')}.${sniffed.extension}"
            FileNames.mimeForExtension(ext) != sniffed.mimeType -> "${name.substringBeforeLast('.')}.${sniffed.extension}"
            else -> name
        }
        return FileNames.sanitize("${(i + 1).toString().padStart(count.toString().length.coerceAtLeast(3), '0')} - $fixed")
    }

    private fun clearStaging(dir: File) {
        dir.listFiles()?.filter { it.isFile && (it.name.startsWith("set-") || it.name == MANIFEST) }?.forEach { it.delete() }
    }

    private fun readManifest(f: File): Pair<String, Map<Int, Done>>? = try {
        if (!f.isFile) null else JSONObject(f.readText()).let { o ->
            val files = o.getJSONArray("done")
            o.getString("descriptor") to (0 until files.length()).associate { k ->
                files.getJSONObject(k).let { it.getInt("i") to Done(it.getString("n"), it.getString("m"), it.getLong("b")) }
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun writeManifest(f: File, digest: String, done: Map<Int, Done>) {
        val arr = JSONArray()
        done.toSortedMap().forEach { (i, d) -> arr.put(JSONObject().put("i", i).put("n", d.name).put("m", d.mime).put("b", d.bytes)) }
        TorrentEngine.writeAtomically(f, JSONObject().put("descriptor", digest).put("done", arr).toString().toByteArray())
    }

    private fun sha256Hex(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_FILES = 500
        const val MANIFEST = "httpset.json"
        private const val MAX_FILE_BYTES = 16L * 1024 * 1024 * 1024
        private val SHA_RE = Regex("^[0-9a-f]{64}$")
    }
}
