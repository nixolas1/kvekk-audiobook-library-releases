package app.mybooks.assistant

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.GenerateContentResponse
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.UsageMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.jvm.internal.DefaultConstructorMarker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class NanoEngineTest {

    @Test
    fun statusMapsFeatureStatusValues() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        val engine = backend.engine()
        assertEquals(NanoStatus.READY, engine.status())
        backend.statusCode = FeatureStatus.DOWNLOADABLE
        assertEquals(NanoStatus.DOWNLOADABLE, engine.status())
        backend.statusCode = FeatureStatus.DOWNLOADING
        assertEquals(NanoStatus.DOWNLOADING, engine.status())
        backend.statusCode = FeatureStatus.UNAVAILABLE
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
        backend.statusCode = 42
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
    }

    @Test
    fun statusFailuresBecomeUnavailable() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        backend.onStatus = { throw GenAiException(IllegalStateException("binding"), GenAiException.ErrorCode.NOT_AVAILABLE) }
        assertEquals(NanoStatus.UNAVAILABLE, backend.engine().status())
        backend.onStatus = { delay(60_000); FeatureStatus.AVAILABLE }
        val engine = NanoEngine(backend, statusTimeoutMs = 100, downloadTimeoutMs = 1_000, generateTimeoutMs = 1_000)
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
    }

    @Test
    fun statusNeverStartsDownloads() = runBlocking {
        val backend = FakeBackend(FeatureStatus.DOWNLOADABLE)
        val engine = backend.engine()
        assertEquals(NanoStatus.DOWNLOADABLE, engine.status())
        assertEquals(NanoStatus.DOWNLOADABLE, engine.status())
        assertEquals(0, backend.downloadCalls)
    }

    @Test
    fun generateRequiresReadyModelAndNeverDownloads() = runBlocking {
        val backend = FakeBackend(FeatureStatus.DOWNLOADABLE)
        val engine = backend.engine()
        assertNull(engine.generate("Summarize chapter one"))
        assertEquals(0, backend.generateCalls)
        assertEquals(0, backend.downloadCalls)
        backend.statusCode = FeatureStatus.DOWNLOADING
        assertNull(engine.generate("Summarize chapter two"))
        assertEquals(0, backend.generateCalls)
    }

    @Test
    fun generateReturnsModelText() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        backend.onGenerate = { prompt -> "answer for length ${prompt.length}" }
        assertEquals("answer for length 3", backend.engine().generate("abc"))
        assertEquals(1, backend.generateCalls)
    }

    @Test
    fun generateReturnsNullOnBackendFailure() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        backend.onGenerate = { throw GenAiException(IllegalStateException("busy"), GenAiException.ErrorCode.BUSY) }
        val engine = backend.engine()
        assertNull(engine.generate("hello"))
        assertEquals(NanoStatus.READY, engine.status())
    }

    @Test
    fun generateIsSingleFlight() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        backend.onGenerate = {
            started.complete(Unit)
            gate.await()
            "first"
        }
        val engine = backend.engine()
        val first = async { engine.generate("first prompt") }
        started.await()
        assertNull(engine.generate("second prompt"))
        assertEquals(NanoStatus.BUSY, engine.status())
        assertEquals(1, backend.generateCalls)
        gate.complete(Unit)
        assertEquals("first", first.await())
        assertEquals(NanoStatus.READY, engine.status())
    }

    @Test
    fun generateTimesOutAndReleasesEngine() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        backend.onGenerate = {
            delay(60_000)
            "late"
        }
        val engine = NanoEngine(backend, statusTimeoutMs = 1_000, downloadTimeoutMs = 1_000, generateTimeoutMs = 100)
        assertNull(engine.generate("hello"))
        assertEquals(NanoStatus.READY, engine.status())
    }

    @Test
    fun cancellationReleasesEngine() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        val started = CompletableDeferred<Unit>()
        backend.onGenerate = {
            started.complete(Unit)
            awaitCancellation()
        }
        val engine = backend.engine()
        val job = launch { engine.generate("hello") }
        started.await()
        job.cancelAndJoin()
        assertEquals(NanoStatus.READY, engine.status())
        backend.onGenerate = { "second" }
        assertEquals("second", engine.generate("again"))
    }

    @Test
    fun downloadReportsReadyAfterCompletion() = runBlocking {
        val backend = FakeBackend(FeatureStatus.DOWNLOADABLE)
        backend.onDownload = { backend.statusCode = FeatureStatus.AVAILABLE }
        assertEquals(NanoStatus.READY, backend.engine().download())
        assertEquals(1, backend.downloadCalls)
    }

    @Test
    fun downloadFailureReportsCurrentStatus() = runBlocking {
        val backend = FakeBackend(FeatureStatus.DOWNLOADABLE)
        backend.onDownload = { throw GenAiException(IllegalStateException("offline"), GenAiException.ErrorCode.NOT_AVAILABLE) }
        val engine = backend.engine()
        assertEquals(NanoStatus.DOWNLOADABLE, engine.download())
        assertEquals(NanoStatus.DOWNLOADABLE, engine.status())
    }

    @Test
    fun downloadIsSingleFlight() = runBlocking {
        val backend = FakeBackend(FeatureStatus.DOWNLOADABLE)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        backend.onDownload = {
            started.complete(Unit)
            gate.await()
            backend.statusCode = FeatureStatus.AVAILABLE
        }
        val engine = backend.engine()
        val first = async { engine.download() }
        started.await()
        assertEquals(NanoStatus.BUSY, engine.download())
        assertEquals(NanoStatus.BUSY, engine.status())
        assertEquals(1, backend.downloadCalls)
        gate.complete(Unit)
        assertEquals(NanoStatus.READY, first.await())
    }

    @Test
    fun closeDisablesEngineAndReleasesBackend() = runBlocking {
        val backend = FakeBackend(FeatureStatus.AVAILABLE)
        val engine = backend.engine()
        engine.close()
        engine.close()
        assertEquals(1, backend.closeCalls)
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
        assertNull(engine.generate("hello"))
        assertEquals(NanoStatus.UNAVAILABLE, engine.download())
        assertEquals(0, backend.generateCalls)
        assertEquals(0, backend.downloadCalls)
    }

    // The sheet constructs NanoEngine() while composing and closes it while dismissing, so an unsupported
    // device must reach the ML Kit backend's failure paths rather than throw from Generation.getClient().

    @Test
    fun mlKitBackendCreatesClientLazily() = runBlocking {
        var attempts = 0
        val engine = NanoEngine(MlKitNanoBackend { attempts++; error("client must stay unused") })
        assertEquals(0, attempts)
        engine.close()
        assertEquals(0, attempts)
    }

    @Test
    fun mlKitBackendReportsUnavailableWhenClientCreationFails() = runBlocking {
        var attempts = 0
        val engine = NanoEngine(MlKitNanoBackend {
            attempts++
            throw GenAiException(IllegalStateException("no AICore"), GenAiException.ErrorCode.NOT_AVAILABLE)
        })
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
        assertNull(engine.generate("hello"))
        assertEquals(NanoStatus.UNAVAILABLE, engine.download())
        assertTrue(attempts > 0)
        val beforeClose = attempts
        engine.close()
        assertEquals(beforeClose, attempts)
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
    }

    @Test
    fun mlKitBackendMapsModelStatusDownloadAndText() = runBlocking {
        var status = FeatureStatus.DOWNLOADABLE
        var closed = 0
        val engine = NanoEngine(MlKitNanoBackend {
            fakeGenerativeModel(status = { status }, text = "model text", onDownload = { status = FeatureStatus.AVAILABLE }, onClose = { closed++ })
        })
        assertEquals(NanoStatus.DOWNLOADABLE, engine.status())
        assertEquals(NanoStatus.READY, engine.download())
        assertEquals("model text", engine.generate("hello"))
        engine.close()
        assertEquals(1, closed)
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
    }

    @Test
    fun mlKitBackendReportsStatusAfterDownloadFailure() = runBlocking {
        val failure = GenAiException(IllegalStateException("offline"), GenAiException.ErrorCode.NOT_AVAILABLE)
        val engine = NanoEngine(MlKitNanoBackend {
            fakeGenerativeModel(status = { FeatureStatus.DOWNLOADABLE }, download = flowOf(DownloadStatus.DownloadFailed(failure)))
        })
        assertEquals(NanoStatus.DOWNLOADABLE, engine.download())
    }

    @Test
    fun mlKitBackendCloseSurvivesThrowingModel() = runBlocking {
        var closed = 0
        val engine = NanoEngine(MlKitNanoBackend {
            fakeGenerativeModel(status = { FeatureStatus.AVAILABLE }, onClose = { closed++; throw IllegalStateException("already closed") })
        })
        assertEquals(NanoStatus.READY, engine.status())
        engine.close()
        assertEquals(1, closed)
        assertEquals(NanoStatus.UNAVAILABLE, engine.status())
    }
}

