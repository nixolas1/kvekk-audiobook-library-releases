package app.mybooks.downloads

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Bytes that sniff as MP3 (ID3 header) followed by deterministic filler. */
fun audioBytes(size: Int, seed: Int = 1): ByteArray {
    val b = ByteArray(size) { ((it * 31 + seed) and 0xFF).toByte() }
    "ID3".forEachIndexed { i, c -> b[i] = c.code.toByte() }
    return b
}

/** Serves [content] with Range / If-Range support, recording every request. */
class RangeDispatcher(
    var content: ByteArray,
    var etag: String? = "\"v1\"",
    private val throttleBytes: Long = 0,
    private val throttleMs: Long = 0,
    var ignoreRange: Boolean = false,
    var path: String = "/book.mp3",
) : Dispatcher() {
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        if (request.path != path) return MockResponse().setResponseCode(404)
        val range = request.getHeader("Range")
        val ifRange = request.getHeader("If-Range")
        val full = content
        val r = MockResponse().setHeader("Content-Type", "audio/mpeg").setHeader("Accept-Ranges", "bytes")
        etag?.let { r.setHeader("ETag", it) }
        val start = Regex("bytes=(\\d+)-").find(range.orEmpty())?.groupValues?.get(1)?.toLong()
        val body: ByteArray
        if (start != null && !ignoreRange && (ifRange == null || ifRange == etag)) {
            body = full.copyOfRange(start.toInt(), full.size)
            r.setResponseCode(206).setHeader("Content-Range", "bytes $start-${full.size - 1}/${full.size}")
        } else {
            body = full
            r.setResponseCode(200)
        }
        r.setBody(Buffer().write(body))
        if (throttleBytes > 0) r.throttleBody(throttleBytes, throttleMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return r
    }
}

/** Publishes by copying into a plain directory; mimics the SAF contract without Android. */
internal class DirPublisher(val dest: File) : AssetPublisher {
    var writable: String? = null
    val deleted = CopyOnWriteArrayList<String>()
    override fun checkWritable(destination: String): String? = writable
    override fun publish(
        destination: String, bookDir: String, src: File, name: String, mime: String,
        onCreated: (String) -> Unit, onProgress: (Long) -> Unit, checkActive: () -> Unit,
    ): DownloadedAudio {
        writable?.let { throw PublishException(it, needsStorageAccess = true) }
        val dir = File(dest, FileNames.sanitize(bookDir)).also { it.mkdirs() }
        var out = File(dir, FileNames.sanitize(name))
        var n = 1
        while (out.exists()) out = File(dir, FileNames.withSuffix(FileNames.sanitize(name), ++n))
        onCreated(out.toURI().toString())
        checkActive()
        src.copyTo(out)
        return DownloadedAudio(out.toURI().toString(), out.name, mime)
    }

    override fun deleteCreated(uri: String) {
        deleted += uri
        runCatching { File(java.net.URI(uri)).takeIf { it.isFile }?.delete() }
    }
}
