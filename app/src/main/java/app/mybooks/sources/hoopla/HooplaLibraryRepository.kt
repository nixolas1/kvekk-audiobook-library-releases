package app.mybooks.sources.hoopla

import android.content.Context
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.LibraryRepository
import app.mybooks.data.hasAudio
import app.mybooks.downloads.DownloadCoordinator
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.downloads.TransferFailure
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.playback.AudioChapter
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface HooplaPlaybackStore {
    suspend fun titleDetail(titleId: String): HooplaTitle
    suspend fun clearStreamTracksForBook(bookId: String)
    suspend fun attachStreamTrackIfMissing(bookId: String, titleId: String, title: String, durationMs: Long): Book
    fun cachedChapters(titleId: String): List<AudioChapter>?
}

/**
 * Coordinates Hoopla borrow state, metadata caching, app-private Widevine offline downloads,
 * and Room library records. Returning a loan or disconnecting removes offline audio packages
 * and stream tracks while keeping the saved book and listening history intact.
 */
internal class HooplaLibraryRepository internal constructor(
    private val library: LibraryRepository,
    private val account: HooplaAccount,
    private val metadataStore: HooplaMetadataStore,
    private val grantStore: HooplaGrantStore = HooplaGrantStore(),
    private val coordinator: (() -> DownloadCoordinator)? = null,
    private val offlineEngineProvider: () -> HooplaOfflineEngine? = { null },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : HooplaPlaybackStore {
    constructor(
        context: Context,
        library: LibraryRepository,
        account: HooplaAccount = HooplaAccount.get(context),
        metadataStore: HooplaMetadataStore = HooplaMetadataStore(context),
        grantStore: HooplaGrantStore = HooplaGrantStore(),
        coordinator: (() -> DownloadCoordinator)? = null,
        offlineEngineProvider: () -> HooplaOfflineEngine? = { null },
    ) : this(library, account, metadataStore, grantStore, coordinator, offlineEngineProvider)

    data class HooplaBorrowSnapshot(
        val signedIn: Boolean = false,
        val activePatronId: String? = null,
        val borrowed: List<HooplaBorrowedBook> = emptyList(),
        val remainingBorrows: HooplaRemainingBorrows? = null,
    )

    val libraryBooks get() = library.books
    private val emptyJobs = MutableStateFlow<List<TransferJob>>(emptyList())
    val downloadJobs: StateFlow<List<TransferJob>> get() = coordinator?.invoke()?.jobs ?: emptyJobs

    private val syncMutex = Mutex()
    private val mutationMutex = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cachedEpoch = -1L
    private var cachedAtMs = 0L

    private val _borrowState = MutableStateFlow(initialSnapshot())
    val borrowState: StateFlow<HooplaBorrowSnapshot> = _borrowState.asStateFlow()

    init {
        account.addInvalidationListener {
            grantStore.clear()
            cachedEpoch = -1L
            cachedAtMs = 0L
            _borrowState.value = initialSnapshot()
        }
    }

    private fun initialSnapshot(): HooplaBorrowSnapshot {
        val session = account.session() ?: return HooplaBorrowSnapshot(signedIn = false)
        val cached = metadataStore.read(session.token)
        return HooplaBorrowSnapshot(
            signedIn = true,
            activePatronId = session.activePatronId,
            borrowed = cached?.borrowed.orEmpty(),
            remainingBorrows = cached?.remainingBorrows,
        )
    }

    fun isSignedIn(): Boolean = account.isSignedIn()

    fun session(): HooplaAccountSession? = account.session()

    fun sessionGeneration(): Long = account.sessionGeneration()

    fun hasOfflineDownload(titleId: String): Boolean =
        offlineEngineProvider()?.hasReadyRecord(titleId) == true

    fun ownsOfflinePackage(idOrUri: String): Boolean =
        offlineEngineProvider()?.ownsOfflinePackage(idOrUri) == true

    suspend fun signIn(email: String, password: String): HooplaAccountSession {
        val session = account.signIn(email, password)
        _borrowState.value = HooplaBorrowSnapshot(signedIn = true, activePatronId = session.activePatronId)
        return session
    }

    suspend fun selectPatron(patronId: String): HooplaAccountSession {
        val session = account.selectPatron(patronId)
        grantStore.clear()
        offlineEngineProvider()?.clearFastAndLaunchCleanup()
        cleanupScope.launch { runCatching { clearAllOfflineTracksInRoom() } }
        cachedEpoch = -1L
        cachedAtMs = 0L
        _borrowState.value = HooplaBorrowSnapshot(signedIn = true, activePatronId = session.activePatronId)
        return session
    }

    fun disconnect() {
        grantStore.clear()
        cachedEpoch = -1L
        cachedAtMs = 0L
        offlineEngineProvider()?.clearFastAndLaunchCleanup()
        cleanupScope.launch { runCatching { clearAllHooplaTracksInRoom() } }
        account.disconnect()
        metadataStore.clear()
        _borrowState.value = HooplaBorrowSnapshot(signedIn = false)
    }

    suspend fun syncBorrowed(refresh: Boolean = false): HooplaBorrowSnapshot = syncMutex.withLock {
        val session = account.session()
        if (session == null) {
            cachedEpoch = -1L
            cachedAtMs = 0L
            metadataStore.clear()
            return@withLock HooplaBorrowSnapshot(signedIn = false).also { _borrowState.value = it }
        }
        val epoch = account.sessionGeneration()
        val now = nowMs()
        if (!refresh && cachedEpoch == epoch && now - cachedAtMs < BORROW_CACHE_TTL_MS &&
            _borrowState.value.signedIn && _borrowState.value.activePatronId == session.activePatronId
        ) {
            return@withLock _borrowState.value
        }
        if (!refresh) {
            val diskCache = metadataStore.read(session.token)
            if (diskCache != null && now - diskCache.updatedAtMs < BORROW_CACHE_TTL_MS) {
                cachedEpoch = epoch
                cachedAtMs = diskCache.updatedAtMs
                return@withLock HooplaBorrowSnapshot(
                    signedIn = true,
                    activePatronId = session.activePatronId,
                    borrowed = diskCache.borrowed,
                    remainingBorrows = diskCache.remainingBorrows,
                ).also { _borrowState.value = it }
            }
        }
        val response = account.currentlyBorrowed()
        check(epoch == account.sessionGeneration()) { "Hoopla account changed. Sync again." }
        val audiobooks = response.borrowed
        metadataStore.write(
            token = session.token,
            borrowed = audiobooks,
            remainingBorrows = response.remainingBorrows,
            updatedAtMs = nowMs(),
        )
        reconcileExpiredTracks(audiobooks.mapTo(mutableSetOf()) { it.id })
        cachedEpoch = epoch
        cachedAtMs = nowMs()
        HooplaBorrowSnapshot(
            signedIn = true,
            activePatronId = session.activePatronId,
            borrowed = audiobooks,
            remainingBorrows = response.remainingBorrows,
        ).also { _borrowState.value = it }
    }

    suspend fun borrowedOverlayMap(): Map<String, HooplaBorrowedBook> {
        if (!account.isSignedIn()) return emptyMap()
        return try {
            syncBorrowed(refresh = false).borrowed.associateBy { it.id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val token = account.session()?.token ?: return emptyMap()
            metadataStore.read(token)?.borrowed?.associateBy { it.id }.orEmpty()
        }
    }

    override suspend fun titleDetail(titleId: String): HooplaTitle {
        val cleanId = titleId.trim()
        require(HooplaIds.isValidTitleId(cleanId)) { "Invalid Hoopla title identifier." }
        val session = account.session() ?: throw SourceException.AuthRequired(401)
        val detail = account.titleDetail(cleanId)
        if (detail.chapters.isNotEmpty()) {
            metadataStore.mergeChapters(session.token, cleanId, detail.chapters)
        }
        if (detail.circulation == null) {
            offlineEngineProvider()?.removeByTitle(cleanId)
            clearHooplaTracksForTitle(cleanId)
        }
        return detail
    }

    override fun cachedChapters(titleId: String): List<AudioChapter>? {
        offlineEngineProvider()?.cachedChapters(titleId)?.takeIf { it.isNotEmpty() }?.let { return it }
        val session = account.session() ?: return null
        val chapters = metadataStore.chapters(session.token, titleId) ?: return null
        if (chapters.isEmpty()) return null
        val ordered = chapters.sortedWith(compareBy<HooplaChapter> { it.ordinal }.thenBy { it.startSeconds })
        return ordered.mapIndexed { index, ch ->
            val nextStart = ordered.getOrNull(index + 1)?.let { Math.round(it.startSeconds * 1000.0).coerceAtLeast(0L) }
            ch.toAudioChapter(index, nextStart)
        }
    }

    suspend fun importCatalog(book: CatalogBook): Book {
        require(book.sourceId == HooplaSource.ID && HooplaIds.isValidTitleId(book.id)) {
            "Choose a Hoopla audiobook."
        }
        val borrowed = findBorrowedBook(book.id)
        val durationMs = maxOf(book.durationMs, (borrowed?.durationSeconds ?: 0L) * 1000L)
        val id = library.add(
            Book(
                title = book.title,
                author = book.author,
                description = book.description,
                coverUrl = book.coverUrl,
                sourceId = HooplaSource.ID,
                sourceBookId = book.id,
                series = book.series,
                durationMs = durationMs,
                releaseDate = book.releaseDate,
                narrator = book.narrator,
            ),
        )
        return library.transaction {
            val saved = requireNotNull(library.dao.book(id)) { "Saved book could not be found." }
            val hasExistingOffline = saved.tracks.any { it.uri == HooplaPlayback.offlineUri(book.id) } &&
                hasOfflineDownload(book.id)
            val hooplaTracksOnly = saved.tracks.isEmpty() || saved.tracks.all { isHooplaTrackUri(it.uri) }
            if (!hooplaTracksOnly && saved.hasAudio) {
                return@transaction saved
            }
            val canBindSource = saved.sourceId == null || saved.sourceId == HooplaSource.ID
            val nextTracks = when {
                hasExistingOffline -> saved.tracks
                borrowed != null -> listOf(streamTrackFor(book.id, book.title, maxOf(durationMs, saved.durationMs)))
                else -> saved.tracks.filterNot { it.uri.startsWith(HooplaPlayback.OFFLINE_PREFIX) }
            }
            val updated = saved.copy(
                sourceId = if (canBindSource || borrowed != null) HooplaSource.ID else saved.sourceId,
                sourceBookId = if (canBindSource || borrowed != null) book.id else saved.sourceBookId,
                acquisitionSourceId = if (borrowed != null || hasExistingOffline) HooplaSource.ID else saved.acquisitionSourceId,
                coverUrl = saved.coverUrl ?: book.coverUrl,
                description = saved.description.ifBlank { book.description },
                series = saved.series ?: book.series,
                narrator = saved.narrator ?: book.narrator,
                releaseDate = saved.releaseDate ?: book.releaseDate,
                durationMs = maxOf(saved.durationMs, durationMs),
                tracks = nextTracks,
            )
            if (updated != saved) {
                library.dao.save(updated)
            }
            requireNotNull(library.dao.book(id))
        }
    }

    suspend fun borrowAndPrepare(offer: CatalogBook, target: Book? = null): Book = mutationMutex.withLock {
        require(offer.sourceId == HooplaSource.ID && HooplaIds.isValidTitleId(offer.id)) {
            "Choose a Hoopla audiobook."
        }
        val session = account.session() ?: throw SourceException.AuthRequired(401)
        val epoch = account.sessionGeneration()
        val alreadyBorrowed = runCatching { syncBorrowed(refresh = false).borrowed.any { it.id == offer.id } }
            .getOrDefault(false)
        if (!alreadyBorrowed) {
            account.borrowTitle(offer.id)
        }
        check(epoch == account.sessionGeneration()) { "Hoopla account changed. Try again." }
        val detail = runCatching { titleDetail(offer.id) }.getOrNull()
        val snapshot = syncBorrowed(refresh = true)
        val borrowed = snapshot.borrowed.firstOrNull { it.id == offer.id } ?: detail?.toBorrowedBook()
        check(borrowed != null) {
            "Hoopla did not confirm this borrow. Check your remaining borrows or open Hoopla."
        }
        if (detail != null && detail.chapters.isNotEmpty()) {
            metadataStore.mergeChapters(session.token, offer.id, detail.chapters)
        }
        val enrichedOffer = detail?.toCatalogBook(authenticated = true) ?: offer.copy(
            availabilityLabel = borrowed.circulation.availabilityLabel(),
            durationMs = maxOf(offer.durationMs, borrowed.durationSeconds * 1000L),
        )
        if (target == null) {
            return@withLock importCatalog(enrichedOffer)
        }
        library.transaction {
            val current = requireNotNull(library.dao.book(target.id)) { "This saved book was removed." }
            val canReplaceTracks = !current.hasAudio || current.tracks.all { isHooplaTrackUri(it.uri) }
            check(canReplaceTracks) { "This saved book already has audio." }
            library.dao.protectRatingRecord(current.id)
            val resolvedDuration = maxOf(current.durationMs, enrichedOffer.durationMs, borrowed.durationSeconds * 1000L)
            val hasExistingOffline = current.tracks.any { it.uri == HooplaPlayback.offlineUri(offer.id) } &&
                hasOfflineDownload(offer.id)
            val nextTracks = if (hasExistingOffline) current.tracks else listOf(
                streamTrackFor(offer.id, current.title.ifBlank { enrichedOffer.title }, resolvedDuration),
            )
            val updated = current.copy(
                sourceId = HooplaSource.ID,
                sourceBookId = offer.id,
                acquisitionSourceId = HooplaSource.ID,
                coverUrl = current.coverUrl ?: enrichedOffer.coverUrl,
                description = current.description.ifBlank { enrichedOffer.description },
                series = current.series ?: enrichedOffer.series,
                narrator = current.narrator ?: enrichedOffer.narrator,
                releaseDate = current.releaseDate ?: enrichedOffer.releaseDate,
                durationMs = resolvedDuration,
                tracks = nextTracks,
            )
            library.dao.save(updated)
            requireNotNull(library.dao.book(current.id))
        }
    }

    suspend fun acquireOffline(offer: CatalogBook, target: Book? = null): String {
        require(offer.sourceId == HooplaSource.ID && HooplaIds.isValidTitleId(offer.id)) {
            "Choose a Hoopla audiobook."
        }
        account.session() ?: throw SourceException.AuthRequired(401)
        val transfers = requireNotNull(coordinator?.invoke()) {
            "Offline downloads are unavailable right now."
        }
        val book = borrowAndPrepare(offer, target)
        return enqueueOffline(book, transfers)
    }

    suspend fun enqueueOffline(book: Book, transfers: DownloadCoordinator): String {
        require(book.sourceId == HooplaSource.ID) { "Choose a Hoopla audiobook." }
        val titleId = book.sourceBookId?.takeIf { HooplaIds.isValidTitleId(it) }
            ?: throw IllegalStateException("This Hoopla book has no title identifier.")
        account.session() ?: throw SourceException.AuthRequired(401)

        val existingJobs = transfers.jobs.value.filter { job ->
            job.kind == TransferKind.OFFLINE_DRM &&
                job.source.startsWith("${HooplaSource.ID}:${book.id}~") &&
                job.state !in TransferStates.terminal
        }
        existingJobs.firstOrNull { it.state in TransferStates.active || it.state == TransferStates.QUEUED }?.let {
            throw IllegalStateException("This Hoopla audiobook already has an active offline download.")
        }
        existingJobs.firstOrNull { it.state == TransferStates.PAUSED || it.state == TransferStates.NEEDS_STORAGE }?.let { paused ->
            transfers.resume(paused.id)
            return paused.id
        }

        val payload = HooplaOfflineReference.encode(book.id, titleId)
        val locator = "${HooplaSource.ID}:$payload"
        library.transaction {
            val current = requireNotNull(library.dao.book(book.id)) { "This saved book was removed." }
            val hooplaTracksOnly = !current.hasAudio || current.tracks.all { isHooplaTrackUri(it.uri) }
            check(hooplaTracksOnly) { "This saved book already has audio." }
            check(!hasOfflineDownload(titleId) || current.tracks.none { it.uri == HooplaPlayback.offlineUri(titleId) }) {
                "This Hoopla audiobook is already downloaded offline."
            }
            library.dao.save(current.copy(acquisitionUri = locator, acquisitionKind = TransferKind.OFFLINE_DRM.name))
        }
        return transfers.enqueue(book.title, locator, TransferKind.OFFLINE_DRM, HooplaSource.ID)
    }

    suspend fun downloadOffline(
        jobId: String,
        payload: String,
        title: String,
        onStatus: (String, String?) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): DownloadedAudio {
        val engine = offlineEngineProvider()
            ?: throw TransferFailure("Hoopla offline downloads are unavailable.")
        return engine.download(jobId, payload, title, onStatus, onProgress)
    }

    suspend fun attachOffline(payload: String, asset: DownloadedAudio, jobId: String) {
        val (bookId, titleId) = HooplaOfflineReference.decode(payload)
        require(asset.uri == HooplaPlayback.offlineUri(titleId)) {
            "Hoopla offline asset does not match title $titleId."
        }
        library.transaction {
            val current = requireNotNull(library.dao.book(bookId)) { "This saved book was removed." }
            val canReplace = !current.hasAudio || current.tracks.all { isHooplaTrackUri(it.uri) }
            check(canReplace) { "This saved book already has audio." }
            library.dao.protectRatingRecord(current.id)
            val durationMs = asset.durationMs.takeIf { it > 0L } ?: current.durationMs
            val sizeBytes = asset.sizeBytes.takeIf { it > 0L } ?: current.sizeBytes
            val offlineTrack = AudioTrack(
                uri = asset.uri,
                name = asset.name.ifBlank { current.title },
                durationMs = durationMs,
                managed = true,
                offlinePackage = true,
                sizeBytes = asset.sizeBytes,
            )
            library.dao.save(
                current.copy(
                    sourceId = HooplaSource.ID,
                    sourceBookId = titleId,
                    acquisitionId = jobId,
                    acquisitionUri = "${HooplaSource.ID}:$payload",
                    acquisitionKind = TransferKind.OFFLINE_DRM.name,
                    acquisitionSourceId = HooplaSource.ID,
                    tracks = listOf(offlineTrack),
                    durationMs = durationMs,
                    sizeBytes = sizeBytes,
                ),
            )
        }
    }

    suspend fun removeOffline(idOrUri: String) {
        val removedTitleId = offlineEngineProvider()?.removeByIdOrUri(idOrUri) ?: return
        clearOfflineTracksForTitle(removedTitleId)
    }

    suspend fun renew(titleId: String): HooplaBorrowedBook? = mutationMutex.withLock {
        val cleanId = titleId.trim()
        require(HooplaIds.isValidTitleId(cleanId)) { "Invalid Hoopla title identifier." }
        account.session() ?: throw SourceException.AuthRequired(401)
        account.renewTitle(cleanId)
        val snapshot = syncBorrowed(refresh = true)
        snapshot.borrowed.firstOrNull { it.id == cleanId }
    }

    suspend fun returnTitle(titleId: String): Unit = mutationMutex.withLock {
        val cleanId = titleId.trim()
        require(HooplaIds.isValidTitleId(cleanId)) { "Invalid Hoopla title identifier." }
        account.session() ?: throw SourceException.AuthRequired(401)
        account.returnTitle(cleanId)
        grantStore.invalidate(cleanId)
        offlineEngineProvider()?.removeByTitle(cleanId)
        clearHooplaTracksForTitle(cleanId)
        val currentState = _borrowState.value
        _borrowState.value = currentState.copy(borrowed = currentState.borrowed.filterNot { it.id == cleanId })
        runCatching { syncBorrowed(refresh = true) }
    }

    suspend fun clearHooplaTracksForTitle(titleId: String) {
        val streamUri = HooplaPlayback.streamUri(titleId)
        val offlineUri = HooplaPlayback.offlineUri(titleId)
        library.transaction {
            library.dao.allBooks().forEach { book ->
                val isMatch = (book.sourceId == HooplaSource.ID && book.sourceBookId == titleId) ||
                    book.tracks.any { it.uri == streamUri || it.uri == offlineUri }
                if (!isMatch) return@forEach
                val survivors = book.tracks.filterNot { isHooplaTrackUri(it.uri) }
                if (survivors.size != book.tracks.size) {
                    library.dao.updateTracks(book.id, survivors)
                }
            }
        }
    }

    suspend fun clearOfflineTracksForTitle(titleId: String) {
        val offlineUri = HooplaPlayback.offlineUri(titleId)
        library.transaction {
            library.dao.allBooks().forEach { book ->
                val isMatch = (book.sourceId == HooplaSource.ID && book.sourceBookId == titleId) ||
                    book.tracks.any { it.uri == offlineUri }
                if (!isMatch) return@forEach
                val survivors = book.tracks.filterNot { it.uri.startsWith(HooplaPlayback.OFFLINE_PREFIX) }
                if (survivors.size != book.tracks.size) {
                    library.dao.updateTracks(book.id, survivors)
                }
            }
        }
    }

    override suspend fun clearStreamTracksForBook(bookId: String) {
        library.transaction {
            val book = library.dao.book(bookId) ?: return@transaction
            val survivors = book.tracks.filterNot { isHooplaTrackUri(it.uri) }
            if (survivors.size != book.tracks.size) {
                library.dao.updateTracks(book.id, survivors)
            }
        }
    }

    override suspend fun attachStreamTrackIfMissing(bookId: String, titleId: String, title: String, durationMs: Long): Book {
        return library.transaction {
            val current = requireNotNull(library.dao.book(bookId)) { "This saved book was removed." }
            if (current.tracks.any { it.uri == HooplaPlayback.offlineUri(titleId) } && hasOfflineDownload(titleId)) {
                return@transaction current
            }
            val expectedUri = HooplaPlayback.streamUri(titleId)
            val existingStream = current.tracks.firstOrNull { it.uri == expectedUri }
            if (existingStream != null && (durationMs <= 0L || existingStream.durationMs >= durationMs)) {
                return@transaction current
            }
            if (current.hasAudio && current.tracks.none { isHooplaTrackUri(it.uri) }) {
                return@transaction current
            }
            val nextTrack = streamTrackFor(titleId, title.ifBlank { current.title }, maxOf(durationMs, current.durationMs))
            library.dao.updateTracks(current.id, listOf(nextTrack))
            requireNotNull(library.dao.book(current.id))
        }
    }

    private suspend fun findBorrowedBook(titleId: String): HooplaBorrowedBook? {
        _borrowState.value.borrowed.firstOrNull { it.id == titleId }?.let { return it }
        if (!account.isSignedIn()) return null
        return runCatching { syncBorrowed(refresh = false).borrowed.firstOrNull { it.id == titleId } }.getOrNull()
    }

    private suspend fun reconcileExpiredTracks(activeBorrowedIds: Set<String>) {
        val expiredTitleIds = mutableSetOf<String>()
        library.transaction {
            library.dao.allBooks().forEach { book ->
                if (book.sourceId != HooplaSource.ID) return@forEach
                val hooplaTracks = book.tracks.filter { isHooplaTrackUri(it.uri) }
                if (hooplaTracks.isEmpty()) return@forEach
                val stillActive = hooplaTracks.any { track ->
                    val id = HooplaPlayback.titleIdFromOfflineUri(track.uri)
                        ?: HooplaPlayback.titleIdFromStreamUri(track.uri)
                        ?: book.sourceBookId
                    id != null && id in activeBorrowedIds
                }
                if (!stillActive) {
                    hooplaTracks.mapNotNullTo(expiredTitleIds) {
                        HooplaPlayback.titleIdFromOfflineUri(it.uri) ?: HooplaPlayback.titleIdFromStreamUri(it.uri)
                    }
                    book.sourceBookId?.takeIf { HooplaIds.isValidTitleId(it) }?.let { expiredTitleIds += it }
                    val survivors = book.tracks.filterNot { isHooplaTrackUri(it.uri) }
                    library.dao.updateTracks(book.id, survivors)
                }
            }
        }
        val engine = offlineEngineProvider() ?: return
        expiredTitleIds.forEach { titleId ->
            engine.removeByTitle(titleId)
        }
    }

    private suspend fun clearAllOfflineTracksInRoom() {
        library.transaction {
            library.dao.allBooks().forEach { book ->
                if (book.sourceId != HooplaSource.ID && book.tracks.none { it.uri.startsWith(HooplaPlayback.OFFLINE_PREFIX) }) {
                    return@forEach
                }
                val survivors = book.tracks.filterNot { it.uri.startsWith(HooplaPlayback.OFFLINE_PREFIX) }
                if (survivors.size != book.tracks.size) {
                    library.dao.updateTracks(book.id, survivors)
                }
            }
        }
    }

    private suspend fun clearAllHooplaTracksInRoom() {
        library.transaction {
            library.dao.allBooks().forEach { book ->
                if (book.sourceId != HooplaSource.ID && book.tracks.none { isHooplaTrackUri(it.uri) }) {
                    return@forEach
                }
                val survivors = book.tracks.filterNot { isHooplaTrackUri(it.uri) }
                if (survivors.size != book.tracks.size) {
                    library.dao.updateTracks(book.id, survivors)
                }
            }
        }
    }

    private fun isHooplaTrackUri(uri: String): Boolean =
        uri.startsWith(HooplaPlayback.STREAM_PREFIX) || uri.startsWith(HooplaPlayback.OFFLINE_PREFIX)

    private fun streamTrackFor(titleId: String, title: String, durationMs: Long) = AudioTrack(
        uri = HooplaPlayback.streamUri(titleId),
        name = title,
        durationMs = durationMs.coerceAtLeast(0L),
        managed = false,
        offlinePackage = false,
    )

    companion object {
        private const val BORROW_CACHE_TTL_MS = 120_000L
    }
}