private class FakeBackend(var statusCode: Int = FeatureStatus.UNAVAILABLE) : NanoBackend {
    var downloadCalls = 0
    var generateCalls = 0
    var closeCalls = 0
    var onStatus: (suspend () -> Int)? = null
    var onDownload: suspend () -> Unit = {}
    var onGenerate: suspend (String) -> String? = { null }

    override suspend fun checkStatus(): Int = onStatus?.invoke() ?: statusCode

    override suspend fun download() {
        downloadCalls++
        onDownload()
    }

    override suspend fun generate(prompt: String): String? {
        generateCalls++
        return onGenerate(prompt)
    }

    override fun close() {
        closeCalls++
    }
}

private fun FakeBackend.engine(
    statusTimeoutMs: Long = 5_000,
    downloadTimeoutMs: Long = 5_000,
    generateTimeoutMs: Long = 5_000,
) = NanoEngine(this, statusTimeoutMs, downloadTimeoutMs, generateTimeoutMs)

/** A stand-in for AICore's model behind the real [GenerativeModel] interface; no device or Play services needed. */
private fun fakeGenerativeModel(status: () -> Int, text: String? = null,
                                download: Flow<DownloadStatus> = flowOf(DownloadStatus.DownloadCompleted),
                                onDownload: () -> Unit = {}, onClose: () -> Unit = {}): GenerativeModel =
    Proxy.newProxyInstance(GenerativeModel::class.java.classLoader, arrayOf(GenerativeModel::class.java)) { _, method, _ ->
        when (method.name) {
            "checkStatus" -> status()
            "download" -> { onDownload(); download }
            "generateContent" -> text?.let { GenerateContentResponse.create(listOf(candidate(it)), emptyList(), UsageMetadata(0, 0, 0)) }
            "close" -> { onClose(); null }
            "toString" -> "FakeGenerativeModel"
            else -> error("Unexpected GenerativeModel call: ${method.name}")
        }
    } as GenerativeModel

/** The library hides [Candidate]'s Kotlin constructor, so the real value is built through its JVM constructor. */
private fun candidate(text: String): Candidate = Candidate::class.java
    .getDeclaredConstructor(String::class.java, List::class.java, Integer::class.java, DefaultConstructorMarker::class.java)
    .apply { isAccessible = true }
    .newInstance(text, emptyList<Any>(), null, null)
