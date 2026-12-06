package app.mybooks.sources.kobo

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.LibraryRepository
import app.mybooks.downloads.kobo.KoboBackup
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

/** Provider metadata is cached without delivery URLs; existing audio URIs and listening state never change. */
class KoboMetadataStore(context: Context, private val library: LibraryRepository) {
    private val syncMutex = Mutex()
    private val covers = File(context.filesDir, "covers")
    private val metadata = File(context.filesDir, "kobo-metadata")
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES).connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun sync(owned: List<KoboBackupBook>, account: KoboAccount) = withContext(Dispatchers.IO) { syncMutex.withLock {
        val byId = owned.associateBy { it.id }
        for (book in library.dao.allBooks()) {
            val revision = koboMetadataRevision(book) ?: continue
            val edition = byId[revision] ?: continue
            val cachedCover = if (mayUseKoboCover(book.coverUrl, edition.coverUrl)) attempt { cacheCover(edition) } else null
            val names = if (book.tracks.isEmpty()) null else attempt {
                readNames(revision) ?: KoboBackup.ownedChapters(edition, account).map { it.displayName }.also { saveNames(revision, it) }
            }
            library.transaction {
                val current = library.dao.book(book.id) ?: return@transaction
                if (koboMetadataRevision(current) != revision) return@transaction
                val tracks = repairKoboTrackNames(current.tracks, names)
                val cover = cachedCover?.takeIf { mayUseKoboCover(current.coverUrl, edition.coverUrl) } ?: current.coverUrl
                if (tracks != current.tracks || cover != current.coverUrl) library.dao.save(current.copy(tracks = tracks, coverUrl = cover))
            }
        }
    } }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    private fun readNames(revision: String): List<String>? = runCatching {
        val file = File(metadata, "chapter-names-v1-${digest(revision)}.json")
        if (!file.isFile || file.length() > 1024 * 1024) return@runCatching null
        val array = JSONArray(file.readText())
        (0 until array.length()).map { array.getString(it) }.takeIf { it.size in 1..10000 }
    }.getOrNull()

    private fun saveNames(revision: String, names: List<String>) {
        check(metadata.isDirectory || metadata.mkdirs())
        val file = File(metadata, "chapter-names-v1-${digest(revision)}.json")
        val atomic = android.util.AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(JSONArray(names).toString().toByteArray()); atomic.finishWrite(output) }
        catch (failure: Throwable) { atomic.failWrite(output); throw failure }
    }

    private fun cacheCover(book: KoboBackupBook): String? {
        val value = book.coverUrl ?: return null
        val url = value.toHttpUrlOrNull() ?: return null
        require(url.scheme == "https" && url.host == "cdn.kobo.com" && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        check(covers.isDirectory || covers.mkdirs())
        val file = File(covers, "provider-kobo-${digest(value)}.image")
        if (file.isFile && validImage(file)) return Uri.fromFile(file).toString()
        val temporary = File(covers, "provider-kobo-${UUID.randomUUID()}.part")
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.code == 200)
                val body = requireNotNull(response.body)
                require(body.contentType()?.type == "image" && body.contentLength() <= MAX_COVER_BYTES)
                body.byteStream().use { input -> temporary.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var size = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= MAX_COVER_BYTES)
                        output.write(buffer, 0, count)
                    }
                } }
            }
            require(validImage(temporary))
            check(temporary.renameTo(file))
            return Uri.fromFile(file).toString()
        } finally { temporary.delete() }
    }

    private fun validImage(file: File): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        return options.outWidth > 0 && options.outHeight > 0 && options.outWidth.toLong() * options.outHeight <= 20_000_000
    }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    private companion object { const val MAX_COVER_BYTES = 10 * 1024 * 1024 }
}

internal fun koboMetadataRevision(book: Book): String? {
    if (book.acquisitionUri?.startsWith("kobo:") == true)
        return runCatching { KoboDownloadReference.decode(book.acquisitionUri.substringAfter(':')).second }.getOrNull()
    return book.sourceBookId?.takeIf { book.sourceId == KoboSource.ID }
}

internal fun mayUseKoboCover(existing: String?, provider: String?): Boolean =
    existing.isNullOrBlank() || existing == provider || existing.toHttpUrlOrNull()?.host == "cdn.kobo.com" || existing.substringAfterLast('/').startsWith("provider-kobo-")

/** Only queue-generated technical names are replaced. Track ordering, URIs and user-supplied names stay intact. */
internal fun repairKoboTrackNames(tracks: List<AudioTrack>, providerNames: List<String>?): List<AudioTrack> = tracks.mapIndexed { index, track ->
    val stem = track.name.replace(Regex("\\.[A-Za-z0-9]{2,5}$"), "")
    val numbered = Regex("^\\d{3,}\\s*-\\s*(.+)$").matchEntire(stem)
    val content = numbered?.groupValues?.get(1) ?: stem
    val technical = Regex("^(?:\\d{5}|Chapter\\s*\\d+)$", RegexOption.IGNORE_CASE).matches(content)
    val title = providerNames?.takeIf { it.size == tracks.size }?.getOrNull(index)
    when {
        title != null && (technical || numbered != null) -> track.copy(name = title)
        technical -> track.copy(name = "Chapter ${index + 1}")
        numbered != null -> track.copy(name = content)
        else -> track
    }
}
