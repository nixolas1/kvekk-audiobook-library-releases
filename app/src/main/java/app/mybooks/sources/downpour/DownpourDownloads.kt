package app.mybooks.sources.downpour

import app.mybooks.data.*
import app.mybooks.downloads.*
import app.mybooks.sources.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Download addresses live only in this process. Queue records contain an opaque local book ID. */
class DownpourDownloads(private val library: LibraryRepository, private val clock: () -> Long = System::currentTimeMillis,
    client: OkHttpClient = OkHttpClient(), private val jobs: () -> List<TransferJob> = { emptyList() }) {
    private class Pending(val bookId: String, val url: String, val expiresAt: Long, val edition: CatalogBook)
    private val enqueueLock = Mutex()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val requested = ConcurrentHashMap<String, String>()
    private val transport = DownpourFileTransport(client)
    val access = DownpourAccessStore(clock)
    suspend fun importCatalog(book: CatalogBook): Book {
        require(book.sourceId == DownpourSource.ID)
        DownpourSource.productUrl(book.id)
        val id = library.add(Book(title = book.title, author = book.author, description = book.description, coverUrl = book.coverUrl,
            sourceId = book.sourceId, sourceBookId = book.id, narrator = book.narrator, releaseDate = book.releaseDate, durationMs = book.durationMs))
        return requireNotNull(library.dao.book(id))
    }
    suspend fun acquirePurchasedFile(edition: CatalogBook, target: Book?, file: String, transfers: DownloadCoordinator): String {
        access.requireDownloadable(edition)
        val book = target ?: importCatalog(edition)
        providePurchasedFile(book.id, file, edition)
        return enqueue(book, transfers)
    }

    /** Explicit listener selection of an entitled full-book link; never infer a media URL from a catalog page. */
    fun acceptsPurchasedFile(url: String): Boolean = runCatching { transport.validate(url) }.isSuccess
    fun providePurchasedFile(bookId: String, url: String, edition: CatalogBook): String {
        access.requireDownloadable(edition)
        transport.validate(url)
        require(bookId.matches(Regex("[a-zA-Z0-9._-]{1,150}"))) { "Invalid saved book." }
        check(jobs().none { it.source.startsWith("downpour:$bookId~") && (it.state in TransferStates.active || it.state == TransferStates.QUEUED) }) {
            "Finish or cancel this book’s active download before choosing another link."
        }
        pending.entries.removeAll { it.value.expiresAt < clock() || it.value.bookId == bookId }
        val payload = "$bookId~${UUID.randomUUID()}"
        pending[payload] = Pending(bookId, url.trim(), clock() + TimeUnit.HOURS.toMillis(1), edition)
        requested[bookId] = payload
        return payload
    }
    fun hasFile(bookId: String) = requested[bookId]?.let { pending[it]?.expiresAt?.let { expires -> expires > clock() } } == true
    suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String = enqueueLock.withLock {
        val payload = requested[book.id] ?: error("Provide a fresh purchased audio-file link for this edition.")
        val entry = pending[payload]?.takeIf { it.expiresAt > clock() } ?: error("Provide a fresh purchased audio-file link for this edition.")
        check(book.id == entry.bookId) { "This link belongs to another saved book." }
        access.requireDownloadable(entry.edition)
        check(transfers.jobs.value.none { it.source.startsWith("downpour:${book.id}~") && (it.state in TransferStates.active || it.state == TransferStates.QUEUED) }) {
            "Finish or cancel this book’s active download first."
        }
        val locator = "downpour:$payload"
        library.transaction {
            val current = requireNotNull(library.dao.book(book.id)) { "This saved book was removed." }
            requireDownpourTargetEdition(current, entry.edition)
            library.dao.save(current.copy(acquisitionUri = locator, acquisitionKind = TransferKind.HTTP_SET.name))
        }
        transfers.enqueue(book.title, locator, TransferKind.HTTP_SET, DownpourSource.ID)
    }
    suspend fun resolveFiles(payload: String): List<HttpFileInput> {
        val bookId = targetBookId(payload)
        val entry = pending[payload]?.takeIf { it.expiresAt > clock() }
            ?: error("Reopen this book’s Downpour download options and provide a fresh purchased audio-file link.")
        val book = library.dao.book(bookId) ?: error("This saved book was removed.")
        access.requireDownloadable(entry.edition)
        check(book.id == entry.bookId) { "This download belongs to another saved book." }
        requireDownpourTargetEdition(book, entry.edition)
        check(book.acquisitionUri == "downpour:$payload") { "This download was replaced by a newer request." }
        val mime = transport.open(entry.url, mapOf("Range" to "bytes=0-0")).use {
            check(it.response.isSuccessful) { "The purchased file link expired or could not be authorized. Obtain a fresh link from Downpour." }
            it.response.header("Content-Type").orEmpty().substringBefore(';').lowercase()
        }
        val extension = when (mime) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/x-m4a", "audio/m4b" -> "m4b"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/opus" -> "opus"
            else -> error("Downpour did not offer a supported ordinary audio file. Use its official app or download and import locally instead.")
        }
        val identity = java.security.MessageDigest.getInstance("SHA-256").digest(entry.url.toByteArray()).joinToString("") { "%02x".format(it) }
        return listOf(HttpFileInput(entry.url, "${FileNames.sanitize(book.title)}.$extension", sequence = 0, transport = transport, stableIdentity = identity))
    }
    suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) {
        val bookId = targetBookId(payload)
        val book = library.dao.book(bookId) ?: error("This saved book was removed.")
        library.acceptDownload(jobId, book.title, "downpour:$payload", TransferKind.HTTP_SET.name,
            assets.map { AudioTrack(it.uri, it.name, it.durationMs, managed = true, sizeBytes = it.sizeBytes) }, DownpourSource.ID,
            targetBookId = bookId, expectedAcquisitionUri = "downpour:$payload", requireEmptyAudio = true)
        pending.remove(payload)
        requested.remove(bookId, payload)
    }
    private fun targetBookId(payload: String): String {
        val parts = payload.split('~')
        require(parts.size == 2 && parts[0].matches(Regex("[a-zA-Z0-9._-]{1,150}")) && runCatching { UUID.fromString(parts[1]) }.isSuccess) { "Invalid Downpour download request." }
        return parts[0]
    }

}

