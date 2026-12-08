package app.mybooks

/** Direct-distribution companion services; absent from the Play application. */
open class CompanionApplication : android.app.Application() {
    val companion by lazy {
        val mirrors = listOf("https://libgen.la", "https://libgen.li", "https://libgen.vg").map { with(okhttp3.HttpUrl) { it.toHttpUrl() } }
        app.mybooks.companion.CompanionRepository(
            app.mybooks.companion.LibGenClient(
                app.mybooks.companion.OkCompanionFetcher(setOf("libgen.la", "libgen.li", "libgen.vg"), app.mybooks.companion.CompanionUserAgent.current()),
                mirrors,
            ),
            app.mybooks.companion.CompanionDownloader(okhttp3.OkHttpClient.Builder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()),
            app.mybooks.companion.CompanionStore(java.io.File(filesDir, "companion")),
        )
    }
}
