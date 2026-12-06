package app.mybooks.playback

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/** Dispatch only registered opaque schemes; ordinary/local transports retain their existing factory. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeDataSourceFactory(private val sources: Map<String, DataSource.Factory>, private val fallback: DataSource.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : DataSource {
        private var delegate: DataSource? = null
        private val listeners = mutableListOf<TransferListener>()
        override fun addTransferListener(listener: TransferListener) { listeners += listener; delegate?.addTransferListener(listener) }
        override fun open(dataSpec: DataSpec): Long {
            check(delegate == null) { "Audio source is already open" }
            val factory = dataSpec.uri.scheme?.let { sources[it] } ?: fallback
            val source = factory.createDataSource()
            delegate = source
            listeners.forEach(source::addTransferListener)
            return try { source.open(dataSpec) } catch (error: Exception) { source.close(); delegate = null; throw error }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = delegate?.read(buffer, offset, length) ?: androidx.media3.common.C.RESULT_END_OF_INPUT
        override fun getUri() = delegate?.uri
        override fun getResponseHeaders() = delegate?.responseHeaders.orEmpty()
        override fun close() { try { delegate?.close() } finally { delegate = null } }
    }
}
