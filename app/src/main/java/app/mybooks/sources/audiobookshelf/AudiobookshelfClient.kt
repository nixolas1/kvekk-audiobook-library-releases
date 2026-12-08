package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Version-tested against upstream v2.35.0 Auth, ApiRouter, Me, Session and Misc controllers. */
class AudiobookshelfClient(
    val policy: AudiobookshelfUrlPolicy,
    http: OkHttpClient = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build(),
    credentials: AudiobookshelfCredentials? = null,
    private val onCredentialsChanged: (AudiobookshelfCredentials) -> Unit = {},
) {
    // Caller storage owns credentials; bodies/headers are never emitted in exceptions.
    @Volatile private var credentials: AudiobookshelfCredentials? = credentials
    private val refreshLock = Mutex()
    private val activeCalls = java.util.concurrent.ConcurrentHashMap.newKeySet<Call>()
    private val responseCalls = java.util.concurrent.ConcurrentHashMap<ResponseBody, Call>()
    fun cancelMedia(response: Response) { response.body?.let { responseCalls[it]?.cancel() } }
    @Volatile private var closed = false
    fun cancel() = close()
    fun close() { closed = true; activeCalls.forEach { it.cancel() }; activeCalls.clear(); responseCalls.clear() }
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    fun currentCredentials(): AudiobookshelfCredentials? = credentials
    fun authenticatedRequest(reference: String): Request {
        val c = credentials ?: throw AudiobookshelfException(401, "Connect Audiobookshelf first")
        return Request.Builder().url(policy.resolve(reference)).header("Authorization", "Bearer ${c.accessToken}").build()
    }
    suspend fun mediaRequest(reference: String): Request = withContext(Dispatchers.IO) { authenticatedRequest(reference) }
    /** Performs an authorized media GET with redirect/auth policy; caller must close response. */
    suspend fun openMedia(reference: String, range: String? = null, extraHeaders: Headers? = null): Response = withContext(Dispatchers.IO) {
        val request = authenticatedRequest(reference).newBuilder().apply { extraHeaders?.forEach { (name, value) -> if (name.lowercase() !in setOf("authorization", "cookie", "host")) header(name, value) }; range?.let { header("Range", it) } }.build()
        authorized(request, bulk = true)
    }
    suspend fun status(): JsonObject = request("GET", policy.endpoint("status"), authenticated = false)
    suspend fun login(username: String, password: String): AudiobookshelfUser = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("username", username); put("password", password) }
        val r = execute(Request.Builder().url(policy.endpoint("login")).header("x-return-tokens", "true").post(body.toString().toRequestBody(jsonType)).build())
        val o = objectResponse(r)
        val user = o.obj("user")
        val next = parseCredentials(user)
        refreshLock.withLock { onCredentialsChanged(next); credentials = next }
        parseUser(user)
    }
    suspend fun me(): AudiobookshelfUser = parseUser(request("GET", policy.endpoint("api", "me")))
    suspend fun libraries(): List<AudiobookshelfLibrary> = request("GET", policy.endpoint("api", "libraries")).objects("libraries").map { o ->
        AudiobookshelfLibrary(o.text("id").orEmpty(), o.text("name").orEmpty(), o.text("mediaType").orEmpty(), o.objects("folders").map { AudiobookshelfFolder(it.text("id").orEmpty(), it.text("fullPath") ?: it.text("path").orEmpty()) })
    }
    suspend fun items(libraryId: String, page: Int = 0, limit: Int = 100, search: String? = null): AudiobookshelfPage {
        require(page >= 0 && limit in 1..200)
        if (!search.isNullOrBlank()) {
            // Upstream /items does not accept a search query; /search returns book wrappers.
            require(page == 0) { "Search results are not paginated by this server endpoint" }
            val o = request("GET", policy.endpoint("api", "libraries", libraryId, "search").newBuilder().addQueryParameter("q", search).addQueryParameter("limit", limit.toString()).build())
            val found = o.objects("book").map { parseItem(it.obj("libraryItem")) }
            return AudiobookshelfPage(found, found.size, 0, limit)
        }
        val u = policy.endpoint("api", "libraries", libraryId, "items").newBuilder().addQueryParameter("page", page.toString()).addQueryParameter("limit", limit.toString()).addQueryParameter("minified", "0").build()
        val o = request("GET", u)
        return AudiobookshelfPage(o.objects("results").map(::parseItem), o.number("total").toInt(), page, limit)
    }
    /** Artwork URLs are constructed here, never accepted from remote coverPath or augmented with tokens. */
    suspend fun cover(itemId: String): ByteArray? = withContext(Dispatchers.IO) {
        val url = policy.endpoint("api", "items", itemId, "cover").newBuilder()
            .addQueryParameter("width", "600").addQueryParameter("format", "jpeg").build()
        authorized(Request.Builder().url(url).header("Accept", "image/jpeg,image/png,image/webp").build()).use { response ->
            if (response.code == 404) return@use null
            checkStatus(response)
            val body = response.body ?: return@use null
            if (body.contentLength() > AudiobookshelfCoverCache.MAX_BYTES) throw AudiobookshelfException(message = "Server artwork is too large")
            val source = body.source()
            source.request(AudiobookshelfCoverCache.MAX_BYTES + 1L)
            if (source.buffer.size > AudiobookshelfCoverCache.MAX_BYTES) throw AudiobookshelfException(message = "Server artwork is too large")
            val bytes = source.readByteArray()
            if (!AudiobookshelfCoverCache.isRaster(bytes)) throw AudiobookshelfException(message = "Server artwork is not a supported image")
            bytes
        }
    }
    suspend fun item(id: String): AudiobookshelfItem = parseItem(request("GET", policy.endpoint("api", "items", id).newBuilder().addQueryParameter("expanded", "1").build()))
    suspend fun progress(itemId: String): AudiobookshelfProgress? = withContext(Dispatchers.IO) {
        val r = authorized(Request.Builder().url(policy.endpoint("api", "me", "progress", itemId)).get().build())
        if (r.code == 404) { r.close(); null } else parseProgress(objectResponse(r), itemId)
    }
    suspend fun updateProgress(itemId: String, update: AudiobookshelfProgressUpdate) {
        validateTime(update.currentTimeSeconds); validateTime(update.durationSeconds)
        require(update.currentTimeSeconds != null || update.durationSeconds != null || update.isFinished != null)
        request("PATCH", policy.endpoint("api", "me", "progress", itemId), buildJsonObject {
            update.currentTimeSeconds?.let { put("currentTime", it) }; update.durationSeconds?.let { put("duration", it) }; update.isFinished?.let { put("isFinished", it) }
        }, acceptEmpty = true)
    }
    suspend fun play(itemId: String, deviceId: String): AudiobookshelfSession {
        require(deviceId.isNotBlank() && deviceId.length <= 200)
        val o = request("POST", policy.endpoint("api", "items", itemId, "play"), buildJsonObject {
            put("forceDirectPlay", true); put("mediaPlayer", "Kvekk"); putJsonObject("deviceInfo") { put("clientName", "Kvekk"); put("deviceId", deviceId) }
        })
        return AudiobookshelfSession(o.text("id") ?: throw AudiobookshelfException(message = "Server returned no playback session"), o.number("currentTime"), o.number("duration"), o.objects("audioTracks").mapIndexed { i, t -> parseTrack(t, i) }, o)
    }
    /** Stable caller UUID and cumulative listening time make rechecks possible; no atomic progress CAS is implied. */
    suspend fun localSync(sessionId: String, itemId: String, positionSeconds: Double, listenedSeconds: Double, durationSeconds: Double, startedAt: Long, updatedAt: Long, deviceId: String, startPositionSeconds: Double) {
        require(runCatching { java.util.UUID.fromString(sessionId) }.isSuccess)
        validateTime(positionSeconds); validateTime(listenedSeconds); validateTime(durationSeconds); validateTime(startPositionSeconds)
        require(deviceId.isNotBlank() && deviceId.length <= 200)
        require(startedAt > 0 && updatedAt >= startedAt)
        request("POST", policy.endpoint("api", "session", "local"), buildJsonObject {
            put("id", sessionId); put("libraryItemId", itemId); put("mediaType", "book"); put("mediaPlayer", "Kvekk")
            put("playMethod", 0); put("currentTime", positionSeconds); put("timeListening", listenedSeconds)
            put("startTime", startPositionSeconds); put("duration", durationSeconds)
            put("startedAt", startedAt); put("updatedAt", updatedAt)
            putJsonObject("deviceInfo") { put("clientName", "Kvekk"); put("deviceId", deviceId) }
        }, acceptEmpty = true)
    }
    suspend fun syncSession(id: String, currentTimeSeconds: Double, timeListenedSeconds: Double, durationSeconds: Double) = sessionAction(id, "sync", currentTimeSeconds, timeListenedSeconds, durationSeconds)
    suspend fun closeSession(id: String, currentTimeSeconds: Double, timeListenedSeconds: Double, durationSeconds: Double) = sessionAction(id, "close", currentTimeSeconds, timeListenedSeconds, durationSeconds)
    private suspend fun sessionAction(id: String, action: String, position: Double, listened: Double, duration: Double) {
        validateTime(position); validateTime(listened); validateTime(duration)
        // timeListened is a delta since the preceding confirmed sync, never the playback position.
        request("POST", policy.endpoint("api", "session", id, action), buildJsonObject { put("currentTime", position); put("timeListened", listened); put("duration", duration) }, acceptEmpty = true)
    }
    /** A successful upload response means accepted files, not completed scanning or a new item ID. */
    suspend fun upload(libraryId: String, folderId: String, title: String, files: List<AudiobookshelfUpload>, author: String? = null, series: String? = null, onProgress: (Int, Long, Long) -> Unit = { _, _, _ -> }) = withContext(Dispatchers.IO) {
        var sent = 0L
        val total = files.takeIf { list -> list.all { it.sizeBytes > 0 } }?.sumOf { it.sizeBytes } ?: 0L
        require(title.isNotBlank() && files.isNotEmpty())
        val sanitizedNames = files.map { uploadFilenameKey(it.name) }
        require(sanitizedNames.all { it.isNotEmpty() } && sanitizedNames.distinct().size == files.size) { "Audio filenames collide after server normalization. Rename the files before uploading." }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("library", libraryId).addFormDataPart("folder", folderId).addFormDataPart("title", title).apply {
            author?.let { addFormDataPart("author", it) }; series?.let { addFormDataPart("series", it) }
            files.forEachIndexed { index, file ->
                require(file.name.isNotBlank() && file.name.none { it == '/' || it == '\\' || it.isISOControl() } && file.name !in setOf(".", ".."))
                addFormDataPart("file$index", file.name, object : RequestBody() {
                    override fun contentType() = file.mimeType.toMediaType()
                    override fun contentLength() = file.sizeBytes
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) { file.openStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; sink.write(buffer, 0, n); sent += n; onProgress(index, sent, total) } } }
                })
            }
        }.build()
        // Never retry multipart after a 401 or network loss: the server may have accepted bytes.
        val c = credentials ?: throw AudiobookshelfException(401, "Connect Audiobookshelf first")
        val req = Request.Builder().url(policy.endpoint("api", "upload")).header("Authorization", "Bearer ${c.accessToken}").post(body).build()
        try { uploadResponse(req) }
        catch (e: AudiobookshelfException) { if (e.statusCode == null) throw AudiobookshelfException(message = "Upload response was lost; check the server before retrying") else throw e }
        catch (_: IOException) { throw AudiobookshelfException(message = "Upload response was lost; check the server before retrying") }
    }

    /** Remain cancellable until the response body is consumed, not merely until headers arrive. */
    private suspend fun uploadResponse(request: Request): String? = suspendCancellableCoroutine { continuation ->
        policy.check(request.url)
        if (closed) { continuation.resumeWithException(AudiobookshelfException(message = "Audiobookshelf connection closed")); return@suspendCancellableCoroutine }
        val call = http.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build().newCall(request)
        activeCalls.add(call)
        continuation.invokeOnCancellation { call.cancel(); activeCalls.remove(call) }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                activeCalls.remove(call)
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val itemId = response.use {
                        checkStatus(it)
                        val body = it.body
                        val source = body?.source()
                        val limit = 1024L * 1024L
                        if ((body?.contentLength() ?: 0) > limit) throw AudiobookshelfException(message = "Server response is too large")
                        source?.request(limit + 1)
                        if ((source?.buffer?.size ?: 0) > limit) throw AudiobookshelfException(message = "Server response is too large")
                        val result = runCatching { app.mybooks.sources.SourceJson.parse(source?.readUtf8().orEmpty()) as? JsonObject }.getOrNull()
                        // Only an explicit item reference proves indexing; never use an upload batch id.
                        (result?.text("libraryItemId") ?: result?.obj("libraryItem")?.text("id"))?.takeIf { id -> id.isNotBlank() }
                    }
                    if (continuation.isActive) continuation.resume(itemId)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally { activeCalls.remove(call) }
            }
        })
    }

    private suspend fun request(method: String, url: HttpUrl, body: JsonObject? = null, authenticated: Boolean = true, acceptEmpty: Boolean = false): JsonObject = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(policy.check(url)); val rb = body?.toString()?.toRequestBody(jsonType)
        b.method(method, if (method in setOf("POST", "PATCH")) rb ?: "{}".toRequestBody(jsonType) else null)
        objectResponse(if (authenticated) authorized(b.build()) else execute(b.build()), acceptEmpty)
    }
    private suspend fun authorized(request: Request, bulk: Boolean = false): Response {
        val before = credentials ?: throw AudiobookshelfException(401, "Connect Audiobookshelf first")
        val r = execute(request.newBuilder().header("Authorization", "Bearer ${before.accessToken}").build(), bulk)
        if (r.code != 401 || before.apiKey || before.refreshToken.isNullOrBlank() || request.body?.isOneShot() == true) return r
        r.close()
        refreshLock.withLock {
            if (credentials === before) {
                val refresh = Request.Builder().url(policy.endpoint("auth", "refresh")).header("x-refresh-token", before.refreshToken).post("{}".toRequestBody(jsonType)).build()
                val user = objectResponse(execute(refresh)).obj("user")
                val next = parseCredentials(user)
                if (before.userId != null && next.userId != before.userId) throw AudiobookshelfException(401, "Account changed; reconnect Audiobookshelf")
                onCredentialsChanged(next); credentials = next
            }
        }
        val next = credentials ?: throw AudiobookshelfException(401, "Reconnect Audiobookshelf")
        return execute(request.newBuilder().header("Authorization", "Bearer ${next.accessToken}").build(), bulk)
    }
    private suspend fun execute(original: Request, bulk: Boolean = false): Response {
        var req = original
        repeat(6) {
            policy.check(req.url)
            if (closed) throw AudiobookshelfException(message = "Audiobookshelf connection closed")
            val transport = if (bulk) http.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build() else http
            val call = transport.newCall(req)
            activeCalls.add(call)
            val r = try { suspendCancellableCoroutine<Response> { continuation ->
                continuation.invokeOnCancellation { call.cancel(); activeCalls.remove(call) }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { activeCalls.remove(call); if (continuation.isActive) continuation.resumeWithException(e) }
                    override fun onResponse(call: Call, response: Response) { if (continuation.isActive) {
                        val originalBody = response.body
                        val wrapped = originalBody?.let { body -> object : ResponseBody() {
                            private val wrappedSource = object : okio.ForwardingSource(body.source()) { override fun close() { try { super.close() } finally { activeCalls.remove(call) } } }.buffer()
                            override fun contentType() = body.contentType()
                            override fun contentLength() = body.contentLength()
                            override fun source() = wrappedSource
                            override fun close() { try { super.close() } finally { responseCalls.remove(this) } }
                        } }
                        if (wrapped == null) activeCalls.remove(call) else responseCalls[wrapped] = call
                        continuation.resume(response.newBuilder().body(wrapped).build())
                    } else { response.close(); activeCalls.remove(call) } }
                })
            } } catch (_: IOException) { throw AudiobookshelfException(message = "Cannot reach Audiobookshelf; check connection and retry") }
            if (r.code !in setOf(301, 302, 303, 307, 308)) return r
            val next = r.header("Location"); val code = r.code; r.close()
            if (next == null) throw AudiobookshelfException(message = "Server returned an invalid redirect")
            // Resolve actual HTTP redirects without rewriting an escaped prefix back into scope.
            val url = req.url.resolve(next) ?: throw AudiobookshelfException(message = "Server returned an invalid redirect")
            try { policy.check(url) } catch (_: IllegalArgumentException) { throw AudiobookshelfException(message = "Server redirect leaves approved connection") }
            if (req.method != "GET" && req.method != "HEAD") throw AudiobookshelfException(code, "Server redirected a write; check the server URL before retrying")
            req = req.newBuilder().url(url).build()
        }
        throw AudiobookshelfException(message = "Too many server redirects")
    }
    private fun objectResponse(response: Response, acceptEmpty: Boolean = false): JsonObject = response.use {
        checkStatus(it)
        val body = it.body ?: if (acceptEmpty) return@use JsonObject(emptyMap()) else throw AudiobookshelfException(message = "Server returned no data")
        if (body.contentLength() > 8 * 1024 * 1024) throw AudiobookshelfException(message = "Server response is too large")
        val source = body.source(); source.request(8L * 1024 * 1024 + 1)
        if (source.buffer.size > 8L * 1024 * 1024) throw AudiobookshelfException(message = "Server response is too large")
        val text = source.readUtf8()
        if (acceptEmpty && (text.isBlank() || text == "OK")) return@use JsonObject(emptyMap())
        try { app.mybooks.sources.SourceJson.parse(text) as? JsonObject ?: throw IllegalArgumentException() } catch (_: Exception) { throw AudiobookshelfException(message = "Server returned invalid data") }
    }
    private fun checkStatus(r: Response) { if (!r.isSuccessful) throw AudiobookshelfException(r.code, when (r.code) { 401 -> "Reconnect Audiobookshelf"; 403 -> "This account does not have permission"; 404 -> "Server item was not found"; 429 -> "Too many requests; try again later"; else -> "Audiobookshelf request failed (${r.code})" }) }
    private fun parseCredentials(user: JsonObject): AudiobookshelfCredentials {
        val access = user.text("accessToken")?.takeIf { it.isNotBlank() } ?: throw AudiobookshelfException(401, "Server did not return an access token")
        val refresh = user.text("refreshToken")?.takeIf { it.isNotBlank() } ?: throw AudiobookshelfException(401, "Server did not return a refresh token")
        return AudiobookshelfCredentials(access, refresh, user.text("id") ?: throw AudiobookshelfException(401, "Server returned no account identity"))
    }
    /** Mirrors v2.35 fileUtils.sanitizeFilename to detect collisions before any upload bytes. */
    private fun uploadFilenameKey(name: String): String {
        var clean = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC).replaceFirst(":", " - ")
            .filter { it !in "/?<>\\:*|\"" && !it.isISOControl() }
        if (clean.all { it == '.' } || Regex("(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?$").matches(clean)) clean = ""
        clean = clean.trimEnd('.', ' ').replace(Regex("\\s+"), " ")
        val dot = clean.lastIndexOf('.').takeIf { it > 0 } ?: clean.length
        val extension = clean.substring(dot)
        if (clean.length > 127) {
            val maxStem = (127 - extension.length).coerceAtLeast(0)
            val stem = clean.substring(0, dot).take(maxStem).trimEnd { it.isHighSurrogate() }.trim()
            clean = stem + extension
        }
        return clean.lowercase(java.util.Locale.ROOT)
    }
    private fun validateTime(value: Double?) { require(value == null || (value.isFinite() && value >= 0)) { "Invalid playback time" } }
}
