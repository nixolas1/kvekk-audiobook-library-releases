package app.mybooks.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.util.UUID

/** Fetches served tracks over the device's LAN address the way a Cast receiver does. Needs Wi-Fi. */
@RunWith(AndroidJUnit4::class)
class CastMediaServerDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Raw socket: the app's network security config forbids cleartext for its own HTTP clients. */
    private fun get(url: Uri, vararg headers: String): Pair<String, ByteArray> =
        Socket(url.host!!.trim('[', ']'), url.port).use { socket ->
            socket.soTimeout = 10_000
            val request = "GET ${url.encodedPath} HTTP/1.1\r\nHost: ${url.host}\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n"
            socket.getOutputStream().write(request.toByteArray())
            val raw = ByteArrayOutputStream().also { socket.getInputStream().copyTo(it) }.toByteArray()
            val split = (0 until raw.size - 3).first { raw[it] == '\r'.code.toByte() && raw[it + 1] == '\n'.code.toByte() && raw[it + 2] == '\r'.code.toByte() && raw[it + 3] == '\n'.code.toByte() }
            String(raw, 0, split) to raw.copyOfRange(split + 4, raw.size)
        }

    @Test fun servesRegisteredFilesWithRangesAndHidesEverythingElse() {
        val file = File(context.cacheDir, "cast-${UUID.randomUUID()}.mp3")
        val bytes = ByteArray(4_000_000) { (it % 251).toByte() }
        file.writeBytes(bytes)
        val server = CastMediaServer(context)
        try {
            val url = server.urlFor(Uri.fromFile(file), "audio/mpeg")
            assumeNotNull(url)
            url!!
            assertEquals("http", url.scheme)
            assertFalse(url.host!!.startsWith("127."))

            val (head, body) = get(url)
            assertTrue(head, head.startsWith("HTTP/1.1 200"))
            assertTrue(head, head.contains("Content-Type: audio/mpeg"))
            assertTrue(head, head.contains("Accept-Ranges: bytes"))
            assertArrayEquals(bytes, body)

            val (partHead, part) = get(url, "Range: bytes=150000-150099")
            assertTrue(partHead, partHead.startsWith("HTTP/1.1 206"))
            assertTrue(partHead, partHead.contains("Content-Range: bytes 150000-150099/4000000"))
            assertArrayEquals(bytes.copyOfRange(150_000, 150_100), part)

            assertTrue(get(url, "Range: bytes=4000000-").first.startsWith("HTTP/1.1 416"))
            // A receiver hanging up mid-body must not take down the app or the server.
            repeat(3) {
                Socket(url.host!!.trim('[', ']'), url.port).use { socket ->
                    socket.setSoLinger(true, 0)
                    socket.getOutputStream().write("GET ${url.encodedPath} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                    socket.getInputStream().read(ByteArray(64))
                }
            }
            Thread.sleep(300)
            assertArrayEquals(bytes, get(url).second)
            val wrongToken = url.buildUpon().path("/0000/" + url.lastPathSegment).build()
            assertTrue(get(wrongToken).first.startsWith("HTTP/1.1 404"))
            val unknown = url.buildUpon().path(url.encodedPath!!.substringBeforeLast('/') + "/99.mp3").build()
            assertTrue(get(unknown).first.startsWith("HTTP/1.1 404"))
        } finally {
            server.stop()
            file.delete()
        }
    }
}
