package app.mybooks.playback

import app.mybooks.data.hasAudio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

 data class PlaybackState(val bookId: String? = null, val title: String = "", val trackName: String = "", val playing: Boolean = false,
    val positionMs: Long = 0, val durationMs: Long = 0, val speed: Float = 1f, val error: String? = null, val trackIndex: Int = -1,
    val chapters: List<AudioChapter> = emptyList(), val chapterNumbering: ChapterNumbering = ChapterNumbering(), val chaptersLoading: Boolean = false, val currentChapterIndex: Int = -1, val seekable: Boolean = false, val loading: Boolean = false, val ended: Boolean = false)

/** A completed or removed last listen must not resurrect an older book. */
internal fun lastListenToRestore(books: List<Book>): Book? = books.filter { it.lastPlayedAt > 0 }
    .maxWithOrNull(compareBy<Book> { it.lastPlayedAt }.thenBy { it.id })
    ?.takeIf { !it.finished && it.hasAudio && !blocksManagedLibbyPlayback(it) }

class PlaybackConnection(context: Context, private val chapterRepository: ChapterRepository = ChapterRepository.get(context), initialUiActive: Boolean = true) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val future by lazy { MediaController.Builder(context, SessionToken(context, ComponentName(context, AudioService::class.java)))
        .setListener(object : MediaController.Listener {
            override fun onCustomCommand(controller: MediaController, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                if (command.customAction == LocalAudioOutputCommands.NAME) mutableLocalOutputs.value = LocalAudioOutputCommands.decode(args)
                if (command.customAction == AudioReadinessCommands.NAME) acceptAudioOutput(args)
                if (command.customAction == ProtectedOfflinePlayback.NOTICE) {
                    val generation = args.takeIf { it.containsKey(ProtectedOfflinePlayback.START_GENERATION) }?.getLong(ProtectedOfflinePlayback.START_GENERATION)
                    if (startTracker.fail(args.getString(ProtectedOfflinePlayback.BOOK_ID), generation)) {
                        pendingBook = null
                        cancelOutputRequest()
                        controller.pause()
                        mutable.value = mutable.value.copy(loading = false, error = args.getString(ProtectedOfflinePlayback.MESSAGE))
                    }
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            override fun onDisconnected(controller: MediaController) {
                connectionUnavailable = true; cancelOutputRequest(); startTracker.clear(); pendingBook = null
                mutable.value = mutable.value.copy(loading = false, playing = false, error = "The audio player disconnected. Reopen the app to retry.")
            }
        }).buildAsync() }
    private var outputLocalActive = false
    private var outputEpoch = -1L
    private var outputRequest: String? = null
    private var outputPending = false
    private var outputHandoff = false
    private var outputPosition: Long? = null
    private var outputSampleTime = 0L
    private var outputQuerying = false
    private fun beginOutputRequest(anchor: Long) {
        outputLocalActive = true
        outputRequest = java.util.UUID.randomUUID().toString()
        outputPending = true; outputHandoff = true; outputPosition = anchor; outputSampleTime = android.os.SystemClock.elapsedRealtime()
    }
    private fun cancelOutputRequest() {
        outputLocalActive = false
        // A fresh tombstone rejects any queued result from the cancelled attempt.
        outputRequest = java.util.UUID.randomUUID().toString()
        outputPending = false; outputHandoff = false; outputPosition = null; outputQuerying = false
    }
    private fun adoptExternalOutput() {
        outputRequest = null; outputLocalActive = false; outputQuerying = false
        outputPending = true; outputHandoff = true; outputPosition = mutable.value.positionMs
    }
    private fun queryAudioOutput(arm: Boolean = false) {
        val c = controller ?: return
        val book = mutable.value.bookId ?: return
        if (c.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) { outputPending = false; outputHandoff = false; return }
        if (outputQuerying && !arm) return
        val request = outputRequest
        outputQuerying = true
        val args = Bundle().apply {
            putBoolean(AudioReadinessCommands.ARM, arm)
            putString(AudioReadinessCommands.BOOK, book)
            putString(AudioReadinessCommands.REQUEST, request)
            putLong(AudioReadinessCommands.POSITION, outputPosition ?: mutable.value.positionMs)
        }
        val result = c.sendCustomCommand(AudioReadinessCommands.command, args)
        result.addListener({
            if (request != outputRequest) return@addListener
            outputQuerying = false
            val response = runCatching { result.get() }.getOrNull()
            if (response?.resultCode == SessionResult.RESULT_SUCCESS) {
                if (outputRequest == null && c.playWhenReady) outputRequest = response.extras.getString(AudioReadinessCommands.REQUEST)
                acceptAudioOutput(response.extras)
            } else if (outputPending) {
                cancelOutputRequest(); startTracker.cancel(); c.pause()
                mutable.value = mutable.value.copy(loading = false, error = "Cannot confirm audio output. Tap Play to retry.")
            }
        }, ContextCompat.getMainExecutor(appContext))
    }
    private fun acceptAudioOutput(args: Bundle) {
        // Sink callbacks can arrive after the terminal player event. They must not restore
        // startup UI or its anchored position after natural completion.
        if (controller?.playbackState == Player.STATE_ENDED || controller?.playerError != null) {
            cancelOutputRequest()
            refresh()
            return
        }
        val epoch = args.getLong(AudioReadinessCommands.EPOCH, -1L)
        if (epoch < outputEpoch) return
        if (args.getString(AudioReadinessCommands.BOOK) != mutable.value.bookId ||
            args.getString(AudioReadinessCommands.REQUEST) != outputRequest) return
        if (!args.getBoolean(AudioReadinessCommands.ENABLED)) {
            outputPending = false; outputHandoff = false; outputPosition = null; return
        }
        outputEpoch = epoch
        outputPending = args.getBoolean(AudioReadinessCommands.PENDING)
        outputHandoff = true
        outputPosition = args.getLong(AudioReadinessCommands.POSITION)
        outputSampleTime = args.getLong(AudioReadinessCommands.SAMPLED_AT)
        if (!outputPending) startTracker.cancel()
        mutable.value = mutable.value.copy(loading = outputPending, playing = !outputPending && controller?.playWhenReady == true,
            positionMs = outputPosition ?: mutable.value.positionMs)
        updatePositionPolling()
    }
    private val startTracker = PlaybackStartTracker()
    private var connectionUnavailable = false
    private var controller: MediaController? = null
    private var uiActive = initialUiActive
    private var positionTicker: Job? = null
    private var pendingBook: Book? = null
    private var knownBook: Book? = null
    private val numberingStore = ChapterNumberingStore(appContext.getSharedPreferences("chapter-numbering", android.content.Context.MODE_PRIVATE))
    private val numberingProjection = ChapterNumberingProjection()
    private var numberingBookId: String? = null
    private var numberingConfig = ChapterNumbering()

    fun setChapterNumbering(value: ChapterNumbering) {
        val id = state.value.bookId ?: return
        numberingBookId = id
        numberingConfig = value.bounded(state.value.chapters.size)
        numberingStore.write(id, numberingConfig)
        refresh()
    }

    private var userSelectedPlayback = false
    // Chapter loading: [chapterBookId]/[chapterItemCount] identify what the loader (or [loadedChapters]) belongs to.
    private var chapterJob: Job? = null
    private var chapterBookId: String? = null
    private var chapterItemCount = 0
    private var chapterGeneration = 0
    private var loadedChapters: List<AudioChapter> = emptyList()
    private var filled: Triple<List<AudioChapter>, Int, Long>? = null
    private var filledResult: List<AudioChapter> = emptyList()
    private val mutableLocalOutputs = MutableStateFlow(LocalAudioOutputState())
    internal val localOutputs = mutableLocalOutputs.asStateFlow()
    internal fun refreshLocalOutputs(select: Int? = null, onResult: (Boolean) -> Unit = {}) {
        val c = controller ?: run { onResult(false); return }
        val result = c.sendCustomCommand(LocalAudioOutputCommands.command, Bundle().apply { select?.let { putInt("select", it) } })
        result.addListener({
            val response = runCatching { result.get() }.getOrNull()
            if (response != null) mutableLocalOutputs.value = LocalAudioOutputCommands.decode(response.extras)
            onResult(response?.resultCode == SessionResult.RESULT_SUCCESS)
        }, ContextCompat.getMainExecutor(appContext))
    }
    private val mutable = MutableStateFlow(PlaybackState())
    val state = mutable.asStateFlow()
    /** [state] with the ticking position zeroed: it only changes on real transitions, so screens can collect it without recomposing twice a second. */
    val stable = state.map { it.copy(positionMs = 0) }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, PlaybackState())
    /** Position of the current file; collect it in the smallest composable that shows progress. */
    val position = state.map { it.positionMs }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, 0L)
    private val startupReady = MutableStateFlow(false)
    /** Resolves even when there is no resumable book, so navigation can avoid flashing Library. */
    val startupRestorationComplete = startupReady.asStateFlow()
    private val restored = MutableStateFlow<String?>(null)
    /** Set once when a book that is not finished is loaded in the controller at startup (restored paused, or already held by the service). */
    val restoredBookId = restored.asStateFlow()
    private val history = ListeningHistory.get(appContext)
    val completedBookId = history.completedBookId
    fun acknowledgeCompletion(bookId: String) = history.acknowledgeCompletion(bookId)
    init {
        future.addListener({
            try {
                controller = future.get().also { c -> c.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) { refresh() }
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (!playWhenReady) { cancelOutputRequest(); startTracker.paused(controller?.currentMediaItem?.mediaId?.substringBefore('/')) }
                        else if (!outputLocalActive) adoptExternalOutput()
                        refresh()
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        val id = controller?.currentMediaItem?.mediaId?.substringBefore('/')
                        if (startTracker.pending?.bookId?.let { it != id } == true) return
                        cancelOutputRequest(); startTracker.cancel()
                        mutable.value = mutable.value.copy(loading = false, error = if (controller?.currentMediaItem?.let(ProtectedOfflinePlayback::originalUri)?.startsWith("audible-offline:") == true) "Cannot play this protected audio. Open Player settings to renew offline access." else "Cannot play this audio. Check that the file is available and folder access is enabled.") }
                }) }
                pendingBook?.let { pendingBook = null; startPlayback(it) }
                if (controller?.playWhenReady == true && !outputLocalActive) adoptExternalOutput()
                restoreLastListen()
                refresh()
            } catch (_: Exception) { connectionUnavailable = true; cancelOutputRequest(); startTracker.clear(); pendingBook = null; mutable.value = mutable.value.copy(loading = false, error = "The audio player could not connect. Reopen the app to retry."); startupReady.value = true }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun restoreLastListen() {
        val c = controller ?: return
        if (userSelectedPlayback) { startupReady.value = true; return }
        val existingItem = c.currentMediaItem?.mediaId
        if (c.playWhenReady) { existingItem?.let { restored.value = it.substringBefore('/') }; startupReady.value = true; return }
        scope.launch {
            try {
                val library = (appContext as? AudiobookApp)?.library ?: return@launch
                val book = withContext(Dispatchers.IO) {
                    if (existingItem == null) lastListenToRestore(library.dao.allBooks())
                    else library.dao.book(existingItem.substringBefore('/'))
                }
                // A tap or another controller may have selected something while Room was loading.
                if (userSelectedPlayback || c.playWhenReady || c.currentMediaItem?.mediaId != existingItem) return@launch
                if (existingItem != null) {
                    if (book == null || book.finished || !book.hasAudio || c.playbackState == Player.STATE_ENDED) {
                        c.stop(); c.clearMediaItems(); refresh()
                    } else restored.value = book.id
                    return@launch
                }
                if (book != null) {
                    knownBook = book
                    // Leave Media3 idle: no autoplay, audio preparation, or progress writes on launch.
                    setBook(c, book)
                    refresh()
                    restored.value = book.id
                }
            } finally { startupReady.value = true }
        }
    }

    private fun setBook(c: MediaController, book: Book) {
        val items = book.tracks.indices.map { index ->
            libraryMediaItem(book, index, Bundle().apply {
                startTracker.selected?.takeIf { it.bookId == book.id }?.let { putLong(ProtectedOfflinePlayback.START_GENERATION, it.generation) }
            })
        }
        mutable.value = mutable.value.copy(error = null)
        c.setMediaItems(items, book.trackIndex.coerceIn(items.indices), book.positionMs)
    }

    private fun resume(c: MediaController) {
        queryAudioOutput(arm = true)
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }
    /** Chapters with the current file's unknown last end completed from the player's duration. */
    private fun chaptersFor(p: Player): List<AudioChapter> {
        if (loadedChapters.isEmpty()) return loadedChapters
        val duration = p.duration.takeIf { it > 0 } ?: 0L
        val key = Triple(loadedChapters, p.currentMediaItemIndex, duration)
        if (filled != key) { filled = key; filledResult = ChapterNavigation.withKnownEnd(loadedChapters, p.currentMediaItemIndex, duration) }
        return filledResult
    }

    /** (Re)starts the chapter load when the playing book or its playlist changed; also covers a service that outlived the process. */
    private fun syncChapters(p: Player, bookId: String?) {
        if (bookId == chapterBookId && p.mediaItemCount == chapterItemCount) return
        chapterJob?.cancel()
        val generation = ++chapterGeneration
        chapterBookId = bookId; chapterItemCount = p.mediaItemCount
        loadedChapters = emptyList(); filled = null
        if (bookId == null || p.mediaItemCount == 0) { chapterJob = null; return }
        val items = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }
        val hint = knownBook?.takeIf { it.id == bookId }
        val job = scope.launch {
            val book = hint ?: withContext(Dispatchers.IO) { runCatching { (appContext as? AudiobookApp)?.library?.dao?.book(bookId) }.getOrNull() }
            val tracks = items.mapIndexed { index, item ->
                // MediaSession may omit localConfiguration from items sent to a fresh controller.
                val saved = book?.tracks?.getOrNull(index)
                val uri = ProtectedOfflinePlayback.originalUri(item) ?: saved?.uri.orEmpty()
                val stored = saved?.takeIf { it.uri == uri }
                ChapterTrack(index, uri, item.mediaMetadata.subtitle?.toString() ?: stored?.name.orEmpty(), stored?.durationMs ?: 0, stored?.sizeBytes ?: 0, stored?.offlinePackage ?: false, stored?.chapters.orEmpty())
            }
            val result = try {
                val remote = if (book != null) {
                    try { (appContext as AudiobookApp).nativeSources.playback(book)?.chapters(book).orEmpty() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                } else emptyList()
                remote.ifEmpty { chapterRepository.load(book?.acquisitionId, tracks) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            // Superseded loads were cancelled, but a result delivered just before cancel must still not win.
            if (generation == chapterGeneration) { loadedChapters = result; filled = null }
        }
        chapterJob = job
        job.invokeOnCompletion { cause -> if (cause == null) refresh() }
    }

    /** UI polling has no role in service playback, persistence, or notification controls. */
    fun setUiActive(active: Boolean) {
        uiActive = active
        if (active) refresh() else updatePositionPolling()
    }

    private fun updatePositionPolling() {
        if (!uiActive || (controller?.isPlaying != true && controller?.playWhenReady != true)) {
            positionTicker?.cancel()
            positionTicker = null
        } else if (positionTicker?.isActive != true) {
            positionTicker = scope.launch {
                while (isActive) {
                    delay(if (outputPending || outputHandoff) 100 else 500)
                    refresh()
                }
            }
        }
    }

    private fun refresh() {
        val p = controller ?: return
        val bookId = p.currentMediaItem?.mediaId?.substringBefore('/')
        // A controller can still report the old timeline while the new protected item is resolving.
        if (bookId != mutable.value.bookId && knownBook?.id == mutable.value.bookId &&
            (startTracker.pending != null || mutable.value.error != null)) return
        val startLoading = startTracker.loading(bookId, p.isPlaying, p.playWhenReady, p.playbackState, p.playerError != null)
        if (p.playbackState == Player.STATE_ENDED || p.playerError != null) cancelOutputRequest()
        val loading = playbackLoading(outputPending, startLoading, p.playbackState, p.playerError != null)
        syncChapters(p, bookId)
        val rawChapters = chaptersFor(p)
        if (numberingBookId != bookId) {
            numberingBookId = bookId
            numberingConfig = bookId?.let(numberingStore::read) ?: ChapterNumbering()
        }
        val numbering = numberingConfig.bounded(rawChapters.size)
        val chapters = numberingProjection.project(bookId, rawChapters, numbering)
        val track = p.currentMediaItemIndex
        val cachedPosition = p.currentPosition.coerceAtLeast(0)
        val trusted = outputPosition
        if (outputHandoff && !outputPending && trusted != null) {
            val allowance = 150L + ((android.os.SystemClock.elapsedRealtime() - outputSampleTime).coerceIn(0, 250) * p.playbackParameters.speed).toLong()
            if (kotlin.math.abs(cachedPosition - trusted) <= allowance) outputHandoff = false
        }
        val position = if (outputPending || outputHandoff) trusted ?: cachedPosition else cachedPosition
        mutable.value = mutable.value.copy(bookId = bookId,
            title = p.mediaMetadata.title?.toString().orEmpty(), trackName = p.mediaMetadata.subtitle?.toString().orEmpty(),
            playing = !loading && p.isPlaying, loading = loading, ended = p.playbackState == Player.STATE_ENDED, positionMs = position,
            seekable = p.isCurrentMediaItemSeekable && p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            durationMs = p.duration.takeIf { it > 0 } ?: knownBook?.takeIf { it.id == bookId }?.tracks?.getOrNull(track)?.durationMs ?: 0,
            speed = p.playbackParameters.speed,
            trackIndex = track, chapters = chapters, chapterNumbering = numbering, chaptersLoading = chapterJob?.isActive == true,
            currentChapterIndex = ChapterNavigation.indexAt(chapters, track, position))
        updatePositionPolling()
        if (p.playWhenReady && (outputPending || outputHandoff)) queryAudioOutput()
    }
    fun play(book: Book) {
        if (blocksManagedLibbyPlayback(book)) {
            mutable.value = mutable.value.copy(error = "Open this title in Libby to choose your loan and listen.")
            val reference = book.acquisitionUri
            val url = reference?.let { app.mybooks.ui.libbyDownloadRecoveryUrl(it, listOf(book)) }
                ?: book.sourceBookId?.split(':')?.takeIf { it.size == 2 && it[1].matches(Regex("[0-9]+")) }
                    ?.let { "https://libbyapp.com/library/${it[0]}/everything/page-1/${it[1]}" }
                    ?.takeIf { app.mybooks.ui.isOfficialLibbyDestination(it) }
            if (url != null) runCatching {
                app.mybooks.ui.openLibbyApp(url, { intent -> appContext.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }) { }
            }
            return
        }
        if (connectionUnavailable || !book.hasAudio) return
        if (book.tracks.any { !canCastAudioUri(it.uri) } &&
            ((appContext as? AudiobookApp)?.cast?.state?.value?.connectedTo != null || controller?.deviceInfo?.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE)) {
            (appContext as? AudiobookApp)?.cast?.disconnect()
            mutable.value = mutable.value.copy(error = ProtectedOfflinePlayback.CAST_STOPPED_ERROR)
            return
        }
        if (state.value.bookId == book.id && (state.value.loading || controller?.isPlaying == true)) return
        history.beginPlayback(book.id)
        userSelectedPlayback = true
        knownBook = book
        startTracker.start(book.id)
        beginOutputRequest(book.positionMs)
        mutable.value = PlaybackState(bookId = book.id, title = book.title, loading = true,
            trackName = book.tracks.getOrNull(book.trackIndex)?.name.orEmpty(), trackIndex = book.trackIndex,
            positionMs = book.positionMs, speed = mutable.value.speed)
        if (controller == null) pendingBook = book else startPlayback(book)
    }
    private fun startPlayback(book: Book) {
        if (blocksManagedLibbyPlayback(book)) return
        val c = controller ?: return
        scope.launch {
            try {
                val capability = (appContext as AudiobookApp).nativeSources.playback(book)
                val prepared = capability?.prepare(book) ?: book
                if (state.value.bookId != book.id || !state.value.loading || controller !== c) return@launch
                knownBook = prepared
                if (capability != null) {
                    beginOutputRequest(prepared.positionMs)
                    mutable.value = mutable.value.copy(trackIndex = prepared.trackIndex, positionMs = prepared.positionMs,
                        trackName = prepared.tracks.getOrNull(prepared.trackIndex)?.name.orEmpty())
                }
                if (c.currentMediaItem?.mediaId?.substringBefore('/') == prepared.id) {
                    if (capability != null && (c.currentMediaItemIndex != prepared.trackIndex || c.currentPosition != prepared.positionMs)) c.seekTo(prepared.trackIndex, prepared.positionMs)
                    resume(c)
                } else { setBook(c, prepared); queryAudioOutput(arm = true); c.prepare(); c.play() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (state.value.bookId == book.id) {
                    cancelOutputRequest(); startTracker.cancel()
                    mutable.value = mutable.value.copy(loading = false, error = "Cannot prepare this audio. Check its availability, connection and account.")
                }
            }
        }
    }
    fun toggle() {
        if (connectionUnavailable) return
        val c = controller
        if (state.value.loading || c?.playWhenReady == true) { pause(); return }
        val id = state.value.bookId ?: return
        history.beginPlayback(id); userSelectedPlayback = true
        startTracker.start(id)
        beginOutputRequest(mutable.value.positionMs)
        mutable.value = mutable.value.copy(loading = true, ended = false, error = null)
        if (c == null) {
            val book = knownBook?.takeIf { it.id == id }
            if (book != null) pendingBook = book
            else { startTracker.clear(); mutable.value = mutable.value.copy(loading = false) }
        } else {
            val book = knownBook?.takeIf { it.id == id && (appContext as AudiobookApp).nativeSources.playback(it) != null }
            if (book != null) startPlayback(book.copy(trackIndex = c.currentMediaItemIndex, positionMs = c.currentPosition.coerceAtLeast(0)))
            else resume(c)
        }
    }
    fun stop() {
        userSelectedPlayback = true
        cancelOutputRequest(); startTracker.clear(); pendingBook = null; knownBook = null
        chapterJob?.cancel(); chapterGeneration++; chapterJob = null; chapterBookId = null; chapterItemCount = 0; loadedChapters = emptyList(); filled = null
        controller?.let { it.stop(); it.clearMediaItems() }; mutable.value = PlaybackState()
    }
    /** Explicit renewal only: preserve the selected position and never resume playback afterward. */
    suspend fun renewOfflineAccess(expectedBookId: String): Boolean {
        val c = controller ?: return false
        if (c.currentMediaItem?.mediaId?.substringBefore('/') != expectedBookId) return false
        val app = appContext as? AudiobookApp ?: return false
        c.pause()
        val book = withContext(Dispatchers.IO) { app.library.dao.book(expectedBookId) } ?: return false
        val uris = book.tracks.map { it.uri }.filter(app.audibleOffline::owns).distinct()
        if (uris.isEmpty()) return false
        withContext(Dispatchers.IO) { uris.forEach { check(app.audibleOffline.renew(it)) } }
        // The user may have selected another book while the provider was responding.
        if (c.currentMediaItem?.mediaId?.substringBefore('/') != expectedBookId) return false
        val updated = book.copy(trackIndex = c.currentMediaItemIndex, positionMs = c.currentPosition.coerceAtLeast(0))
        c.pause(); knownBook = updated; setBook(c, updated); c.prepare(); refresh()
        return true
    }

    fun pause() {
        cancelOutputRequest()
        startTracker.clear(); pendingBook = null
        mutable.value = mutable.value.copy(loading = false)
        controller?.pause()
    }
    fun seek(ms: Long) { controller?.let { seekTrack(it.currentMediaItemIndex, ms) } }
    fun skip(ms: Long) {
        val id = controller?.currentMediaItem?.mediaId?.substringBefore('/') ?: return
        if (ms == 0L) return
        sendHistorySeek(HistorySeekRequest(id, if (ms < 0) HistorySeekAction.SKIP_BACK else HistorySeekAction.SKIP_FORWARD, deltaMs = ms))
    }
    fun next() { controller?.let { selectChapterTrack(it.currentMediaItemIndex + 1, 0) } }
    fun previous() { controller?.let { selectChapterTrack(it.currentMediaItemIndex - 1, 0) } }
    private fun sendHistorySeek(request: HistorySeekRequest) {
        val c = controller ?: return
        c.sendCustomCommand(HistorySeekCommands.command, request.toBundle()).addListener({ refresh() }, ContextCompat.getMainExecutor(appContext))
    }
    private fun selectChapterTrack(trackIndex: Int, positionMs: Long) {
        val c = controller ?: return
        val id = c.currentMediaItem?.mediaId?.substringBefore('/') ?: return
        if (trackIndex !in 0 until c.mediaItemCount) return
        sendHistorySeek(HistorySeekRequest(id, HistorySeekAction.CHAPTER_SELECTED, trackIndex, positionMs))
    }
    /** Jumps to [positionMs] of file [trackIndex] of the loaded playlist, e.g. a bookmark; keeps the playing/paused state. Ignored when that file is not loaded. */
    fun seekTrack(trackIndex: Int, positionMs: Long) {
        val c = controller ?: return
        if (trackIndex !in 0 until c.mediaItemCount) return
        val id = c.currentMediaItem?.mediaId?.substringBefore('/') ?: return
        sendHistorySeek(HistorySeekRequest(id, HistorySeekAction.SEEK, trackIndex, positionMs.coerceAtLeast(0)))
    }
    /** Restores the captured point without starting or pausing playback; ignores stale sheets for another book. */
    fun returnToHistory(event: ListeningEvent) {
        val c = controller ?: return
        if (c.currentMediaItem?.mediaId?.substringBefore('/') != event.bookId) return
        val target = event.returnPosition
        sendHistorySeek(HistorySeekRequest(event.bookId, HistorySeekAction.HISTORY_RESTORED, target.trackIndex, target.positionMs))
    }
    /** Jumps to a chapter of the whole book; keeps the playing/paused state. */
    fun seekChapter(index: Int) {
        val c = controller ?: return
        val chapter = chaptersFor(c).getOrNull(index) ?: return
        if (chapter.trackIndex !in 0 until c.mediaItemCount) return
        selectChapterTrack(chapter.trackIndex, chapter.startMs)
    }
    /** No-op on the last chapter; without chapter data it moves to the next file. */
    fun nextChapter() {
        val c = controller ?: return
        val chapters = chaptersFor(c)
        if (chapters.isEmpty()) { next(); return }
        val target = ChapterNavigation.nextTarget(chapters, c.currentMediaItemIndex, c.currentPosition.coerceAtLeast(0))
        if (target >= 0) seekChapter(target)
    }
    /** Restarts the current chapter after 3 s of it, otherwise goes to the previous one. */
    fun previousChapter() {
        val c = controller ?: return
        val position = c.currentPosition.coerceAtLeast(0)
        val chapters = chaptersFor(c)
        if (chapters.isEmpty()) {
            if (position >= ChapterNavigation.RESTART_THRESHOLD_MS || !c.hasPreviousMediaItem()) selectChapterTrack(c.currentMediaItemIndex, 0) else previous()
            return
        }
        val target = ChapterNavigation.previousTarget(chapters, c.currentMediaItemIndex, position)
        if (target >= 0) seekChapter(target)
    }
    fun release() { scope.cancel(); MediaController.releaseFuture(future) }
    fun clearError() { mutable.value = mutable.value.copy(error = null) }
}
