package app.mybooks.sources.librarything

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit one-shot operator smoke. Normally skipped; never part of automatic recommendation paging. */
class LibraryThingManualSmokeTest {
    @Test fun onePersonalKeyRequestWhenPrivatelyStaged(): Unit = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.libbydesignqa"))
        val input = File(context.cacheDir, "librarything-manual-smoke-input.json")
        assumeTrue("No privately staged one-shot input", input.exists())
        val raw = try { input.readText() } finally { input.delete() }
        val json = Json.parseToJsonElement(raw).jsonObject
        assumeTrue("One request was not explicitly enabled", json["allowOneRequest"]?.jsonPrimitive?.booleanOrNull == true)
        val key = json["key"]?.jsonPrimitive?.contentOrNull ?: error("Private input is missing its key")
        val secrets = AndroidSecretStore(context)
        // Independent encrypted slot; the listener's real connection/preferences are never touched.
        val isolatedSecrets = object : SecretStore {
            override fun read(key: String) = secrets.read("librarything.manual-smoke")
            override fun write(key: String, value: String) = secrets.write("librarything.manual-smoke", value)
            override fun delete(key: String) = secrets.delete("librarything.manual-smoke")
        }
        val cache = File(context.cacheDir, "librarything-manual-smoke-results").apply { deleteRecursively() }
        val account = LibraryThingConnection.forTest(isolatedSecrets, invalidate = { cache.deleteRecursively() })
        var dispatches = 0
        val actualTransport = LibraryThingHttpTransport()
        val quotaFile = File(context.noBackupFilesDir, "librarything-quota.json")
        try {
            account.saveKey(key)
            val client = LibraryThingRecommendations(account, LibraryThingQuota(quotaFile), LibraryThingTransport { credential, isbns ->
                check(++dispatches == 1) { "Manual smoke may dispatch only once" }
                actualTransport.request(credential, isbns)
            }, OpenLibraryIsbnResolver(File(context.filesDir, "librarything-isbn-cache")), cache, debounceMillis = 0)
            val result = client.load(listOf(
                CatalogBook("reading-starters", "dune", "Dune", "Frank Herbert", isbn = "9780441172719"),
                CatalogBook("reading-starters", "left", "The Left Hand of Darkness", "Ursula K. Le Guin", isbn = "9780441478125"),
            ), metadataEnabled = true)
            val quota = runCatching { Json.decodeFromString<LibraryThingQuotaState>(quotaFile.readText()).dispatched.size }.getOrDefault(0)
            val summary = buildJsonObject {
                put("dispatched", dispatches); put("returnedCount", result.books.size); put("quotaRecordedAttempts", quota)
                put("hasWarning", result.warning != null)
                put("books", buildJsonArray { result.books.forEach { book -> add(buildJsonObject {
                    put("title", book.title); put("supportedByBothInputs", result.support[app.mybooks.sources.catalogWorkKey(book)]?.size == 2)
                }) } })
            }
            File(context.cacheDir, "librarything-manual-smoke-safe-result.json").writeText(summary.toString())
            Log.i("LibraryThingManualSmoke", summary.toString())
        } finally {
            account.disconnect()
            isolatedSecrets.delete("unused")
            input.delete(); cache.deleteRecursively()
        }
    }
}
