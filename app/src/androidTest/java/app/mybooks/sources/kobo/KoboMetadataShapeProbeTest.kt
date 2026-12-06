package app.mybooks.sources.kobo

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.sources.auth.AndroidSecretStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicitly authorized read-only schema probe. It never writes credential, URL or response values. */
class KoboMetadataShapeProbeTest {
    @Test fun inspectRequestedOwnedRecordingSchema() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(InstrumentationRegistry.getArguments().getString("inspectKoboMetadata") == "true")
        val observations = JSONArray()
        fun type(value: Any?): String = when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> "object"
            is JSONArray -> "array"
            is Number -> "number"
            is Boolean -> "boolean"
            else -> "string"
        }
        fun shape(value: JSONObject): JSONObject = JSONObject().also { result ->
            value.keys().asSequence().sorted().forEach { key -> result.put(key, type(value.opt(key))) }
        }
        fun inspect(value: Any?) {
            when (value) {
                is JSONObject -> value.keys().forEach { key ->
                    val child = value.opt(key)
                    if (key in setOf("AudiobookMetadata", "AudioBookMetadata", "BookMetadata") && child is JSONObject)
                        observations.put(JSONObject().put("kind", key).put("fields", shape(child)))
                    inspect(child)
                }
                is JSONArray -> (0 until value.length()).forEach { inspect(value.opt(it)) }
            }
        }
        var stage = "library"
        try {
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .addInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (chain.request().url.host == "storeapi.kobo.com" && chain.request().url.encodedPath == "/v1/library/sync") {
                        val body = response.peekBody(8L * 1024 * 1024).string()
                        runCatching { inspect(JSONArray(body)) }
                    }
                    response
                }.build()
            val account = KoboAccount(AndroidSecretStore(app), client)
            val owned = account.library().single { it.title.equals("Automatic Noodle", true) }
            stage = "cover"
            val cover = owned.coverUrl
            val coverObservation = JSONObject().put("kind", "cover").put("present", !cover.isNullOrBlank())
            if (!cover.isNullOrBlank()) client.newCall(Request.Builder().url(cover).build()).execute().use { response ->
                val image = requireNotNull(response.body).byteStream().use { it.readNBytes(10 * 1024 * 1024 + 1) }
                val dimensions = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(image, 0, image.size, dimensions)
                coverObservation.put("httpStatus", response.code).put("imageContentType", response.body?.contentType()?.type == "image")
                    .put("decodes", dimensions.outWidth > 0 && dimensions.outHeight > 0)
            }
            observations.put(coverObservation)
            stage = "manifest"
            val request = Request.Builder().url(owned.manifestUrl).header("Authorization", "Bearer ${account.accessToken()}").build()
            client.newCall(request).execute().use { response ->
                check(response.code == 200) { "Manifest HTTP ${response.code}" }
                val bytes = requireNotNull(response.body).byteStream().use { it.readNBytes(8 * 1024 * 1024 + 1) }
                check(bytes.size <= 8 * 1024 * 1024)
                val root = JSONObject(bytes.toString(Charsets.UTF_8))
                val spine = root.optJSONArray("Spine")
                observations.put(JSONObject().put("kind", "manifest").put("fields", shape(root))
                    .put("chapterCount", spine?.length() ?: 0)
                    .put("firstChapterFields", spine?.optJSONObject(0)?.let(::shape) ?: JSONObject()))
                val navigation = root.optJSONArray("Navigation")
                if (spine != null && navigation != null) {
                    val ids = (0 until spine.length()).map { spine.getJSONObject(it).getInt("Id") }.toSet()
                    observations.put(JSONObject().put("kind", "navigationMapping")
                        .put("allPartIdsMatchSpine", (0 until navigation.length()).all { navigation.getJSONObject(it).optInt("PartId", -1) in ids })
                        .put("allTitlesNonBlank", (0 until navigation.length()).all { navigation.getJSONObject(it).optString("Title").isNotBlank() }))
                }
                listOf("Navigation", "TOC", "ToC", "TableOfContents", "Chapters").forEach { key ->
                    root.optJSONArray(key)?.let { array -> observations.put(JSONObject().put("kind", key)
                        .put("count", array.length()).put("firstEntryFields", array.optJSONObject(0)?.let(::shape) ?: JSONObject())) }
                }
            }
            File(app.getExternalFilesDir(null), "kobo-metadata-shape.json").writeText(observations.toString(2))
        } catch (error: Exception) {
            throw AssertionError("Metadata schema probe failed at $stage: ${error.javaClass.simpleName}")
        }
        Unit
    }
}
