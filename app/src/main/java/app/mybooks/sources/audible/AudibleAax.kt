package app.mybooks.sources.audible

import app.mybooks.sources.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant

/** Classic AAX delivery used by Libation and LibriSync when the modern licence is throttled.
 * Signed requests stay on the fixed API hosts. Download redirects never carry account headers.
 * Reference: Promises/LibriSync 0f36674, AudibleApi 95e1989 (see research notes).
 */
internal class AudibleAax(
    client: OkHttpClient,
    private val endpoints: AudibleEndpoints,
    private val clock: () -> Instant,
) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    suspend fun download(asin: String, credentials: AudibleCredentials): AudibleDownload = withContext(Dispatchers.IO) {
        val market = AudibleMarkets.byId(credentials.marketId) ?: throw unavailable()
        val libraryUrl = endpoints.base("api.audible.${market.domain}").newBuilder()
            .addPathSegments("1.0/library/$asin").addQueryParameter("response_groups", "product_attrs,relationships").build()
        val codec = call(signed(libraryUrl, credentials)) { response ->
            requireOk(response)
            val root = try { JSONObject(readBounded(response, 1024 * 1024).toString(Charsets.UTF_8)) }
            catch (_: Exception) { throw unavailable() }
            val item = root.optJSONObject("item") ?: root
            // The fallback is for a title the account owns, not an arbitrary catalog result.
            if (item.optString("asin") != asin) throw unavailable()
            selectCodec(item) ?: throw unavailable()
        }
        val cde = endpoints.base("cde-ta-g7g.amazon.com").newBuilder()
            .addPathSegments("FionaCDEServiceEngine/FSDownloadContent")
            .addQueryParameter("type", "AUDI").addQueryParameter("currentTransportMethod", "WIFI")
            .addQueryParameter("key", asin).addQueryParameter("codec", codec).build()
        val contentUrl = call(signed(cde, credentials)) { response ->
            if (response.code != 302) { requireOk(response); throw unavailable() }
            val location = response.header("Location") ?: throw unavailable()
            localizedUrl(location, market)
        }
        // CDE also returns 302 -> 200 text/html for unavailable formats. Reject that before caching
        // a licence or passing it to FFmpeg. Do not use Range: this endpoint rejects ranged probes.
        verifyAudio(contentUrl)
        val activation = endpoints.base("www.audible.com").newBuilder().addPathSegments("license/token")
            .addQueryParameter("action", "register").addQueryParameter("player_manuf", "Audible,Android")
            .addQueryParameter("player_model", "Android").build()
        val activationBytes = call(signed(activation, credentials)) { response ->
            requireOk(response)
            if (response.body?.contentType()?.toString()?.substringBefore(';') != "application/audible-activation") throw unavailable()
            parseActivation(readBounded(response, 64 * 1024))
        }
        AudibleDownload(contentUrl.toString(), "", "", "$asin.aax", null, activationBytes)
    }

    private fun verifyAudio(initial: HttpUrl) {
        var url = initial
        repeat(6) { hop ->
            val next = call(Request.Builder().url(url).header("User-Agent", "com.audible.playersdk.player/3.96.1").build()) { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    if (hop == 5) throw unavailable()
                    val resolved = response.header("Location")?.let { url.resolve(it) } ?: throw unavailable()
                    trustedUrl(resolved.toString())
                } else {
                    requireOk(response)
                    val type = response.body?.contentType()?.toString()?.substringBefore(';')?.lowercase()
                    if (type !in AUDIO_TYPES) throw unavailable()
                    val source = response.body?.source() ?: throw unavailable()
                    if (!source.request(12)) throw unavailable()
                    val header = source.readByteArray(12)
                    if (String(header, 4, 4, Charsets.US_ASCII) != "ftyp") throw unavailable()
                    null
                }
            }
            if (next == null) return
            url = next
        }
        throw unavailable()
    }

    private fun signed(url: HttpUrl, c: AudibleCredentials): Request {
        val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        return Request.Builder().url(url).apply {
            AudibleProtocol.signedHeaders("GET", path, "", c, clock()).forEach { (name, value) -> header(name, value) }
        }.build()
    }

    private fun <T> call(request: Request, consume: (Response) -> T): T = try {
        http.newCall(request).execute().use(consume)
    } catch (_: IOException) { throw SourceException.Network(IOException("Audible connection failed")) }

    private fun requireOk(response: Response) {
        when (response.code) {
            200 -> Unit
            429 -> throw SourceException.RateLimited(response.header("Retry-After")?.toIntOrNull())
            else -> throw unavailable()
        }
    }

    private fun readBounded(response: Response, limit: Int): ByteArray {
        val source = response.body?.source() ?: throw unavailable()
        source.request(limit.toLong() + 1)
        if (source.buffer.size > limit) throw unavailable()
        return source.buffer.readByteArray()
    }

    companion object {
        private val CODECS = listOf("LC_128_44100_stereo", "LC_64_44100_stereo", "LC_64_22050_stereo", "LC_32_22050_stereo", "aax")
        private val AUDIO_TYPES = setOf("audio/aax", "audio/vnd.audible.aax", "audio/audible", "audio/mp4", "application/octet-stream")
        internal fun selectCodec(item: JSONObject): String? {
            val list = item.optJSONArray("available_codecs") ?: return null
            val available = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("enhanced_codec") }
            return CODECS.firstOrNull { preferred -> available.any { it.equals(preferred, true) } }
        }

        internal fun localizedUrl(raw: String, market: AudibleMarket): HttpUrl {
            val url = trustedUrl(raw)
            // Only rewrite the exact CDS host; never replace strings in signed query parameters.
            if (url.host != "cds.audible.com" && url.host != "cds.audible.${market.domain}") throw unavailable()
            return url.newBuilder().host("cds.audible.${market.domain}").build()
        }

        internal fun parseActivation(bytes: ByteArray): String {
            if (bytes.size < 0x238) throw unavailable()
            val value = ByteBuffer.wrap(bytes, bytes.size - 0x238, 4).order(ByteOrder.LITTLE_ENDIAN).int
            return Integer.toUnsignedString(value, 16).padStart(8, '0')
        }

        private fun trustedUrl(raw: String): HttpUrl = AudibleLicense.validateContentUrl(raw)?.toHttpUrl()
            ?: throw AudibleDownloadException(AudibleDownloadException.Reason.BAD_URL)
        private fun unavailable() = AudibleDownloadException(AudibleDownloadException.Reason.AAX_UNAVAILABLE)
    }
}
