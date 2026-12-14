package app.mybooks.companion

import app.mybooks.sources.MetadataText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

class CompanionUnreachable(message: String = "Companion book mirrors are unreachable", cause: Throwable? = null) : IOException(message, cause)
class CompanionDownloadException(message: String) : IOException(message)
class CompanionNotFound : IOException("No compatible EPUB edition found")

fun interface CompanionFetcher {
    suspend fun get(url: HttpUrl, referer: HttpUrl?): String
}

object CompanionUserAgent {
    fun current(): String {
        val version = runCatching { Class.forName("app.mybooks.BuildConfig").getField("VERSION_NAME").get(null) as String }.getOrDefault("unknown")
        return "Kvekk/$version (Android; +https://kvekk.no)"
    }
}

class OkCompanionFetcher(allowedHosts: Set<String>, private val userAgent: String) : CompanionFetcher {
    private val hosts = allowedHosts.map { it.lowercase() }.toSet()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()

    override suspend fun get(url: HttpUrl, referer: HttpUrl?): String = withContext(Dispatchers.IO) {
        var current = url
        repeat(6) {
            require(current.host.lowercase() in hosts) { "Companion host is not allowed" }
            val response = companionResponse(client.newCall(companionRequest(current, referer, userAgent)))
            response.use {
                if (it.code in redirectCodes) {
                    current = current.resolve(it.header("Location") ?: throw IOException("Missing redirect location"))
                        ?: throw IOException("Invalid redirect")
                    if (current.host.lowercase() !in hosts || (url.isHttps && !current.isHttps)) throw IOException("Foreign companion redirect refused")
                } else {
                    if (!it.isSuccessful) throw IOException("Companion HTTP ${it.code}")
                    val body = it.body ?: throw IOException("Empty companion response")
                    val source = body.source()
                    val buffer = okio.Buffer()
                    while (buffer.size <= 2L * 1024 * 1024 && source.read(buffer, 8192) != -1L) { }
                    val bytes = buffer.readByteArray()
                    if (bytes.size > 2 * 1024 * 1024) throw IOException("Companion response too large")
                    return@withContext bytes.toString(Charsets.UTF_8)
                }
            }
        }
        throw IOException("Too many companion redirects")
    }
}

internal val redirectCodes = setOf(301, 302, 303, 307, 308)
internal fun companionRequest(url: HttpUrl, referer: HttpUrl?, ua: String = CompanionUserAgent.current()): Request =
    Request.Builder().url(url).header("User-Agent", ua).header("Accept-Language", "en")
        .apply { if (referer != null) header("Referer", referer.toString()) }.build()

internal suspend fun companionResponse(call: Call): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }
    })
}

class LibGenClient(val fetcher: CompanionFetcher, val mirrors: List<HttpUrl>) {
    @Volatile private var preferred: HttpUrl? = null

