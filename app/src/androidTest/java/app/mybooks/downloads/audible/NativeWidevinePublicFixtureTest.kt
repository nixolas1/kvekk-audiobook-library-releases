package app.mybooks.downloads.audible

import android.net.Uri
import android.os.Process
import android.util.Base64
import androidx.media3.common.C
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.auth.AndroidSecretStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Official AndroidX demo content/license only. Run each method in a separate instrumentation process. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeWidevinePublicFixtureTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory get() = File(context.getExternalFilesDir(null), "public-widevine-20261026").apply { mkdirs() }
    private val client = OkHttpClient.Builder().followRedirects(false).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()

    @Test fun acquirePublicOfflineGrantAndDecodeLocalCiphertext() = runBlocking {
        assumeTrue(context.packageName == "app.mybooks.redesignqa" && InstrumentationRegistry.getArguments().getString("nativeFidelityFixture") == "yes")
        val report = JSONObject().put("process_id", Process.myPid()).put("phase", "acquire")
        val store = AndroidSecretStore(context)
        val calls = AtomicInteger()
        val transport = NativeAudioHttp(client)
        val platform = NativeWidevinePlatform(requestLicense = { challenge ->
            calls.incrementAndGet()
            response(Request.Builder().url(LICENSE).post(challenge.toRequestBody()).build(), 2 * 1024 * 1024)
        }, provision = { url, data -> withTimeout(20_000) { transport.provision(url, data) } })
        try {
            withTimeout(60_000) {
                val xml = response(Request.Builder().url(MANIFEST).build(), 128 * 1024)
                val manifest = DashManifestParser().parse(Uri.parse(MANIFEST), ByteArrayInputStream(xml))
                val representation = manifest.getPeriod(0).adaptationSets.first { it.type == C.TRACK_TYPE_AUDIO }.representations.first()
                val drm = representation.format.drmInitData ?: error("Public fixture has no DRM metadata")
                val pssh = (0 until drm.schemeDataCount).map { drm[it] }.first { it.uuid == C.WIDEVINE_UUID }.data
                    ?: error("Public fixture has no Widevine PSSH")
                val encrypted = response(Request.Builder().url(representation.baseUrls.first().url).build(), 16 * 1024 * 1024)
                File(directory, "audio.mp4").writeBytes(encrypted)
                report.put("ciphertext_bytes", encrypted.size)
                val keySet = platform.acquire(pssh, "audio/mp4") { handle -> store.write(SECRET, Base64.encodeToString(handle, Base64.NO_WRAP)) }
                assertTrue("Platform must return an actual persistent offline key-set handle", keySet.isNotEmpty())
                report.put("offline_key_set_present", true).put("key_set_handle_bytes", keySet.size)
                val decoded = platform.probe(File(directory, "audio.mp4"), keySet)
                assertEquals(44100, decoded.sampleRate); assertEquals(2, decoded.channels)
                report.put("decoded_rate_hz", decoded.sampleRate).put("decoded_channels", decoded.channels)
                report.put("license_requests", calls.get()).put("complete", true)
            }
        } catch (error: Throwable) {
            report.put("complete", false).put("failure_type", error.javaClass.simpleName)
            throw error
        } finally { File(directory, "acquire-report.json").writeText(report.toString(2)) }
        Unit
    }

    @Test fun restorePublicGrantInFreshProcessWithoutLicenseNetwork() = runBlocking {
        assumeTrue(context.packageName == "app.mybooks.redesignqa" && InstrumentationRegistry.getArguments().getString("nativeFidelityFixture") == "yes")
        val acquired = JSONObject(File(directory, "acquire-report.json").readText())
        assertTrue("Acquisition gate must have completed", acquired.getBoolean("complete"))
        assertNotEquals("Restore must run in a fresh process", acquired.getInt("process_id"), Process.myPid())
        val store = AndroidSecretStore(context)
        val handle = Base64.decode(requireNotNull(store.read(SECRET)), Base64.NO_WRAP)
        val calls = AtomicInteger()
        val offline = NativeWidevinePlatform(requestLicense = { calls.incrementAndGet(); error("Offline restore must not request a license") },
            provision = { _, _ -> calls.incrementAndGet(); error("Offline restore must not provision") })
        val report = JSONObject().put("process_id", Process.myPid()).put("phase", "fresh-process-restore")
        var cleanupHandle = handle
        val renewalCalls = AtomicInteger()
        try {
            val durations = offline.durations(handle)
            val decoded = offline.probe(File(directory, "audio.mp4"), handle)
            assertEquals(44100, decoded.sampleRate); assertEquals(2, decoded.channels); assertEquals(0, calls.get())
            report.put("decoded_rate_hz", decoded.sampleRate).put("decoded_channels", decoded.channels)
                .put("license_duration_seconds", durations.first).put("playback_duration_seconds", durations.second)
                .put("offline_restore_network_callbacks", calls.get())
            val online = NativeWidevinePlatform(requestLicense = { challenge ->
                renewalCalls.incrementAndGet()
                response(Request.Builder().url(LICENSE).post(challenge.toRequestBody()).build(), 2 * 1024 * 1024)
            })
            val renewed = withTimeout(45_000) { online.renew(handle) { updated ->
                store.write(SECRET, Base64.encodeToString(updated, Base64.NO_WRAP))
                cleanupHandle = updated
            } }
            val persisted = Base64.decode(requireNotNull(AndroidSecretStore(context).read(SECRET)), Base64.NO_WRAP)
            assertArrayEquals(renewed, persisted)
            val reopened = offline.probe(File(directory, "audio.mp4"), persisted)
            assertEquals(44100, reopened.sampleRate); assertEquals(2, reopened.channels); assertEquals(0, calls.get())
            offline.remove(persisted); offline.remove(persisted)
            report.put("renewal_license_requests", renewalCalls.get()).put("renewed_handle_persisted", true)
                .put("renewed_offline_decode_verified", true).put("repeated_remove_succeeded", true).put("complete", true)
        } catch (error: Throwable) {
            report.put("complete", false).put("failure_type", error.javaClass.simpleName)
            throw error
        } finally {
            try {
                offline.remove(cleanupHandle)
                if (!cleanupHandle.contentEquals(handle)) offline.remove(handle)
                store.delete(SECRET)
            } finally { File(directory, "restore-report.json").writeText(report.toString(2)) }
        }
        Unit
    }

    @Test fun renewablePublicPolicyPersistsRenewsAndRemoves() = runBlocking {
        assumeTrue(context.packageName == "app.mybooks.redesignqa" && InstrumentationRegistry.getArguments().getString("nativeFidelityFixture") == "yes")
        val store = AndroidSecretStore(context)
        val report = JSONObject().put("process_id", Process.myPid()).put("phase", "renewable-public-policy")
        val calls = AtomicInteger()
        val platform = NativeWidevinePlatform(requestLicense = { challenge ->
            calls.incrementAndGet()
            response(Request.Builder().url(RENEWABLE_LICENSE).post(challenge.toRequestBody()).build(), 2 * 1024 * 1024)
        })
        var handle: ByteArray? = null
        try {
            withTimeout(60_000) {
                val xml = response(Request.Builder().url(MANIFEST).build(), 128 * 1024)
                val manifest = DashManifestParser().parse(Uri.parse(MANIFEST), ByteArrayInputStream(xml))
                val format = manifest.getPeriod(0).adaptationSets.first { it.type == C.TRACK_TYPE_AUDIO }.representations.first().format
                val drm = requireNotNull(format.drmInitData)
                val pssh = requireNotNull((0 until drm.schemeDataCount).map { drm[it] }.first { it.uuid == C.WIDEVINE_UUID }.data)
                handle = platform.acquire(pssh, "audio/mp4") { acquired ->
                    handle = acquired; store.write(SECRET, Base64.encodeToString(acquired, Base64.NO_WRAP))
                }
                val renewed = platform.renew(requireNotNull(handle)) { updated ->
                    handle = updated; store.write(SECRET, Base64.encodeToString(updated, Base64.NO_WRAP))
                }
                val persisted = Base64.decode(requireNotNull(AndroidSecretStore(context).read(SECRET)), Base64.NO_WRAP)
                assertArrayEquals(renewed, persisted)
                val offline = NativeWidevinePlatform(requestLicense = { error("Renewed restore must stay offline") },
                    provision = { _, _ -> error("Renewed restore must stay offline") })
                val decoded = offline.probe(File(directory, "audio.mp4"), persisted)
                assertEquals(44100, decoded.sampleRate); assertEquals(2, decoded.channels)
                offline.remove(persisted); offline.remove(persisted)
                report.put("license_requests", calls.get()).put("renewed_handle_persisted", true)
                    .put("renewed_offline_decode_verified", true).put("repeated_remove_succeeded", true).put("complete", true)
            }
        } catch (error: Throwable) {
            report.put("complete", false).put("failure_type", error.javaClass.simpleName)
            throw error
        } finally {
            try { handle?.let { platform.remove(it) }; store.delete(SECRET) }
            finally { File(directory, "renewable-report.json").writeText(report.toString(2)) }
        }
        Unit
    }

    private suspend fun response(request: Request, limit: Int): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request); continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) { if (continuation.isActive) continuation.resumeWithException(error) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (!it.isSuccessful) throw IOException("Public test endpoint returned HTTP ${it.code}")
                        val body = it.body ?: throw IOException("Public test endpoint returned no body")
                        if (body.contentLength() > limit) throw IOException("Public fixture exceeds bounded size")
                        body.byteStream().use { input ->
                            val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer); if (count < 0) break
                                if (output.size() + count > limit) throw IOException("Public fixture exceeds bounded size")
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }
                    if (continuation.isActive) continuation.resume(bytes)
                } catch (error: Throwable) { if (continuation.isActive) continuation.resumeWithException(error) }
            }
        })
    }

    companion object {
        private const val SECRET = "fidelity.public-widevine-offline"
        private const val MANIFEST = "https://storage.googleapis.com/wvmedia/cenc/h264/tears/tears.mpd"
        private const val RENEWABLE_LICENSE = "https://proxy.uat.widevine.com/proxy?video_id=GTS_CAN_RENEW&provider=widevine_test"
        private const val LICENSE = "https://proxy.uat.widevine.com/proxy?video_id=2015_tears&provider=widevine_test"
    }
}
