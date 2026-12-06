package app.mybooks.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.mybooks.sources.audiobookshelf.AudiobookshelfRepository
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/** Stable abs URIs contain only local book identity; scoped URLs and credentials are resolved at open. */
@androidx.annotation.OptIn(UnstableApi::class)
class AudiobookshelfDataSource(private val repository: AudiobookshelfRepository) : BaseDataSource(true) {
    private var response: Response? = null
    private var stream: InputStream? = null
    private var uri: Uri? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    override fun open(dataSpec: DataSpec): Long {
        require(dataSpec.position >= 0 && (dataSpec.length == C.LENGTH_UNSET.toLong() || dataSpec.length > 0))
        transferInitializing(dataSpec)
        val bookId = dataSpec.uri.host ?: throw IOException("Invalid server book reference")
        val index = dataSpec.uri.lastPathSegment?.toIntOrNull()?.takeIf { it >= 0 } ?: throw IOException("Invalid server track reference")
        try {
            val opened = runBlocking {
                val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else Math.addExact(dataSpec.position, dataSpec.length - 1).toString()
                repository.openTrack(bookId, index, if (dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()) "bytes=${dataSpec.position}-$end" else null)
            }
            response = opened
            if (!opened.isSuccessful) throw IOException("Server audio request failed (${opened.code})")
            val body = opened.body ?: throw IOException("Server returned no audio")
            val input = body.byteStream()
            // A server may ignore Range. Skip bytes rather than replaying from the beginning.
            if (opened.code == 200 && dataSpec.position > 0) {
                var skip = dataSpec.position
                while (skip > 0) { val n = input.skip(skip); if (n > 0) skip -= n else if (input.read() >= 0) skip-- else throw IOException("Server audio position exceeds file length") }
            } else if (opened.code == 206) {
                val start = opened.header("Content-Range")?.substringAfter("bytes ")?.substringBefore('-')?.toLongOrNull()
                if (start != dataSpec.position) throw IOException("Server returned the wrong audio position")
            }
            stream = input; uri = dataSpec.uri
            val length = body.contentLength().takeIf { it >= 0 }?.minus(if (opened.code == 200) dataSpec.position else 0)
            if (length != null && length < 0) throw IOException("Server audio position exceeds file length")
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else length ?: C.LENGTH_UNSET.toLong()
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) { close(); throw IOException("Cannot open this server audiobook. Check the connection and account.", e) }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = stream?.read(buffer, offset, if (remaining >= 0) minOf(length.toLong(), remaining).toInt() else length) ?: return C.RESULT_END_OF_INPUT
        if (count < 0) { if (remaining > 0) throw java.io.EOFException("Server audio ended before the declared length") else return C.RESULT_END_OF_INPUT }
        if (remaining >= 0) remaining -= count
        bytesTransferred(count); return count
    }
    override fun getUri(): Uri? = uri
    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap() // Never expose authorization or cookies.
    override fun close() {
        try { response?.close() } finally { response = null; stream = null; if (uri != null) { uri = null; transferEnded() } }
    }
}