    suspend fun search(query: String, enough: ((List<LibGenResult>) -> Boolean)? = null): List<LibGenResult> {
        var complete = false
        var failure: Exception? = null
        val collected = mutableListOf<LibGenResult>()
        for (mirror in (listOfNotNull(preferred) + mirrors).distinct()) try {
            val url = mirror.newBuilder().encodedPath("/index.php").query(null).addQueryParameter("req", query)
                .addQueryParameter("columns[]", "t").addQueryParameter("columns[]", "a")
                .addQueryParameter("columns[]", "s").addQueryParameter("columns[]", "i")
                .addQueryParameter("objects[]", "f").addQueryParameter("topics[]", "l")
                .addQueryParameter("topics[]", "f").addQueryParameter("topics[]", "m")
                .addQueryParameter("filesuns", "all").addQueryParameter("curtab", "f")
                .addQueryParameter("order", "filesize").addQueryParameter("ordermode", "desc").build()
            var pageCount = 1
            var pageNumber = 1
            do {
                val pageUrl = if (pageNumber == 1) url else url.newBuilder().addQueryParameter("page", pageNumber.toString()).build()
                val doc = Jsoup.parse(fetcher.get(pageUrl, null), pageUrl.toString(), Parser.htmlParser())
                val table = doc.selectFirst("table#tablelibgen") ?: throw IOException("Missing LibGen results table")
                val pageResults = table.select("tr").mapNotNull { row ->
                    val cells = row.children().filter { it.tagName() == "td" }
                    if (cells.size != 9) return@mapNotNull null
                    val title = cells[0].selectFirst("a[href^=edition.php]") ?: return@mapNotNull null
                    val link = cells[8].selectFirst("a[title=libgen][href^=/ads.php?md5=]") ?: return@mapNotNull null
                    val md5 = mirror.resolve(link.attr("href").takeIf { it.length <= 2048 } ?: return@mapNotNull null)?.queryParameter("md5")?.lowercase()
                        ?.takeIf { Regex("[a-f0-9]{32}").matches(it) } ?: return@mapNotNull null
                    val size = MetadataText.line((cells[6].selectFirst("a[href^=/file.php?id=]") ?: cells[6]).text(), 32)
                    val id = Regex("ID:\\s*(\\d+)").find(MetadataText.line(title.attr("title")))?.groupValues?.get(1)
                        ?: Regex("\\bf\\s+(\\d+)").find(MetadataText.line(cells[0].text()))?.groupValues?.get(1).orEmpty()
                    LibGenResult(MetadataText.line(title.ownText()), MetadataText.line(cells[1].text(), MetadataText.MAX_AUTHOR), companionSeries(cells[0].selectFirst("b")?.text().orEmpty()),
                        MetadataText.line(cells[3].text(), 10).toIntOrNull(), MetadataText.line(cells[4].text(), 60), MetadataText.line(cells[7].text(), 16), size,
                        parseCompanionSize(size), MetadataText.line(cells[5].text(), 10).toIntOrNull() ?: 0, md5, id)
                }
                collected += pageResults
                if (enough?.invoke(collected) == true) {
                    preferred = mirror
                    return collected.distinctBy { it.md5 }
                }
                if (pageNumber == 1) pageCount = Regex("new Paginator\\(\\s*\"[^\"]+\"\\s*,\\s*([0-9]+)")
                    .find(doc.select("script").joinToString(" ") { it.data() })?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                pageNumber++
            } while (pageNumber <= minOf(pageCount, 8))
            complete = complete || pageNumber > pageCount
            if (collected.isNotEmpty() && enough == null) {
                preferred = mirror
                return collected.distinctBy { it.md5 }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { failure = e }
        // Keep successful earlier rows even when a subsequent page or mirror fails.
        if ((enough == null && collected.isNotEmpty()) || complete) return collected.distinctBy { it.md5 }
        throw CompanionUnreachable(cause = failure)
    }

    suspend fun downloadUrl(md5: String): HttpUrl {
        require(Regex("[a-fA-F0-9]{32}").matches(md5)) { "Invalid companion MD5" }
        for (mirror in (listOfNotNull(preferred) + mirrors).distinct()) try {
            val page = mirror.newBuilder().encodedPath("/ads.php").query(null).addQueryParameter("md5", md5).build()
            val doc = Jsoup.parse(fetcher.get(page, page), page.toString(), Parser.htmlParser())
            val target = doc.select("a[href]").mapNotNull { page.resolve(it.attr("href")) }.firstOrNull {
                it.host == mirror.host && it.scheme == mirror.scheme && it.port == mirror.port && it.encodedPath == "/get.php" &&
                    it.queryParameter("md5").equals(md5, true) && !it.queryParameter("key").isNullOrBlank()
            } ?: throw IOException("No companion download link")
            preferred = mirror
            return target
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        throw CompanionUnreachable("No reachable companion download page")
    }
}

internal fun parseCompanionSize(text: String): Long? {
    val match = Regex("([\\d.,]+)\\s*(GB|MB|KB|B)", RegexOption.IGNORE_CASE).find(text) ?: return null
    val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val scale = when (match.groupValues[2].uppercase()) { "GB" -> 1_000_000_000L; "MB" -> 1_000_000L; "KB" -> 1_000L; else -> 1L }
    return (value * scale).toLong()
}
