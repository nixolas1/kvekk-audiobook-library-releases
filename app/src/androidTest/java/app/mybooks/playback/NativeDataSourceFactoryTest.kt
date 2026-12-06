package app.mybooks.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.NativeSourceIntegration
import app.mybooks.sources.NativeSourceRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeDataSourceFactoryTest {
    private class FixtureSource(private val bytes: ByteArray, private val fail: Boolean = false) : DataSource {
        var opens = 0; var closes = 0; var listeners = 0
        private var at = 0
        private var current: Uri? = null
        override fun addTransferListener(listener: TransferListener) { listeners++ }
        override fun open(spec: DataSpec): Long { opens++; current = spec.uri; if (fail) throw IOException("Fixture open failure"); return bytes.size.toLong() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (at == bytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, bytes.size - at); bytes.copyInto(buffer, offset, at, at + count); at += count; return count
        }
        override fun getUri() = current
        override fun getResponseHeaders() = emptyMap<String, List<String>>()
        override fun close() { closes++; current = null }
    }
    private fun checkQa() { check(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.mybooks.redesignqa") }
    @Test fun secondNativeSchemeAndOrdinaryFileActuallyOpenReadAndCloseThroughDispatcher() {
        checkQa()
        val second = FixtureSource(byteArrayOf(2, 4, 6)); val local = FixtureSource(byteArrayOf(1, 3))
        val registry = NativeSourceRegistry(listOf(NativeSourceIntegration("second-server", playbackDataSources = mapOf("second" to DataSource.Factory { second }))))
        val factory = NativeDataSourceFactory(registry.playbackDataSources, DataSource.Factory { local })
        val native = factory.createDataSource(); assertEquals(3L, native.open(DataSpec(Uri.parse("second://recording/0"))))
        val bytes = ByteArray(3); assertEquals(3, native.read(bytes, 0, 3)); assertArrayEquals(byteArrayOf(2, 4, 6), bytes)
        assertEquals(C.RESULT_END_OF_INPUT, native.read(bytes, 0, 3)); native.close()
        assertEquals(1, second.opens); assertEquals(1, second.closes); assertEquals(0, local.opens)
        val ordinary = factory.createDataSource(); assertEquals(2L, ordinary.open(DataSpec(Uri.parse("content://fixture/audio"))))
        val localBytes = ByteArray(2); assertEquals(2, ordinary.read(localBytes, 0, 2)); assertArrayEquals(byteArrayOf(1, 3), localBytes); ordinary.close()
        assertEquals(1, local.opens); assertEquals(1, local.closes)
    }
    @Test fun failedNativeOpenClosesFailedDelegateAndNeverFallsBack() {
        checkQa()
        val broken = FixtureSource(byteArrayOf(), fail = true); var fallbacks = 0
        val source = NativeDataSourceFactory(mapOf("second" to DataSource.Factory { broken }), DataSource.Factory { fallbacks++; FixtureSource(byteArrayOf(1)) }).createDataSource()
        try { source.open(DataSpec(Uri.parse("second://recording/0"))); fail("Expected failure") } catch (_: IOException) { }
        source.close()
        assertEquals(1, broken.opens); assertEquals(1, broken.closes); assertEquals(0, fallbacks)
    }
}
