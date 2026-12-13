package app.mybooks.sources.audiobookshelf

import android.content.Context
import android.security.NetworkSecurityPolicy
import app.mybooks.BuildConfig
import app.mybooks.data.Book
import app.mybooks.data.LibraryRepository
import app.mybooks.sources.auth.AndroidSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class AudiobookshelfRepository(private val context: Context, private val library: LibraryRepository) {
    private val coverCache = AudiobookshelfCoverCache(java.io.File(context.noBackupFilesDir, "audiobookshelf-covers")) { bytes ->
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 && bounds.outWidth.toLong() * bounds.outHeight <= 16_000_000
    }
    private val store = AudiobookshelfStore(context)
    private val secrets = AndroidSecretStore(context)
    /** Lazy so construction does no file IO; first use (preloaded off-main by [startBackgroundSync]) reads it. */
    val deviceId: String by lazy { store.deviceId() }
    private val lock = Mutex()
    private val syncLock = Mutex()
    private val connectionLock = Mutex()
    private val importLock = Mutex()
    @Volatile private var backgroundStarted = false
    // Loaded on first access, never published empty: an early observer waits for the real state instead of seeing "signed out".
    private val mutableState by lazy { MutableStateFlow(store.read()) }
    val state: kotlinx.coroutines.flow.StateFlow<AudiobookshelfState> by lazy { mutableState.asStateFlow() }
    val recoveryNotice: String? get() { state; return store.recoveryNotice }
    /** Listening ticks mutate memory only; disk is written at most every [PROGRESS_PERSIST_INTERVAL_MS]. A process kill can lose
     * up to that interval (plus a retry delay if disk writes fail) of pending progress and its server sync; seek/finish intents, [flushProgress],
     * app-backgrounding and [syncNow] flush immediately to bound the exposure. */
    private val progressWrites by lazy { AudiobookshelfWriteCoalescer(PROGRESS_PERSIST_INTERVAL_MS, android.os.SystemClock::elapsedRealtime) { store.write(mutableState.value) } }
    /** Persists any coalesced progress now. Cheap no-op when nothing is dirty. */
    @Synchronized fun flushProgress() { progressWrites.flush() }
    val localBooks = library.books
    @Volatile private var generation = 0L
    private val mutableGeneration = MutableStateFlow(0L)
    val connectionGeneration = mutableGeneration.asStateFlow()
    private var activeClient: AudiobookshelfClient? = null
    @Synchronized private fun update(block: (AudiobookshelfState) -> AudiobookshelfState) {
        val next = block(mutableState.value)
        store.write(next) // Includes any coalesced progress already applied in memory.
        mutableState.value = next
        progressWrites.noteWritten()
    }
    @Synchronized private fun updateInMemory(block: (AudiobookshelfState) -> AudiobookshelfState) {
        val current = mutableState.value
        val next = block(current)
        if (next === current) return
        mutableState.value = next
        try { progressWrites.markDirty() } catch (_: Exception) { /* stays dirty; retried by the dirty-write pump */ }
    }
    private fun policy(endpoint: String, allow: Boolean): AudiobookshelfUrlPolicy {
        if (endpoint.trim().startsWith("http:")) {
            require(BuildConfig.DEBUG && allow) { "Use an HTTPS server URL. HTTP is available only in an explicitly configured development build." }
            val host = endpoint.toHttpUrlOrNull()?.host ?: error("Enter a valid server URL")
            require(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)) { "This build does not allow HTTP for this server. Configure HTTPS." }
        }
        return AudiobookshelfUrlPolicy(endpoint, BuildConfig.DEBUG && allow)
    }
    private fun credentialKey(id: String) = "audiobookshelf.$id"
    private fun saveCredentials(id: String, c: AudiobookshelfCredentials) = secrets.write(credentialKey(id), JSONObject()
        .put("access", c.accessToken).put("refresh", c.refreshToken).put("user", c.userId).put("apiKey", c.apiKey).toString())
    private fun loadCredentials(id: String): AudiobookshelfCredentials {
        val o = JSONObject(secrets.read(credentialKey(id)) ?: error("Reconnect Audiobookshelf to continue."))
        return AudiobookshelfCredentials(o.getString("access"), o.optString("refresh").takeIf { it.isNotBlank() && it != "null" },
            o.optString("user").takeIf { it.isNotBlank() && it != "null" }, o.optBoolean("apiKey"))
    }
    fun client(): AudiobookshelfClient {
        val c = state.value.connection?.takeIf { it.connected } ?: error("Connect Audiobookshelf first.")
        val token = generation
        return activeClient ?: synchronized(this) {
            check(generation == token && state.value.connection == c) { "Connection changed" }
            activeClient ?: AudiobookshelfClient(policy(c.endpoint, c.allowLanHttp),
            credentials = loadCredentials(c.id), onCredentialsChanged = { credentials ->
                synchronized(this) {
                check(generation == token && state.value.connection?.let { it.connected && it.id == c.id && it.accountId == c.accountId } == true) { "Connection changed" }
                saveCredentials(c.id, credentials)
                }
            }).also { activeClient = it } }
    }
    suspend fun connect(endpoint: String, username: String = "", password: String = "", apiKey: String = "", allowLanHttp: Boolean = false) = withContext(Dispatchers.IO) { connectionLock.withLock {
        val token = generation
        val policy = policy(endpoint, allowLanHttp)
        var credentials: AudiobookshelfCredentials? = apiKey.trim().takeIf { it.isNotEmpty() }?.let { AudiobookshelfCredentials(it, apiKey = true) }
        val temporary = AudiobookshelfClient(policy, credentials = credentials, onCredentialsChanged = { credentials = it })
        temporary.status()
        val user = if (credentials == null) temporary.login(username.trim(), password) else temporary.me()
        val previous = state.value.connection
        // Reuse a namespace only after fresh auth proves canonical endpoint + account identity.
        val old = (state.value.knownConnections + listOfNotNull(previous)).lastOrNull {
            it.endpoint == policy.baseUrl.toString() && it.accountId == user.id
        }
        val same = old?.endpoint == policy.baseUrl.toString() && old.accountId == user.id
        val connection = AudiobookshelfConnection(id = if (same) old!!.id else UUID.randomUUID().toString(), endpoint = policy.baseUrl.toString(),
            accountId = user.id, username = user.username, libraryId = if (same) old!!.libraryId else null,
            libraryName = if (same) old!!.libraryName else null, allowLanHttp = allowLanHttp)
        synchronized(this) {
        check(token == generation) { "Connection changed. Connect again." }
        saveCredentials(connection.id, requireNotNull(credentials))
        generation++; mutableGeneration.value = generation; activeClient?.close(); activeClient = null
        update { it.copy(connection = connection, knownConnections = (it.knownConnections + listOfNotNull(previous)).filterNot { known -> known.id == connection.id }.distinctBy { known -> known.id } + connection) }
        if (previous != null && previous.id != connection.id) secrets.delete(credentialKey(previous.id))
        }
        temporary.close()
    } }
    suspend fun disconnect() = withContext(Dispatchers.IO) { lock.withLock {
        synchronized(this) {
        val c = state.value.connection ?: return@withLock
        generation++; mutableGeneration.value = generation; activeClient?.close(); activeClient = null
        update { it.copy(connection = c.copy(connected = false)) }
        secrets.delete(credentialKey(c.id))
        }
    } }
    suspend fun libraries(): List<AudiobookshelfLibrary> = withContext(Dispatchers.IO) { client().libraries().filter { it.mediaType == "book" } }
    suspend fun selectLibrary(library: AudiobookshelfLibrary) = withContext(Dispatchers.IO) {
        val token = generation
        check(libraries().any { it.id == library.id }) { "This library is no longer available." }
        check(token == generation) { "Connection changed" }
        update { s ->
            val selected = requireNotNull(s.connection).copy(libraryId = library.id, libraryName = library.name)
            s.copy(connection = selected, knownConnections = s.knownConnections.filterNot { it.id == selected.id } + selected)
        }
    }
    suspend fun browse(page: Int = 0, query: String = ""): AudiobookshelfPage = withContext(Dispatchers.IO) {
        val token = generation
        val c = requireNotNull(state.value.connection)
        val result = client().items(requireNotNull(c.libraryId) { "Choose a library first." }, page, 40, query.takeIf { it.isNotBlank() })
        check(token == generation && state.value.connection == c) { "Connection changed. Refresh this library." }
        result
    }
    suspend fun importItem(item: AudiobookshelfItem): Book = withContext(Dispatchers.IO) { importLock.withLock {
        val token = generation
        val c = state.value.connection?.takeIf { it.connected } ?: error("Connect Audiobookshelf first.")
        check(item.libraryId == c.libraryId) { "Choose this book's server library first." }
        val identity = listOf(c.id, c.accountId, item.libraryId, item.id).joinToString(":")
        val existing = library.dao.allBooks().firstOrNull { it.sourceId == SOURCE_ID && it.sourceBookId == identity }
        if (existing != null) {
            val cover = coverModel(item, c.id)
            return@withLock if (cover != null && !app.mybooks.data.isUserCover(existing.coverUrl)) existing.copy(coverUrl = cover) else existing
        }
        val remote = client().item(item.id)
        check(token == generation) { "Connection changed" }
        check(remote.libraryId == c.libraryId) { "The server moved this book. Refresh the library." }
        val tracks = remote.tracks.sortedBy { it.index }
        val revision = mediaRevision(tracks)
        val book = Book(title = remote.title, author = remote.author.ifBlank { "Unknown author" }, description = remote.description,
            coverUrl = coverModel(remote, c.id), sourceId = SOURCE_ID, sourceBookId = identity, narrator = remote.narrator, series = remote.series,
            durationMs = (remote.durationSeconds * 1000).toLong(), sizeBytes = remote.sizeBytes)
        // Artwork may suspend: do not commit an old account's import after connection changes.
        check(token == generation && state.value.connection == c) { "Connection changed" }
        // Explicit re-import after local removal gets a new local identity; old pending writes stay detached.
        val mapping = AudiobookshelfMapping(c.id, c.accountId, item.libraryId, item.id, book.id, revision,
            tracks.map { (it.durationSeconds * 1000).toLong() })
        update { it.copy(mappings = it.mappings.filterNot { m -> m.connectionId == c.id && m.accountId == c.accountId && m.libraryId == item.libraryId && m.itemId == item.id } + mapping) }
        val saved = book.copy(id = mapping.bookId,
            tracks = tracks.mapIndexed { index, track -> app.mybooks.data.AudioTrack("abs://${mapping.bookId}/$index", track.name, (track.durationSeconds * 1000).toLong()) },
            acquisitionUri = "audiobookshelf:${mapping.bookId}", acquisitionKind = "HTTP_SET")
        library.add(saved, setOf(SOURCE_ID))
        saved
    } }
    /** Import the selected shelf without switching accounts or libraries midway through pagination. */
    suspend fun importSelectedLibrary(): Int = withContext(Dispatchers.IO) {
        val token = generation
        val connection = state.value.connection?.takeIf { it.connected } ?: error("Reconnect Audiobookshelf first.")
        requireNotNull(connection.libraryId) { "Choose an Audiobookshelf library first." }
        fun checkSelection() {
            check(token == generation && state.value.connection == connection) {
                "Audiobookshelf connection or library changed. Sync again."
            }
        }
        var index = 0
        var count = 0
        do {
            checkSelection()
            val batch = browse(index)
            checkSelection()
            check(batch.limit > 0) { "Audiobookshelf returned an invalid page. Try syncing again." }
            batch.items.forEach {
                checkSelection()
                importItem(it)
                count++
            }
            index++
        } while (index.toLong() * batch.limit < batch.total && batch.items.isNotEmpty())
        checkSelection()
        count
    }

    suspend fun importCatalog(book: app.mybooks.sources.CatalogBook): Book {
        check(book.sourceId == SOURCE_ID)
        val c = state.value.connection?.takeIf { it.connected } ?: error("Reconnect Audiobookshelf first.")
        val prefix = listOf(c.id, c.accountId, requireNotNull(c.libraryId)).joinToString(":") + ":"
        check(book.id.startsWith(prefix)) { "This result belongs to another server account. Search again." }
        val token = generation
        val remoteClient = client()
        val item = remoteClient.item(book.id.removePrefix(prefix))
        check(token == generation) { "Connection changed" }
        return importItem(item)
    }
    suspend fun rememberDownload(bookId: String, jobId: String) = withContext(Dispatchers.IO) {
        mapping(bookId)
        library.transaction {
            val current = library.dao.book(bookId) ?: error("This book was removed from the Library.")
            library.dao.save(current.copy(acquisitionId = jobId))
        }
    }
    suspend fun acceptDownloaded(bookId: String, tracks: List<app.mybooks.data.AudioTrack>) = withContext(Dispatchers.IO) {
        mapping(bookId)
        check(tracks.isNotEmpty() && tracks.none { it.offlinePackage || android.net.Uri.parse(it.uri).scheme !in setOf("file", "content") })
        library.transaction {
            val current = library.dao.book(bookId) ?: error("This book was removed from the Library.")
            library.dao.save(current.copy(tracks = tracks, acquisitionSourceId = SOURCE_ID, durationMs = tracks.sumOf { it.durationMs }.takeIf { it > 0 } ?: current.durationMs,
                sizeBytes = tracks.sumOf { it.sizeBytes }.takeIf { it > 0 } ?: current.sizeBytes))
        }
    }
    /** Pull only at explicit idle resume. Dirty local progress always wins until conflict review. */
    suspend fun preparePlayback(book: Book): Book = withContext(Dispatchers.IO) {
        val current = library.dao.book(book.id) ?: error("This book was removed from the Library.")
        val local = current.tracks.isNotEmpty() && current.tracks.all { android.net.Uri.parse(it.uri).scheme in setOf("file", "content") && !it.offlinePackage }
        if (state.value.connection?.connected != true && local) return@withContext current
        val token = generation
        val m = mapping(book.id)
        val remoteClient = client()
        if (state.value.pending.any { it.bookId == book.id }) return@withContext current
        val remote = try {
            val item = remoteClient.item(m.itemId)
            check(item.libraryId == m.libraryId && mediaRevision(item.tracks.sortedBy { it.index }) == m.mediaRevision) { "Server audio changed. Refresh this recording." }
            remoteClient.progress(m.itemId).position()
        } catch (e: AudiobookshelfException) {
            if (e.statusCode == null && local) return@withContext current else throw e
        }
        check(token == generation) { "Connection changed" }
        if (remote == null) return@withContext current
        lock.withLock {
            // Listening may have started while the remote response was in flight.
            if (state.value.pending.any { it.bookId == book.id }) return@withLock library.dao.book(book.id) ?: current
            check(token == generation) { "Connection changed" }
            check(m.durationsMs.isNotEmpty() && m.durationsMs.all { it > 0 }) { "Refresh the server audio before resuming." }
            var remaining = remote.positionMs.coerceAtLeast(0); var track = 0
            while (track < m.durationsMs.lastIndex && remaining >= m.durationsMs[track]) { remaining -= m.durationsMs[track]; track++ }
            val fresh = library.dao.book(book.id) ?: error("This book was removed from the Library.")
            val updated = fresh.copy(trackIndex = track, positionMs = remaining.coerceAtMost(m.durationsMs[track]), finished = remote.finished)
            library.dao.save(updated)
            library.dao.progress(book.id, track, updated.positionMs, System.currentTimeMillis())
            update { it.copy(baselines = it.baselines + (book.id to remote)) }
            updated
        }
    }
    fun mapping(bookId: String): AudiobookshelfMapping {
        val c = state.value.connection?.takeIf { it.connected } ?: error("Reconnect Audiobookshelf to continue.")
        return state.value.mappings.firstOrNull { it.bookId == bookId && it.connectionId == c.id && it.accountId == c.accountId }
            ?: error("This book belongs to another server account. Reconnect its original account.")
    }
    suspend fun remoteItem(bookId: String): AudiobookshelfItem = withContext(Dispatchers.IO) {
        val token = generation
        val m = mapping(bookId)
        val item = client().item(m.itemId)
        check(token == generation && item.libraryId == m.libraryId) { "Server identity changed. Refresh this book." }
        check(mediaRevision(item.tracks.sortedBy { it.index }) == m.mediaRevision) { "Server audio changed. Remove and explicitly re-import this recording before playing or syncing." }
        item
    }
    private data class MediaScope(val token: Long, val connection: AudiobookshelfConnection,
        val mapping: AudiobookshelfMapping, val client: AudiobookshelfClient)
    private fun mediaScope(bookId: String): MediaScope {
        val token = generation
        val connection = state.value.connection?.takeIf { it.connected } ?: error("Reconnect Audiobookshelf to continue.")
        return MediaScope(token, connection, mapping(bookId), client()).also(::checkMediaScope)
    }
    private fun checkMediaScope(scope: MediaScope) {
        val current = state.value.connection
        check(generation == scope.token && current?.connected == true && current.id == scope.connection.id &&
            current.accountId == scope.connection.accountId && current.endpoint == scope.connection.endpoint &&
            activeClient === scope.client && mapping(scope.mapping.bookId) == scope.mapping) { "Server account changed. Reconnect this book's original account." }
    }
    private suspend fun mediaItem(scope: MediaScope): AudiobookshelfItem {
        val item = scope.client.item(scope.mapping.itemId)
        checkMediaScope(scope)
        check(item.libraryId == scope.mapping.libraryId && mediaRevision(item.tracks.sortedBy { it.index }) == scope.mapping.mediaRevision) {
            "Server audio changed. Remove and explicitly re-import this recording before playing or syncing."
        }
        return item
    }
    /** Metadata and body requests share one account/client snapshot across every suspension point. */
    suspend fun openTrack(bookId: String, index: Int, range: String? = null): okhttp3.Response = withContext(Dispatchers.IO) {
        val scope = mediaScope(bookId)
        val item = mediaItem(scope)
        val track = item.tracks.sortedBy { it.index }.getOrNull(index) ?: error("Server track is no longer available")
        val reference = track.contentUrl.ifBlank { track.ino?.let { "api/items/${item.id}/file/$it" } ?: error("Server audio reference is missing") }
        checkMediaScope(scope)
        val response = scope.client.openMedia(reference, range)
        try { checkMediaScope(scope); response }
        catch (failure: Throwable) { scope.client.cancelMedia(response); response.close(); throw failure }
    }
    /** Only ephemeral scoped transport enters the shared downloader; credentials are never persisted. */
    suspend fun mediaFiles(bookId: String): List<app.mybooks.downloads.HttpFileInput> = withContext(Dispatchers.IO) {
        val scope = mediaScope(bookId)
        check(scope.client.me().canDownload) { "This account cannot download server audio." }
        checkMediaScope(scope)
        val item = mediaItem(scope)
        check(item.tracks.isNotEmpty()) { "This server book has no audio tracks." }
        val transport = object : app.mybooks.downloads.ScopedHttpTransport {
            override fun validate(url: String) { checkMediaScope(scope); scope.client.policy.resolve(url) }
            override suspend fun open(url: String, headers: Map<String, String>): app.mybooks.downloads.ScopedHttpResponse {
                validate(url)
                val response = scope.client.openMedia(url, extraHeaders = okhttp3.Headers.Builder().apply {
                    headers.forEach { (name, value) -> add(name, value) }
                }.build())
                try { checkMediaScope(scope) }
                catch (failure: Throwable) { scope.client.cancelMedia(response); response.close(); throw failure }
                return app.mybooks.downloads.ScopedHttpResponse(response) { scope.client.cancelMedia(response) }
            }
        }
        item.tracks.sortedBy { it.index }.mapIndexed { index, track ->
            val reference = track.contentUrl.ifBlank { track.ino?.let { "api/items/${item.id}/file/$it" } ?: error("Server audio file is unavailable.") }
            val url = scope.client.policy.resolve(reference).toString()
            app.mybooks.downloads.HttpFileInput(url, track.name, sequence = index, transport = transport,
                stableIdentity = "${scope.mapping.connectionId}:${scope.mapping.accountId}:${item.id}:${audiobookshelfTrackKey(track)}:${track.durationSeconds}:${track.startOffsetSeconds}")
        }
    }
    private fun mediaRevision(tracks: List<AudiobookshelfTrack>) = audiobookshelfMediaRevision(tracks)
    /** Called only for actual output progress or a distinct explicit seek/completion action. */
    suspend fun recordProgress(bookId: String, track: Int, position: Long, finished: Boolean? = null,
        intent: String = "listening", listenedMs: Long = 0, eventAt: Long = System.currentTimeMillis(),
        startTrack: Int? = null, startPosition: Long? = null, startedAt: Long? = null) = withContext(Dispatchers.IO) { lock.withLock {
        val token = generation
        val connection = state.value.connection ?: return@withLock
        val m = state.value.mappings.firstOrNull { it.bookId == bookId && it.connectionId == connection.id && it.accountId == connection.accountId } ?: return@withLock
        if (m.durationsMs.isEmpty() || m.durationsMs.any { it <= 0 } || track !in m.durationsMs.indices) return@withLock
        val absolute = m.durationsMs.take(track).sum() + position.coerceIn(0, m.durationsMs[track])
        val book = library.dao.book(bookId) ?: return@withLock
        val actualStart = if (listenedMs > 0 && startTrack != null && startTrack in m.durationsMs.indices && startPosition != null)
            m.durationsMs.take(startTrack).sum() + startPosition.coerceIn(0, m.durationsMs[startTrack]) else null
        val durable = intent != "listening" || finished != null
        updateInMemory { s ->
            if (token != generation || s.connection?.let { it.id == connection.id && it.accountId == connection.accountId } != true) return@updateInMemory s
            val previous = s.pending.firstOrNull { it.bookId == bookId }
            val latestEvent = previous == null || eventAt >= previous.updatedAt
            val firstActualStart = actualStart != null && (previous?.startPositionMs == null || (startedAt ?: eventAt) < (previous?.startedAt ?: Long.MAX_VALUE))
            val next = AudiobookshelfPending(bookId, s.sequence + 1,
                if (latestEvent) AudiobookshelfPosition(absolute, finished ?: book.finished, eventAt) else previous!!.position,
                previous?.baseline ?: s.baselines[bookId], m.mediaRevision,
                previous?.conflict, previous?.uncertain ?: false, if (latestEvent) intent else previous!!.intent,
                (previous?.listenedMs ?: 0) + listenedMs.coerceAtLeast(0), previous?.sessionId ?: UUID.randomUUID().toString(),
                if (firstActualStart) startedAt ?: eventAt else previous?.startedAt ?: eventAt,
                maxOf(previous?.updatedAt ?: eventAt, eventAt), if (firstActualStart) actualStart else previous?.startPositionMs)
            s.copy(sequence = next.sequence, pending = s.pending.filterNot { it.bookId == bookId } + next)
        }
        if (durable) flushProgress() // seek / finish / unfinish are rare and must survive a kill.
    } }
    private fun AudiobookshelfProgress?.position() = this?.let { AudiobookshelfPosition((it.currentTimeSeconds * 1000).toLong(), it.isFinished, it.lastUpdate) }
    private fun samePosition(a: AudiobookshelfPosition?, b: AudiobookshelfPosition?) =
        a?.positionMs == b?.positionMs && a?.finished == b?.finished && a?.updatedAt == b?.updatedAt
    /** Observe-before-write, durable uncertain writes and confirmation. A concurrent server write can still race. */
    suspend fun syncNow() = withContext(Dispatchers.IO) { syncLock.withLock {
        flushProgress()
        val token = generation
        val c = state.value.connection?.takeIf { it.connected } ?: error("Reconnect Audiobookshelf first.")
        val remoteClient = client()
        state.value.mappings.filter { it.connectionId == c.id && it.accountId == c.accountId && state.value.pending.any { p -> p.bookId == it.bookId && p.conflict == null } }.forEach { m ->
            val pending = state.value.pending.firstOrNull { it.bookId == m.bookId }
            if (library.dao.book(m.bookId) == null) {
                update { it.copy(pending = it.pending.filterNot { p -> p.bookId == m.bookId }) }
                return@forEach
            }
            val item = remoteClient.item(m.itemId)
            check(item.libraryId == m.libraryId && mediaRevision(item.tracks.sortedBy { it.index }) == m.mediaRevision) { "Server audio changed. Refresh this recording." }
            val remote = remoteClient.progress(m.itemId).position()
            check(token == generation) { "Connection changed" }
            if (pending == null) { update { it.copy(baselines = if (remote == null) it.baselines - m.bookId else it.baselines + (m.bookId to remote)) }; return@forEach }
            if (pending.conflict != null) return@forEach
            if (pending.uncertain || !samePosition(remote, pending.baseline)) {
                update { it.copy(pending = it.pending.map { p -> if (p.bookId == m.bookId && p.sequence == pending.sequence) p.copy(conflict = remote ?: AudiobookshelfPosition(0, false)) else p }) }
                return@forEach
            }
            var claimed = false
            update { s -> s.copy(pending = s.pending.map { p -> if (p.bookId == m.bookId && p.sequence == pending.sequence) {
                claimed = true; p.copy(uncertain = true)
            } else p }) }
            if (!claimed) return@forEach
            if (pending.listenedMs > 0 && pending.startPositionMs != null) remoteClient.localSync(pending.sessionId, m.itemId,
                pending.position.positionMs / 1000.0, pending.listenedMs / 1000.0, m.durationsMs.sum() / 1000.0,
                pending.startedAt, pending.updatedAt, deviceId = deviceId, startPositionSeconds = pending.startPositionMs / 1000.0)
            remoteClient.updateProgress(m.itemId, AudiobookshelfProgressUpdate(pending.position.positionMs / 1000.0, m.durationsMs.sum() / 1000.0, pending.position.finished))
            val confirmed = remoteClient.progress(m.itemId).position()
            check(token == generation) { "Connection changed" }
            if (confirmed != null && kotlin.math.abs(confirmed.positionMs - pending.position.positionMs) < 1000 && confirmed.finished == pending.position.finished) {
                update { s -> s.copy(pending = s.pending.mapNotNull { p ->
                    if (p.bookId != m.bookId) p else if (p.sequence == pending.sequence) null
                    else p.copy(baseline = confirmed, uncertain = false)
                }, baselines = s.baselines + (m.bookId to confirmed)) }
            } else update { it.copy(pending = it.pending.map { p -> if (p.bookId == m.bookId) p.copy(conflict = confirmed ?: AudiobookshelfPosition(0, false)) else p }) }
        }
    } }
    suspend fun resolveConflict(bookId: String, usePhone: Boolean) = withContext(Dispatchers.IO) { lock.withLock {
        val token = generation
        val m = mapping(bookId)
        val remoteClient = client()
        val pending = state.value.pending.firstOrNull { it.bookId == bookId } ?: return@withLock
        val latest = remoteClient.progress(m.itemId).position()
        check(token == generation) { "Connection changed" }
        if (usePhone) update { it.copy(pending = it.pending.map { p -> if (p.bookId == bookId) p.copy(baseline = latest, conflict = null, uncertain = false) else p }, baselines = if (latest == null) it.baselines - bookId else it.baselines + (bookId to latest)) }
        else {
            val server = latest ?: AudiobookshelfPosition(0, false)
            val book = library.dao.book(bookId) ?: return@withLock
            check(m.durationsMs.isNotEmpty() && m.durationsMs.all { it > 0 }) { "Refresh this book's audio before applying server progress." }
            var remaining = server.positionMs.coerceAtLeast(0)
            var track = 0
            while (track < m.durationsMs.lastIndex && remaining >= m.durationsMs[track]) { remaining -= m.durationsMs[track]; track++ }
            library.dao.save(book.copy(trackIndex = track, positionMs = remaining.coerceAtMost(m.durationsMs[track]), finished = server.finished))
            library.dao.progress(bookId, track, remaining.coerceAtMost(m.durationsMs[track]), System.currentTimeMillis())
            update { it.copy(pending = it.pending.filterNot { p -> p.bookId == bookId }, baselines = if (latest == null) it.baselines - bookId else it.baselines + (bookId to latest)) }
        }
    } }
    /** Process-lifetime retry pump; durable pending state is picked up again after app restart. */
    @Synchronized fun startBackgroundSync(scope: kotlinx.coroutines.CoroutineScope) {
        if (backgroundStarted) return
        backgroundStarted = true
        scope.launch { state.value; deviceId } // Warm the lazy file reads off the main thread.
        scope.launch {
            runAudiobookshelfDirtyPump(
                awaitDirty = { progressWrites.dirty.first { it } },
                delayUntilDue = { synchronized(this@AudiobookshelfRepository) { progressWrites.delayUntilDue() } },
                flush = { synchronized(this@AudiobookshelfRepository) { progressWrites.flushIfDue() } }
            )
        }
        scope.launch {
            state.map { it.connection }.distinctUntilChanged().collectLatest { connection ->
                if (connection?.connected == true) refreshImportedCovers()
            }
        }
        scope.launch {
            val candidates = state.distinctUntilChanged(AudiobookshelfState::sameSyncCandidates)
            runAudiobookshelfRetryPump(
                awaitEligible = { candidates.first { it.hasEligibleBackgroundSync() } },
                eligible = { state.value.hasEligibleBackgroundSync() },
                sync = { syncNow() },
                retryKey = { connectionGeneration.value to state.value.connection },
                wait = { timeout, key ->
                    kotlinx.coroutines.withTimeoutOrNull(timeout) {
                        combine(candidates, connectionGeneration) { s, generation ->
                            if (s.hasEligibleBackgroundSync()) generation to s.connection else null
                        }.first { it != key }
                    }
                }
            )
        }
    }
    /** Token-free model for Coil; its fetcher checks this namespace before even reading cached artwork. */
    fun coverReference(item: AudiobookshelfItem, connectionId: String): String? {
        val c = state.value.connection?.takeIf { it.connected && it.id == connectionId } ?: return null
        if (item.coverPath == null || item.libraryId.isBlank()) return null
        return android.net.Uri.Builder().scheme("abs-cover").authority(c.id).appendPath(c.accountId)
            .appendPath(item.libraryId).appendPath(item.id).build().toString()
    }
    fun cachedCoverModel(item: AudiobookshelfItem, connectionId: String): String? {
        val c = state.value.connection?.takeIf { it.connected && it.id == connectionId } ?: return null
        return coverCache.cached(AudiobookshelfCoverCache.scope(c.endpoint, c.id, c.accountId, item.libraryId, item.id))
    }
    suspend fun coverModel(item: AudiobookshelfItem, connectionId: String): String? = withContext(Dispatchers.IO) {
        val c = state.value.connection?.takeIf { it.connected && it.id == connectionId } ?: return@withContext null
        if (item.coverPath == null) return@withContext null
        cacheCover(c, item.libraryId, item.id)
    }
    /** Custom image models never inherit a different account's cached file after disconnect/switch. */
    suspend fun resolveCoverReference(reference: String): String? = withContext(Dispatchers.IO) {
        val uri = android.net.Uri.parse(reference)
        if (uri.scheme != "abs-cover" || uri.query != null || uri.fragment != null || uri.pathSegments.size != 3) return@withContext null
        val c = state.value.connection?.takeIf { it.connected && it.id == uri.host && it.accountId == uri.pathSegments[0] } ?: return@withContext null
        cacheCover(c, uri.pathSegments[1], uri.pathSegments[2], verifyLibrary = true)
    }
    private suspend fun cacheCover(c: AudiobookshelfConnection, libraryId: String, itemId: String, verifyLibrary: Boolean = false): String? {
        val token = generation
        val current = { generation == token && state.value.connection?.let { it.connected && it.id == c.id && it.accountId == c.accountId && it.endpoint == c.endpoint } == true }
        if (!current() || libraryId.isBlank() || itemId.isBlank()) return null
        val remote = synchronized(this) { if (!current()) return null else client() }
        val scope = AudiobookshelfCoverCache.scope(c.endpoint, c.id, c.accountId, libraryId, itemId)
        val uri = coverCache.load(scope, current) {
            if (!current()) return@load null
            if (verifyLibrary && remote.item(itemId).libraryId != libraryId) return@load null
            if (!current()) return@load null
            remote.cover(itemId)
        } ?: return null
        if (!current()) return null
        // A browse fetch can enrich the already imported exact recording, never a title-matched book.
        try { library.transaction {
            if (!current()) return@transaction
            val mapping = state.value.mappings.firstOrNull { it.connectionId == c.id && it.accountId == c.accountId && it.libraryId == libraryId && it.itemId == itemId }
            val book = mapping?.let { library.dao.book(it.bookId) }
            if (book != null && !app.mybooks.data.isUserCover(book.coverUrl) && book.sourceId == SOURCE_ID && book.coverUrl != uri) library.dao.save(book.copy(coverUrl = uri))
        } } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A missing optional cover must not fail the listener action. */ }
        return if (current()) uri else null
    }
    private suspend fun refreshImportedCovers() {
        val c = state.value.connection?.takeIf { it.connected } ?: return
        val remote = client()
        state.value.mappings.filter { it.connectionId == c.id && it.accountId == c.accountId }.forEach { mapping ->
            val book = library.dao.book(mapping.bookId) ?: return@forEach
            if (runCatching { val uri = java.net.URI(book.coverUrl ?: ""); uri.scheme == "file" && java.io.File(uri).isFile }.getOrDefault(false)) return@forEach
            try { coverModel(remote.item(mapping.itemId), c.id) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Missing artwork never blocks connection or progress sync. */ }
        }
    }
    fun canUpload(book: Book): Boolean = book.tracks.isNotEmpty() && book.tracks.all {
        !it.offlinePackage && android.net.Uri.parse(it.uri).scheme in setOf("file", "content") && app.mybooks.data.isAudioFile(it.name)
    }
    private val uploadLock = Mutex()
    private val uploadEnqueueLock = Mutex()
    fun uploadReceipt(bookId: String): AudiobookshelfUploadReceipt? {
        val c = state.value.connection ?: return null
        return state.value.uploads.lastOrNull { it.bookId == bookId && it.connectionId == c.id && it.accountId == c.accountId && it.status in setOf("accepted", "uncertain", "blocked-duplicate") }
    }
    fun uploadLink(receipt: AudiobookshelfUploadReceipt): String? {
        val c = state.value.connection?.takeIf { it.id == receipt.connectionId && it.accountId == receipt.accountId } ?: return null
        return policy(c.endpoint, c.allowLanHttp).baseUrl.newBuilder().addPathSegment(if (receipt.itemId == null) "library" else "item")
            .addPathSegment(receipt.itemId ?: receipt.libraryId).build().toString()
    }
    suspend fun enqueueUpload(book: Book, target: AudiobookshelfLibrary, folderId: String, transfers: app.mybooks.downloads.DownloadCoordinator, deleteLocalAfterUpload: Boolean = false): String = withContext(Dispatchers.IO) {
        uploadEnqueueLock.withLock {
            check(canUpload(book)) { "Only complete portable local audio can be sent to a server." }
            check(uploadReceipt(book.id) == null || deleteLocalAfterUpload && uploadReceipt(book.id)?.status == "accepted") { "Check the server before sending this book again." }
            check(!deleteLocalAfterUpload || book.finished) { "Finish this book before moving its audio to the server." }
            val c = state.value.connection?.takeIf { it.connected } ?: error("Connect Audiobookshelf first.")
            val existing = state.value.uploadJobs.lastOrNull { it.book.id == book.id && it.connectionId == c.id && it.accountId == c.accountId }
            val active = existing?.let { saved -> transfers.jobs.value.lastOrNull { it.source == "abs-upload:${saved.id}" && it.state !in app.mybooks.downloads.TransferStates.terminal } }
            if (active != null) {
                check(existing != null && existing.libraryId == target.id && existing.folderId == folderId && existing.book.tracks == book.tracks) {
                    "An upload for another selection is active. Finish or cancel it before moving this book."
                }
                check(!deleteLocalAfterUpload || existing.deleteLocalAfterUpload) {
                    "An upload is already active. Finish it, then verify and remove this book's local audio."
                }
                transfers.resume(active.id)
                return@withLock active.id
            }
            val job = AudiobookshelfUploadJob(connectionId = c.id, accountId = c.accountId, libraryId = target.id, libraryName = target.name, folderId = folderId, book = book, deleteLocalAfterUpload = deleteLocalAfterUpload)
            update { it.copy(uploadJobs = it.uploadJobs + job) }
            transfers.enqueue(book.title, "abs-upload:${job.id}", app.mybooks.downloads.TransferKind.UPLOAD)
        }
    }
    suspend fun runUpload(reference: String, onProgress: (Int, Long, Long) -> Unit) {
        uploadLock.withLock {
            val job = state.value.uploadJobs.firstOrNull { "abs-upload:${it.id}" == reference } ?: error("This upload is no longer available.")
            val c = state.value.connection?.takeIf { it.connected && it.id == job.connectionId && it.accountId == job.accountId } ?: error("Reconnect the original server account before uploading.")
            check(uploadReceipt(job.book.id) == null || job.deleteLocalAfterUpload && uploadReceipt(job.book.id)?.status == "accepted") { "This upload may already be on the server. Open the server library to check." }
            val target = AudiobookshelfLibrary(job.libraryId, job.libraryName, "book", emptyList())
            try {
                if (uploadReceipt(job.book.id) == null) upload(job.book, target, job.folderId, onProgress)
                if (job.deleteLocalAfterUpload) verifyAndRemoveLocal(job)
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (uploadReceipt(job.book.id) == null) {
                    val blocked = failure.message?.contains("matching book already exists") == true
                    update { it.copy(uploads = it.uploads + AudiobookshelfUploadReceipt(c.id, c.accountId, job.libraryId, job.book.id, job.book.title, if (blocked) "blocked-duplicate" else "failed")) }
                }
                throw failure
            }
        }
    }
    suspend fun upload(book: Book, target: AudiobookshelfLibrary, folderId: String, onProgress: (Int, Long, Long) -> Unit = { _, _, _ -> }) = withContext(Dispatchers.IO) {
        val token = generation
        val remoteClient = client()
        check(state.value.uploads.none { it.bookId == book.id && it.connectionId == state.value.connection?.id && it.accountId == state.value.connection?.accountId && it.status in setOf("accepted", "uncertain", "blocked-duplicate") }) {
            "This book already has an accepted or uncertain upload. Check the server before sending again; retry is blocked to avoid replacing files."
        }
        check(canUpload(book)) { "Only complete portable local audio can be sent to a server." }
        val user = remoteClient.me()
        check(user.canUpload) { "This account does not have upload permission." }
        check(remoteClient.libraries().any { it.id == target.id && it.folders.any { f -> f.id == folderId } }) { "Choose an available server folder." }
        check(book.tracks.map { it.name.lowercase().trim() }.distinct().size == book.tracks.size) { "Audio filenames must be unique before uploading." }
        check(book.title.any { it.isLetterOrDigit() }) { "Choose a book title before uploading." }
        // ABS offers no conditional create. Reject even a possible indexed collision rather than replace it.
        check(remoteClient.items(target.id, 0, 1, book.title).total == 0) { "A possible matching book already exists on this server. Upload is blocked to protect its audio." }
        val files = book.tracks.map { track ->
            val uri = android.net.Uri.parse(track.uri)
            // Probe every file before sending any bytes; originals stay in place.
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { check(it.length != 0L) { "A local audio file is empty." } }
                ?: error("A local audio file cannot be opened. Restore folder access first.")
            AudiobookshelfUpload(track.name, when (track.name.substringAfterLast('.').lowercase()) {
                "mp3" -> "audio/mpeg"; "flac" -> "audio/flac"; "ogg", "opus" -> "audio/ogg"; "wav" -> "audio/wav"; else -> "audio/mp4"
            }, track.sizeBytes.takeIf { it > 0 } ?: -1) { context.contentResolver.openInputStream(uri) ?: error("Local file access was lost") }
        }
        check(token == generation) { "Connection changed" }
        val c = requireNotNull(state.value.connection)
        val receipt = AudiobookshelfUploadReceipt(c.id, c.accountId, target.id, book.id, book.title, "uncertain")
        update { it.copy(uploads = it.uploads.filterNot { r -> r.bookId == book.id && r.connectionId == c.id && r.accountId == c.accountId && r.libraryId == target.id } + receipt) }
        check(token == generation) { "Connection changed" }
        val itemId = remoteClient.upload(target.id, folderId, book.title, files, book.author, book.series, onProgress)
        update { it.copy(uploads = it.uploads.map { r -> if (r == receipt) r.copy(status = "accepted", itemId = itemId) else r }) }
        // Upload acceptance does not prove scanning or recording identity. Do not auto-link by title.
    }
    /** Accepted uploads are never resent. Only an explicit indexed item and a full byte comparison
     * authorize cleanup; scan delays, lost responses and permission failures keep the originals. */
    private suspend fun verifyAndRemoveLocal(job: AudiobookshelfUploadJob) {
        val receipt = uploadReceipt(job.book.id) ?: error("Upload confirmation is missing; local audio was kept.")
        fun notice(status: String, message: String) = update { state -> state.copy(uploads = state.uploads.map {
            if (it == receipt || it.bookId == receipt.bookId && it.connectionId == receipt.connectionId && it.accountId == receipt.accountId && it.libraryId == receipt.libraryId)
                it.copy(cleanupStatus = status, cleanupMessage = message) else it
        }) }
        try {
            check(receipt.libraryId == job.libraryId) { "Choose the original upload library before verifying its audio." }
            val token = generation
            val connection = state.value.connection ?: error("Reconnect the original server account.")
            val remote = client()
            fun scope() { check(token == generation && state.value.connection == connection) { "Server connection changed; local audio was kept." } }
            val current = library.dao.book(job.book.id) ?: error("Book was removed; local audio was kept.")
            check(current.finished && current.tracks == job.book.tracks) { "This book changed; local audio was kept." }
            val engine = app.mybooks.data.AudioFileDeletionEngine(context, library, replacementUris = current.tracks.mapIndexed { index, track -> track.uri to "abs://${current.id}/$index" }.toMap())
            val plan = engine.preview(setOf(current.id))
            check(plan.files.isNotEmpty()) { "No local audio is available to verify." }
            // Search only discovers candidates. A title hit never authorizes deletion. Bound the
            // scan and require one candidate whose entire recording is byte-identical.
            val candidates = receipt.itemId?.let { listOf(remote.item(it)) } ?: run {
                var found = emptyList<AudiobookshelfItem>()
                for (attempt in 0..3) {
                    val page = remote.items(job.libraryId, 0, 41, job.book.title)
                    check(page.total <= 40 && page.items.size <= 40) { "Too many possible server recordings; local audio was kept." }
                    found = page.items
                    if (found.isNotEmpty()) break
                    if (attempt < 3) kotlinx.coroutines.delay(2_000L)
                    scope()
                }
                found.map { remote.item(it.id) }
            }
            val matches = candidates.filter { candidate ->
                if (candidate.libraryId != job.libraryId || candidate.raw.text("folderId")?.let { it != job.folderId } == true || candidate.tracks.size != current.tracks.size) false
                else {
                    val ordered = candidate.tracks.sortedBy { it.index }
                    ordered.map { it.name } == current.tracks.map { it.name } && current.tracks.indices.all { index ->
                        val track = ordered[index]
                        val reference = track.contentUrl.ifBlank { track.ino?.let { "api/items/${candidate.id}/file/$it" } ?: error("Server audio is not ready; local audio was kept.") }
                        val localHash = context.contentResolver.openInputStream(android.net.Uri.parse(current.tracks[index].uri))?.use { digestAudio(it) }
                            ?: error("Local audio cannot be read; kept.")
                        val serverHash = remote.openMedia(reference).use { response ->
                            check(response.code == 200) { "Full server audio cannot be read; local audio was kept." }
                            (response.body ?: error("Server audio is empty")).byteStream().use { digestAudio(it) }
                        }
                        scope()
                        localHash.first > 0 && localHash == serverHash
                    }
                }
            }
            check(matches.size == 1) { "The server has not indexed one complete matching recording yet; local audio was kept. Recheck after scanning finishes." }
            val item = matches.single()
            val itemId = item.id
            check(item.libraryId == job.libraryId) { "Server recording identity changed; local audio was kept." }
            val tracks = item.tracks.sortedBy { it.index }
            check(tracks.size == current.tracks.size && tracks.map { it.name }.distinct().size == tracks.size) { "Server audio is incomplete; local audio was kept. Recheck after scanning finishes." }
            val confirmed = remote.item(itemId)
            check(confirmed.id == itemId && confirmed.libraryId == item.libraryId && mediaRevision(confirmed.tracks.sortedBy { it.index }) == mediaRevision(tracks)) { "Server audio changed during verification; local audio was kept." }
            scope()
            check(library.dao.book(current.id)?.tracks == current.tracks) { "Local audio changed; kept." }
            // Persist the playback identity before deleting any bytes. A crash can leave missing
            // local markers, but never loses the remote recording/progress association.
            val mapping = AudiobookshelfMapping(connection.id, connection.accountId, job.libraryId, itemId, current.id,
                mediaRevision(tracks), tracks.map { (it.durationSeconds * 1000).toLong() })
            update { it.copy(mappings = it.mappings.filterNot { m -> m.bookId == current.id } + mapping,
                uploads = it.uploads.map { r -> if (r.bookId == receipt.bookId && r.connectionId == receipt.connectionId && r.accountId == receipt.accountId && r.libraryId == receipt.libraryId)
                    r.copy(itemId = itemId, cleanupStatus = "verified", cleanupMessage = "Server audio verified; removing permitted local files.") else r }) }
            library.transaction {
                val fresh = library.dao.book(current.id) ?: error("Book was removed.")
                check(fresh.tracks == current.tracks && fresh.finished) { "Book changed; local audio was kept." }
                library.dao.save(fresh.copy(sourceId = SOURCE_ID,
                    sourceBookId = listOf(connection.id, connection.accountId, job.libraryId, itemId).joinToString(":"),
                    acquisitionUri = "audiobookshelf:${current.id}", acquisitionSourceId = SOURCE_ID, acquisitionKind = "HTTP_SET"))
            }
            scope()
            val result = engine.delete(plan)
            val removed = result.items.count { it.status == app.mybooks.data.AudioFileDeleteStatus.Deleted }
            val kept = result.items.size - removed
            notice(if (kept == 0) "removed" else if (removed > 0) "partial" else "kept", if (kept == 0) "Server audio verified. Local audio removed; listening history kept."
                else "Server audio verified. $removed local files removed; $kept kept because access, sharing or file identity could not be confirmed.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) {
            notice("kept", failure.message ?: "Verification could not finish; local audio was kept.")
            throw failure
        }
    }

    private suspend fun digestAudio(input: java.io.InputStream): Pair<Long, String> {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var size = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            size += count
        }
        return size to digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val SOURCE_ID = "audiobookshelf"
        const val PROGRESS_PERSIST_INTERVAL_MS = 20_000L
    }
}
