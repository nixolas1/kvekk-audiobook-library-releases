package app.mybooks.downloads

import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

class ProtectedAudioEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    private val key = "01".repeat(16)
    private val iv = "02".repeat(16)
    private fun encryptedFixture() = ByteArray(128).apply {
        byteArrayOf(0, 0, 0, 32).copyInto(this)
        "ftypaaxc".toByteArray().copyInto(this, 4)
    }

    private fun playableAaxcFixture(): ByteArray {
        fun be(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
        fun box(type: String, vararg parts: ByteArray): ByteArray {
            val payload = parts.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
            return be(payload.size + 8) + type.toByteArray() + payload
        }
        val ftyp = box("ftyp", "aaxc".toByteArray(), ByteArray(4))
        val sizes = intArrayOf(35)
        fun moov(offset: Int) = box("moov", box("trak", box("mdia",
            box("hdlr", ByteArray(8), "soun".toByteArray()),
            box("minf", box("stbl",
                box("stsd", ByteArray(4), be(1), box("aaxc", ByteArray(8))),
                box("stsz", ByteArray(4), be(0), be(1), be(sizes.single())),
                box("stsc", ByteArray(4), be(1), be(1), be(1), be(1)),
                box("stco", ByteArray(4), be(1), be(offset)),
            )),
        )))
        val initialMoov = moov(0)
        val dataOffset = ftyp.size + initialMoov.size + 8
        return ftyp + moov(dataOffset) + box("mdat", ByteArray(35) { it.toByte() })
    }

    @Test fun playableAttachHappensBeforeConvertAndSurvivesConversionFailure() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val secrets = Secrets()
            server.enqueue(MockResponse().setBody(Buffer().write(playableAaxcFixture())))
            var conversionStarted = false
            var attached: DownloadedAudio? = null
            val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
                resolve = { ProtectedAudioInput(server.url("/audio").toString(), key, iv) },
                convert = { _, _, _, _, _ -> conversionStarted = true; throw AudibleConversionException("fixture failure") },
                spaceReserve = 0, validUrl = { true })
            val dir = File(tmp.root, "play-first")
            val result = runCatching {
                engine.download("12345678-1234-1234-1234-123456789abc", "audible:B000000ABC", "Book", dir,
                    { _, _ -> }, { _, _ -> }, onPlayableReady = { assertFalse(conversionStarted); attached = it })
            }
            assertTrue(result.exceptionOrNull() is TransferFailure)
            assertNotNull(attached)
            assertTrue(conversionStarted)
            assertTrue(File(dir, "protected.aaxc").isFile)
            assertNotNull(engine.playableSource("12345678-1234-1234-1234-123456789abc", dir))
            app.mybooks.playback.AudibleEncryptedPlayback.revoke("12345678-1234-1234-1234-123456789abc")
            assertNull(engine.playableSource("12345678-1234-1234-1234-123456789abc", dir))
            server.shutdown()
        }
    }

    @Test fun resumeReusesEncryptedFileAndKeepsSecretsOutOfJobState() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val secrets = Secrets()
            var resolutions = 0
            var conversions = 0
            val input = ProtectedAudioInput(server.url("/audio?private=TOKEN").toString(), key, iv)
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
                resolve = { resolutions++; input },
                convert = { file, output, k, v, _ ->
                    assertTrue(file.isFile); assertEquals(key, k); assertEquals(iv, v)
                    if (++conversions == 1) throw CancellationException("pause")
                    output.writeBytes("playable-test-output".toByteArray())
                }, spaceReserve = 0, validUrl = { it.startsWith(server.url("/").toString()) })
            val dir = File(tmp.root, "job")
            val first = runCatching { engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> }) }
            assertTrue(first.exceptionOrNull() is CancellationException)
            val staged = engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> })
            assertEquals(1, resolutions)
            assertEquals(1, server.requestCount)
            assertEquals("Book.m4b", staged.name)
            assertTrue(secrets.values.isNotEmpty())
            val record = JobRecord("id", "Book", "audible:B000000ABC", TransferKind.AAXC, 1).toJson().toString()
            assertFalse(record.contains(key)); assertFalse(record.contains("TOKEN")); assertFalse(input.toString().contains(key))
            engine.forget("id"); assertTrue(secrets.values.isEmpty())
        } finally { server.shutdown() }
    }

    @Test fun bothConvertersForwardSeparatePreparationAndCheckingProgress() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (classic in listOf(false, true)) {
                server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
                val expected = listOf(
                    AudioPreparationProgress(AudioPreparationStep.CONVERTING, 0, 10_000),
                    AudioPreparationProgress(AudioPreparationStep.CONVERTING, 5000, 10_000),
                    AudioPreparationProgress(AudioPreparationStep.VERIFYING, 0, 10_000),
                    AudioPreparationProgress(AudioPreparationStep.VERIFYING, 7500, 10_000),
                )
                val convert: (File, (AudioPreparationProgress) -> Unit) -> Unit = { output, report ->
                    expected.forEach(report); output.writeText("playable")
                }
                val engine = ProtectedAudioEngine(Secrets(), HttpDownloader(allowCleartext = true, spaceReserve = 0),
                    resolve = { ProtectedAudioInput(server.url("/audio").toString(), if (classic) "" else key,
                        if (classic) "" else iv, if (classic) activation else null) },
                    convert = { _, output, _, _, report -> assertFalse(classic); convert(output, report) },
                    convertAax = { _, output, _, report -> assertTrue(classic); convert(output, report) },
                    spaceReserve = 0, validUrl = { true })
                val actual = mutableListOf<AudioPreparationProgress>()
                val states = mutableListOf<String>()
                engine.download("id", "audible:B000000ABC", "Book", File(tmp.root, "pass-$classic"),
                    { state, _ -> states += state }, { _, _ -> }, actual::add)
                assertEquals(expected, actual)
                assertEquals(listOf(TransferStates.RESOLVING, TransferStates.DOWNLOADING, TransferStates.PROCESSING), states)
            }
        }
    }

    @Test fun expiredLinkDiscardsCachedLicenseAndRefreshesOnResume() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val secrets = Secrets()
            var resolutions = 0
            val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
                resolve = { resolutions++; ProtectedAudioInput(server.url("/audio?version=$resolutions").toString(), key, iv) },
                convert = { _, output, _, _, _ -> output.writeBytes("output".toByteArray()) },
                spaceReserve = 0, validUrl = { it.startsWith(server.url("/").toString()) })
            server.enqueue(MockResponse().setResponseCode(403))
            val dir = File(tmp.root, "job")
            assertTrue(runCatching { engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> }) }.exceptionOrNull() is TransferFailure)
            assertTrue(secrets.values.isEmpty())
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> })
            assertEquals(2, resolutions)
        } finally { server.shutdown() }
    }

    @Test fun failureBeforeFirstByteKeepsLicenseForResume() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val secrets = Secrets(); var resolutions = 0
            val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
                resolve = { resolutions++; ProtectedAudioInput(server.url("/audio").toString(), key, iv) },
                convert = { _, output, _, _, _ -> output.writeText("verified") }, spaceReserve = 0, validUrl = { true })
            val dir = File(tmp.root, "job")
            server.enqueue(MockResponse().setResponseCode(404))
            assertTrue(runCatching { engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> }) }.isFailure)
            assertTrue(secrets.values.isNotEmpty())
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> })
            assertEquals(1, resolutions)
        }
    }

    private fun aaxEngine(server: MockWebServer, secrets: Secrets, resolutions: () -> Unit = {}, convertAax: (suspend (File, File, String, (AudioPreparationProgress) -> Unit) -> Unit)?) =
        ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
            resolve = { resolutions(); ProtectedAudioInput(server.url("/audio?private=TOKEN").toString(), "", "", activation) },
            convert = { _, _, _, _, _ -> fail("AAXC converter must not run for AAX") },
            spaceReserve = 0, validUrl = { it.startsWith(server.url("/").toString()) }, convertAax = convertAax)
    private val activation = "1a2B3c4d"

    @Test fun aaxUsesActivationBytesCachesThemEncryptedAndResumes() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val secrets = Secrets(); var resolutions = 0; var conversions = 0
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            val engine = aaxEngine(server, secrets, { resolutions++ }) { file, output, act, _ ->
                assertTrue(file.isFile); assertEquals(activation, act)
                if (++conversions == 1) throw CancellationException("pause")
                output.writeBytes("playable".toByteArray())
            }
            val dir = File(tmp.root, "job")
            assertTrue(runCatching { engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> }) }.exceptionOrNull() is CancellationException)
            assertTrue(secrets.values.getValue("transfer.aaxc.id").contains(activation))
            val staged = engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> })
            assertEquals(1, resolutions); assertEquals(1, server.requestCount); assertEquals("Book.m4b", staged.name)
            assertFalse(ProtectedAudioInput("u", "", "", activation).toString().contains(activation))
        } finally { server.shutdown() }
    }

    @Test fun oldCacheWithoutActivationStillUsesAaxcConverter() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val secrets = Secrets()
            secrets.values["transfer.aaxc.id"] = JSONObject().put("url", server.url("/audio").toString()).put("key", key).put("iv", iv).toString()
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            var used = false
            val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0),
                resolve = { fail("cached license must be reused"); error("unreachable") },
                convert = { _, output, k, v, _ -> used = true; assertEquals(key, k); assertEquals(iv, v); output.writeBytes("ok".toByteArray()) },
                spaceReserve = 0, validUrl = { true })
            engine.download("id", "audible:B000000ABC", "Book", File(tmp.root, "job"), { _, _ -> }, { _, _ -> })
            assertTrue(used)
        } finally { server.shutdown() }
    }

    @Test fun mixedOrMalformedCredentialsAreRejectedBeforeDownload() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val bad = listOf(
                ProtectedAudioInput(server.url("/a").toString(), key, iv, activation),   // both forms
                ProtectedAudioInput(server.url("/a").toString(), "", "", null),          // neither
                ProtectedAudioInput(server.url("/a").toString(), "", "", "123"),         // short activation
                ProtectedAudioInput(server.url("/a").toString(), "", "", "zzzzzzzz"),
                ProtectedAudioInput(server.url("/a").toString(), key, "", null),
            )
            for (input in bad) {
                val secrets = Secrets()
                val engine = ProtectedAudioEngine(secrets, HttpDownloader(allowCleartext = true, spaceReserve = 0), resolve = { input },
                    convert = { _, _, _, _, _ -> fail() }, spaceReserve = 0, validUrl = { true }, convertAax = { _, _, _, _ -> fail() })
                assertTrue(runCatching { engine.download("id", "audible:B000000ABC", "Book", File(tmp.root, "j${bad.indexOf(input)}"), { _, _ -> }, { _, _ -> }) }.exceptionOrNull() is TransferFailure)
                assertTrue(secrets.values.isEmpty())
            }
            assertEquals(0, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun htmlResponseFailsBeforeConversionAndDropsLicense() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val secrets = Secrets(); var resolutions = 0
            server.enqueue(MockResponse().setBody("<!DOCTYPE html><html>Sign in to continue</html>".padEnd(200, ' ')))
            val engine = aaxEngine(server, secrets, { resolutions++ }) { _, _, _, _ -> fail("must not convert HTML") }
            val dir = File(tmp.root, "job")
            val error = runCatching { engine.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> }) }.exceptionOrNull()
            assertTrue(error is TransferFailure)
            assertFalse(error!!.message!!.contains("TOKEN")); assertFalse(error.message!!.contains(activation))
            assertTrue(secrets.values.isEmpty())
            assertFalse(File(dir, "protected.aaxc").exists()); assertFalse(File(dir, "protected.part").exists())
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            val ok = aaxEngine(server, secrets, { resolutions++ }) { _, output, _, _ -> output.writeBytes("ok".toByteArray()) }
            ok.download("id", "audible:B000000ABC", "Book", dir, { _, _ -> }, { _, _ -> })
            assertEquals(2, resolutions)
        } finally { server.shutdown() }
    }

    @Test fun aaxFailsCleanlyWithoutConverterAndNeverStagesFailedConversion() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            val none = aaxEngine(server, Secrets(), convertAax = null)
            assertTrue(runCatching { none.download("id", "audible:B000000ABC", "Book", File(tmp.root, "a"), { _, _ -> }, { _, _ -> }) }.exceptionOrNull() is TransferFailure)
            server.enqueue(MockResponse().setBody(Buffer().write(encryptedFixture())))
            val failing = aaxEngine(server, Secrets()) { _, _, _, _ -> throw AudibleConversionException("not decodable") }
            val error = runCatching { failing.download("id", "audible:B000000ABC", "Book", File(tmp.root, "b"), { _, _ -> }, { _, _ -> }) }.exceptionOrNull()
            assertTrue(error is TransferFailure); assertFalse(File(tmp.root, "b/decrypted.m4b").exists())
        } finally { server.shutdown() }
    }
}