/** No cookie extraction, private API or cross-origin redirects. Unknown paid-file CDNs require provider evidence first. */
class DownpourFileTransport(client: OkHttpClient = OkHttpClient()) : ScopedHttpTransport {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).callTimeout(0, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    override fun validate(url: String) {
        val parsed = try { UrlPolicy.requireAllowedHttps(url, HOSTS, "Downpour audio link") }
            catch (_: Exception) { throw IllegalArgumentException("Use an HTTPS audio-file link on an official Downpour domain. For other delivery hosts, download in your browser and import the file.") }
        require(!Regex("(?i)(sample|preview|trailer)").containsMatchIn(parsed.pathSegments.joinToString("/"))) { "Previews cannot be downloaded as full audiobooks." }
    }
    override suspend fun open(url: String, headers: Map<String, String>): ScopedHttpResponse {
        var current = url
        repeat(5) {
            validate(current)
            val call = client.newCall(Request.Builder().url(current).apply { headers.forEach { (name, value) -> header(name, value) } }.build())
            val response = execute(call)
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                val next = response.header("Location")?.let { response.request.url.resolve(it)?.toString() }
                response.close()
                current = next ?: throw IOException("Downpour returned an unsupported file redirect.")
            } else {
                val mime = response.header("Content-Type").orEmpty().substringBefore(';').lowercase()
                val preview = Regex("(?i)(sample|preview|trailer)").containsMatchIn(response.header("Content-Disposition").orEmpty())
                if (response.isSuccessful && (mime !in AUDIO_TYPES || preview)) {
                    response.close()
                    throw IOException("This link is not a supported audio file. Product pages, app-only titles, previews and archives are not full-book audio files.")
                }
                return ScopedHttpResponse(response, call::cancel)
            }
        }
        throw IOException("Downpour returned too many file redirects.")
    }
    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) { if (continuation.isActive) continuation.resumeWithException(IOException("Could not retrieve the Downpour audio file. Check the link or use the official browser.")) }
            override fun onResponse(call: Call, response: Response) { if (continuation.isActive) continuation.resume(response) else response.close() }
        })
    }
    companion object {
        val HOSTS = setOf("downpour.com", "www.downpour.com", "my.downpour.com", "account.downpour.com")
        private val AUDIO_TYPES = setOf("audio/mpeg", "audio/mp3", "audio/mp4", "audio/x-m4a", "audio/m4b", "audio/flac", "audio/x-flac", "audio/ogg", "application/ogg", "audio/opus")
    }
}

/** A cross-source offer may target the chosen saved book; a Downpour-origin book keeps its exact edition. */
internal fun requireDownpourTargetEdition(target: Book, edition: CatalogBook) {
    check(!target.hasAudio) { "This saved book already has audio. Its existing files were kept." }
    require(edition.sourceId == DownpourSource.ID) { "This offer is not a Downpour edition." }
    check(target.sourceId != DownpourSource.ID || target.sourceBookId == edition.id) {
        "This link belongs to another Downpour edition."
    }
}
