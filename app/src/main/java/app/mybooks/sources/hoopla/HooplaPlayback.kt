package app.mybooks.sources.hoopla

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import app.mybooks.data.Book
import app.mybooks.playback.AudioChapter
import app.mybooks.sources.NativeDrmPlayback
import app.mybooks.sources.NativePlaybackCapability
import app.mybooks.sources.NativePlaybackEvent
import app.mybooks.sources.SourceException
import kotlinx.coroutines.CancellationException
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Strictly in-memory ephemeral grant store; DRM upfront auth tokens are never persisted to disk. */
internal class HooplaGrantStore(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(val grant: HooplaPlaybackGrant, val generation: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun put(grant: HooplaPlaybackGrant, generation: Long) {
        entries[grant.titleId] = Entry(grant, generation)
    }

    fun getValid(titleId: String, currentGeneration: Long, atMs: Long = nowMs()): HooplaPlaybackGrant? {
        val entry = entries[titleId] ?: return null
        if (entry.generation != currentGeneration || atMs >= entry.grant.expiresAtMs) {
            entries.remove(titleId, entry)
            return null
        }
        return entry.grant
    }

    fun invalidate(titleId: String) {
        entries.remove(titleId)
    }

    fun clear() {
        entries.clear()
    }
}

internal data class HooplaResolvedMedia(
    val manifestUrl: String,
    val mimeType: String,
    val customCacheKey: String,
    val drmUuid: UUID,
    val grant: HooplaPlaybackGrant? = null,
    val keySetId: ByteArray? = null,
)

/**
 * Official Android Media3 / MediaDrm Widevine online DASH streaming and app-private offline
 * playback capability for Hoopla audiobooks. Enforces zero plaintext export, zero local
 * decrypted files, and zero casting (`ownsProtectedUri`).
 */
@OptIn(UnstableApi::class)
internal class HooplaPlayback internal constructor(
    private val account: HooplaAccount,
    private val repository: HooplaPlaybackStore,
    private val client: HooplaClient = HooplaClient(),
    private val grantStore: HooplaGrantStore = HooplaGrantStore(),
    private val offlineEngine: HooplaOfflineEngine? = null,
    private val drmHttpClient: OkHttpClient = defaultDrmOkHttpClient(),
    private val licenseUrl: HttpUrl = DEFAULT_LICENSE_URL,
    private val allowCustomLicenseUrlForTests: Boolean = false,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : NativePlaybackCapability, NativeDrmPlayback {

    init {
        if (!allowCustomLicenseUrlForTests) {
            require(isOfficialLicenseUrl(licenseUrl)) { "Unsupported Hoopla Widevine license URL." }
        }
    }

    override fun ownsProtectedUri(uri: String): Boolean =
        uri.startsWith(OFFLINE_PREFIX) ||
            uri.startsWith(OFFLINE_DRM_PREFIX) ||
            uri.startsWith(STREAM_PREFIX) ||
            uri.startsWith(DRM_PREFIX)

    override suspend fun prepare(book: Book): Book {
        require(book.sourceId == HooplaSource.ID) { "Choose a Hoopla audiobook." }
        val offlineTitleId = book.tracks.firstNotNullOfOrNull { titleIdFromOfflineUri(it.uri) }
        if (offlineTitleId != null) {
            val engine = offlineEngine
                ?: throw IllegalStateException("Offline Hoopla playback is unavailable on this device.")
            try {
                engine.verifyOfflineReadable(offlineTitleId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (!engine.hasReadyRecord(offlineTitleId)) {
                    repository.clearStreamTracksForBook(book.id)
                }
                throw error
            }
            return book
        }
        val titleId = titleIdFromBook(book)
            ?: throw IllegalStateException("This Hoopla audiobook has no valid stream identifier.")
        val session = account.session() ?: throw SourceException.AuthRequired(401)
        val epoch = account.sessionGeneration()
        val detail = repository.titleDetail(titleId)
        val circulation = detail.circulation
        val mediaKey = detail.mediaKey
        if (circulation == null || mediaKey.isNullOrBlank()) {
            grantStore.invalidate(titleId)
            repository.clearStreamTracksForBook(book.id)
            throw IllegalStateException("This Hoopla loan has ended. Borrow it again to listen.")
        }
        val patronId = circulation.patronId ?: session.activePatronId
        val upfrontToken = account.upfrontAuthToken(
            mediaKey = mediaKey,
            circulationId = circulation.id,
            patronId = patronId,
        )
        check(epoch == account.sessionGeneration()) { "Hoopla account changed. Press Play again." }
        val grant = HooplaPlaybackGrant(
            titleId = titleId,
            mediaKey = mediaKey,
            circulationId = circulation.id,
            patronId = patronId,
            upfrontAuthToken = upfrontToken,
            licenseUrl = licenseUrl.toString(),
            expiresAtMs = nowMs() + GRANT_TTL_MS,
        )
        grantStore.put(grant, epoch)
        return repository.attachStreamTrackIfMissing(
            bookId = book.id,
            titleId = titleId,
            title = detail.title,
            durationMs = detail.durationSeconds * 1000L,
        )
    }

    override suspend fun chapters(book: Book): List<AudioChapter>? {
        val titleId = titleIdFromBook(book) ?: return null
        offlineEngine?.cachedChapters(titleId)?.takeIf { it.isNotEmpty() }?.let { return it }
        repository.cachedChapters(titleId)?.takeIf { it.isNotEmpty() }?.let { return it }
        val token = account.session()?.token
        return runCatching {
            if (token != null) repository.titleDetail(titleId).toAudioChapters()
            else client.titleDetail(titleId, token = null).toAudioChapters()
        }.getOrNull().orEmpty()
    }

    override suspend fun record(event: NativePlaybackEvent) {
        // Hoopla playback is local/streaming; listening progress stays in Kvekk's local Room library.
    }

    internal fun resolvePlaybackMedia(uri: String?): HooplaResolvedMedia? {
        titleIdFromOfflineUri(uri)?.let { offlineTitleId ->
            val engine = offlineEngine
                ?: throw IllegalStateException("Offline Hoopla playback is unavailable.")
            val (record, keySetId) = engine.readableForPlayback(offlineTitleId)
            return HooplaResolvedMedia(
                manifestUrl = record.manifestUrl,
                mimeType = MimeTypes.APPLICATION_MPD,
                customCacheKey = "$OFFLINE_DRM_PREFIX$offlineTitleId",
                drmUuid = C.WIDEVINE_UUID,
                grant = null,
                keySetId = keySetId,
            )
        }
        val titleId = titleIdFromStreamUri(uri) ?: return null
        val grant = grantStore.getValid(titleId, account.sessionGeneration(), nowMs())
            ?: throw IllegalStateException("Hoopla playback session expired. Press Play again.")
        return HooplaResolvedMedia(
            manifestUrl = HooplaIds.dashManifestUrl(grant.mediaKey),
            mimeType = MimeTypes.APPLICATION_MPD,
            customCacheKey = "$DRM_PREFIX$titleId",
            drmUuid = C.WIDEVINE_UUID,
            grant = grant,
            keySetId = null,
        )
    }

    override fun playbackMediaItem(item: MediaItem): MediaItem? {
        val uri = item.localConfiguration?.uri?.toString()
        val resolved = resolvePlaybackMedia(uri) ?: return null
        val drmBuilder = MediaItem.DrmConfiguration.Builder(resolved.drmUuid)
        resolved.keySetId?.let { drmBuilder.setKeySetId(it) }
        return item.buildUpon()
            .setUri(resolved.manifestUrl)
            .setMimeType(resolved.mimeType)
            .setCustomCacheKey(resolved.customCacheKey)
            .setDrmConfiguration(drmBuilder.build())
            .build()
    }

    override fun drmSessionManager(item: MediaItem): DrmSessionManager? {
        val offlineId = titleIdFromOfflineDrmKey(item.localConfiguration?.customCacheKey)
            ?: titleIdFromOfflineUri(item.localConfiguration?.uri?.toString())
        if (offlineId != null) {
            val engine = offlineEngine
                ?: throw IllegalStateException("Offline Hoopla playback is unavailable.")
            val (_, keySetId) = engine.readableForPlayback(offlineId)
            val noNetworkCallback = object : MediaDrmCallback {
                override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray =
                    throw IOException("Connect to renew this offline Hoopla audiobook.")

                override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray =
                    throw IOException("Connect to renew this offline Hoopla audiobook.")
            }
            return DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(noNetworkCallback)
                .also { it.setMode(DefaultDrmSessionManager.MODE_PLAYBACK, keySetId) }
        }
        val titleId = titleIdFromDrmKey(item.localConfiguration?.customCacheKey)
            ?: titleIdFromStreamUri(item.localConfiguration?.uri?.toString())
            ?: return null
        val grant = grantStore.getValid(titleId, account.sessionGeneration(), nowMs())
            ?: throw IllegalStateException("Hoopla playback authorization expired. Press Play again.")
        val callback = HooplaWidevineDrmCallback(
            grant = grant,
            client = drmHttpClient,
            licenseUrl = licenseUrl,
            allowCustomUrlsForTests = allowCustomLicenseUrlForTests,
        )
        return DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
            .build(callback)
    }

    override fun wrapPlaybackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory =
        offlineEngine?.wrapPlaybackDataSourceFactory(upstream) ?: upstream

    companion object {
        const val OFFLINE_SCHEME = "hoopla-offline"
        const val OFFLINE_PREFIX = "$OFFLINE_SCHEME:"
        const val OFFLINE_DRM_SCHEME = "hoopla-offline-drm"
        const val OFFLINE_DRM_PREFIX = "$OFFLINE_DRM_SCHEME:"
        const val STREAM_SCHEME = "hoopla-stream"
        const val STREAM_PREFIX = "$STREAM_SCHEME:"
        const val DRM_SCHEME = "hoopla-drm"
        const val DRM_PREFIX = "$DRM_SCHEME:"
        const val OFFICIAL_LICENSE_HOST = "lic.drmtoday.com"
        const val GRANT_TTL_MS = 10L * 60L * 1000L
        val DEFAULT_LICENSE_URL: HttpUrl = "https://$OFFICIAL_LICENSE_HOST/license-proxy-widevine/cenc/".toHttpUrl()

        fun offlineUri(titleId: String): String {
            val clean = titleId.trim()
            require(HooplaIds.isValidTitleId(clean)) { "Invalid Hoopla title identifier." }
            return "$OFFLINE_PREFIX$clean"
        }

        fun titleIdFromOfflineUri(uri: String?): String? {
            if (uri == null || !uri.startsWith(OFFLINE_PREFIX)) return null
            return uri.removePrefix(OFFLINE_PREFIX).takeIf { HooplaIds.isValidTitleId(it) }
        }

        fun titleIdFromOfflineDrmKey(key: String?): String? {
            if (key == null || !key.startsWith(OFFLINE_DRM_PREFIX)) return null
            return key.removePrefix(OFFLINE_DRM_PREFIX).takeIf { HooplaIds.isValidTitleId(it) }
        }

        fun streamUri(titleId: String): String {
            val clean = titleId.trim()
            require(HooplaIds.isValidTitleId(clean)) { "Invalid Hoopla title identifier." }
            return "$STREAM_PREFIX$clean"
        }

        fun titleIdFromStreamUri(uri: String?): String? {
            if (uri == null || !uri.startsWith(STREAM_PREFIX)) return null
            return uri.removePrefix(STREAM_PREFIX).takeIf { HooplaIds.isValidTitleId(it) }
        }

        fun titleIdFromDrmKey(key: String?): String? {
            if (key == null || !key.startsWith(DRM_PREFIX)) return null
            return key.removePrefix(DRM_PREFIX).takeIf { HooplaIds.isValidTitleId(it) }
        }

        fun titleIdFromBook(book: Book): String? =
            book.tracks.firstNotNullOfOrNull { titleIdFromOfflineUri(it.uri) ?: titleIdFromStreamUri(it.uri) }
                ?: book.sourceBookId?.takeIf { HooplaIds.isValidTitleId(it) }

        fun isOfficialLicenseUrl(url: HttpUrl): Boolean =
            url.isHttps &&
                url.host == OFFICIAL_LICENSE_HOST &&
                url.port == 443 &&
                url.username.isEmpty() &&
                url.password.isEmpty() &&
                url.fragment == null

        fun defaultDrmOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * Official Media3 [MediaDrmCallback] sending Widevine challenges to Castlabs DRMtoday over HTTPS
 * with upfront auth token and base64 custom-data headers, and Widevine provisioning requests over HTTPS.
 */
@OptIn(UnstableApi::class)
internal class HooplaWidevineDrmCallback(
    private val grant: HooplaPlaybackGrant,
    client: OkHttpClient = HooplaPlayback.defaultDrmOkHttpClient(),
    private val licenseUrl: HttpUrl = HooplaPlayback.DEFAULT_LICENSE_URL,
    private val allowCustomUrlsForTests: Boolean = false,
) : MediaDrmCallback {

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray {
        if (uuid != C.WIDEVINE_UUID) throw IOException("Unsupported DRM scheme for Hoopla provisioning.")
        return executeProvisionChallenge(request.defaultUrl, request.data)
    }

    internal fun executeProvisionChallenge(defaultUrl: String, data: ByteArray): ByteArray {
        val target = validateProvisionUrl(defaultUrl, allowCustomUrlsForTests)
            .newBuilder()
            .addQueryParameter("signedRequest", String(data, Charsets.UTF_8))
            .build()
        val req = Request.Builder()
            .url(target)
            .header("Accept", "*/*")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        return executeBinaryPost(req, "Widevine provisioning failed.")
    }

    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray {
        if (uuid != C.WIDEVINE_UUID) throw IOException("Unsupported DRM scheme for Hoopla license.")
        return executeKeyChallenge(request.data)
    }

    internal fun executeKeyChallenge(challenge: ByteArray): ByteArray {
        if (!allowCustomUrlsForTests && !HooplaPlayback.isOfficialLicenseUrl(licenseUrl)) {
            throw IOException("Refusing Widevine license request outside Castlabs DRMtoday.")
        }
        require(grant.upfrontAuthToken.isNotBlank() && grant.patronId.isNotBlank() && grant.circulationId.isNotBlank()) {
            "Hoopla license request is missing required session metadata."
        }
        val customData = customDataHeader(grant.patronId, grant.circulationId)
        val req = Request.Builder()
            .url(licenseUrl)
            .header("Accept", "application/json, application/octet-stream")
            .header("x-dt-auth-token", grant.upfrontAuthToken)
            .header("x-dt-custom-data", customData)
            .post(challenge.toRequestBody(OCTET_STREAM))
            .build()
        val raw = executeBinaryPost(req, "Hoopla license server declined playback.")
        return parseLicenseResponse(raw)
    }

    private fun executeBinaryPost(request: Request, errorMessage: String): ByteArray {
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("$errorMessage (HTTP ${response.code})")
            }
            val body = response.body ?: throw IOException("Hoopla license server returned an empty response.")
            if (body.contentLength() > MAX_DRM_BYTES) {
                throw IOException("Hoopla DRM response exceeded maximum size.")
            }
            val source = body.source()
            val buf = okio.Buffer()
            while (buf.size <= MAX_DRM_BYTES) {
                if (source.read(buf, 8192) == -1L) return buf.readByteArray()
            }
            throw IOException("Hoopla DRM response exceeded maximum size.")
        }
    }

    companion object {
        private const val MAX_DRM_BYTES = 2L * 1024 * 1024
        private val OCTET_STREAM = "application/octet-stream".toMediaType()

        fun customDataHeader(patronId: String, circulationId: String): String {
            val payload = JSONObject()
                .put("userId", patronId)
                .put("sessionId", circulationId)
                .put("merchant", "hoopla")
                .toString()
            return Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8))
        }

        fun parseLicenseResponse(raw: ByteArray): ByteArray {
            if (raw.isEmpty()) throw IOException("Hoopla license server returned an empty license.")
            val firstNonSpace = raw.firstOrNull { !it.toInt().toChar().isWhitespace() }?.toInt()?.toChar()
            if (firstNonSpace == '{') {
                val text = String(raw, Charsets.UTF_8)
                val obj = runCatching { JSONObject(text) }.getOrNull()
                    ?: throw IOException("Hoopla license server returned malformed JSON.")
                val b64 = obj.optCleanString("license")
                    ?: throw IOException("Hoopla license server declined playback.")
                return runCatching { Base64.getDecoder().decode(b64) }
                    .getOrElse { throw IOException("Hoopla license server returned invalid license encoding.") }
            }
            return raw
        }

        internal fun validateProvisionUrl(raw: String, allowCustomUrlsForTests: Boolean): HttpUrl {
            val parsed = raw.toHttpUrlOrNull()
                ?: throw IOException("Hoopla Widevine provisioning URL is invalid.")
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.fragment != null) {
                throw IOException("Hoopla Widevine provisioning URL is invalid.")
            }
            if (!allowCustomUrlsForTests && !parsed.isHttps) {
                throw IOException("Hoopla Widevine provisioning requires HTTPS.")
            }
            return parsed
        }
    }
}
