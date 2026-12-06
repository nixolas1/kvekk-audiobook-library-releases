package app.mybooks.sources.libro

import app.mybooks.sources.FetchResult
import app.mybooks.sources.HttpFetcher
import app.mybooks.sources.OkHttpFetcher
import app.mybooks.sources.UrlPolicy
import okhttp3.OkHttpClient
import okhttp3.Request

/** Public catalog requests identify Kvekk and carry the protocol version, without account credentials. */
internal class LibroCatalogFetcher(client: OkHttpClient = OkHttpClient()) : HttpFetcher {
    private val delegate = OkHttpFetcher(client.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).addInterceptor { chain ->
        chain.proceed(publicRequest(chain.request()))
    }.build())
    override suspend fun get(url: String, allowedHosts: Set<String>): FetchResult {
        val target = UrlPolicy.requireAllowedHttps(url, setOf("libro.fm"), "Libro.fm catalog URL")
        require(target.encodedPath == "/api/v12/explore/search" || Regex("/api/v12/explore/audiobook_details/[0-9]{13}").matches(target.encodedPath)) {
            "Unsupported Libro.fm public catalog endpoint."
        }
        return delegate.get(url, setOf("libro.fm"))
    }
    companion object {
        const val APP_VERSION = "7.37.4"
        internal fun publicRequest(request: Request): Request = request.newBuilder()
            .header("Accept", "application/json")
            .header("User-Agent", "Kvekk/1.0 (Android; audiobook catalog)")
            .header("X-LibroFm-AppVer", APP_VERSION)
            .removeHeader("Authorization").removeHeader("Cookie").build()
    }
}
