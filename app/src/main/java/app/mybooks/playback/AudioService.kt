package app.mybooks.playback

import app.mybooks.sources.audiobookshelf.AudiobookshelfRepository
import app.mybooks.data.ListeningActivityRepository

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.session.MediaSession
import androidx.media3.session.DefaultMediaNotificationProvider
import app.mybooks.R
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.LibraryResult
import com.google.common.collect.ImmutableList
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.google.android.gms.cast.MediaQueueItem
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.channels.Channel
import app.mybooks.DistributionChannel
import app.mybooks.AudiobookApp
import app.mybooks.MainActivity
import app.mybooks.sources.NativePlaybackEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioService : MediaLibraryService() {
    private lateinit var localPlayer: ExoPlayer
    /** The player audio currently comes from: [localPlayer], or [castPlayer] while a Cast session is connected. */
    private lateinit var player: Player
    private var castPlayer: CastPlayer? = null
    private var castServer: CastMediaServer? = null
    /** Last position the receiver reported; a session that drops can leave the cast player without one. */
    private var castPosition: Pair<Int, Long>? = null
    /** Receiver queue loads autoplay; the start item of a paused load must not. Set only around a load. */
    private var castPausedStartId: String? = null
    /** LAN URL sent to the receiver → the library item it stands for. */
    private val castOriginals = HashMap<String, MediaItem>()
    /**
     * Only the receiver sees LAN URLs. The cast player rebuilds its playlist from the receiver's queue, so
     * items coming back are mapped to the originals; chapters, history and progress keep matching the library.
     */
    private val castConverter = object : MediaItemConverter {
        private val default = DefaultMediaItemConverter()
        override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem = default.toMediaQueueItem(castItem(mediaItem)).let {
            if (mediaItem.mediaId == castPausedStartId) MediaQueueItem.Builder(it).setAutoplay(false).build() else it
        }
        override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = default.toMediaItem(mediaQueueItem).let {
            castOriginals[it.localConfiguration?.uri?.toString()] ?: it
        }
    }
    private lateinit var playerListener: Player.Listener
    private val sleepTimerStarted: (Int) -> Unit = { minutes -> record("Sleep timer started · ${minutes}m", allowIdle = true) }
    private lateinit var outputMonitor: AudioOutputMonitor
    private var localOutputs: LocalAudioOutputs? = null
    private var session: MediaLibrarySession? = null
    private var sessionPlayer: SessionSeekPlayer? = null
    private val chapterNumberingStore by lazy { ChapterNumberingStore(getSharedPreferences("chapter-numbering", MODE_PRIVATE)) }
    private val chapterNumberingProjection = ChapterNumberingProjection()
    private val playbackWake = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val soundProcessor = SoundAudioProcessor()
    private val rewindTracker = ResumeRewindTracker()
    private val rewindPreference by lazy { ResumeRewindPreference.get(this) }
    private val seekPreference by lazy { SeekPreference.get(this) }
    private val pauseStore by lazy { ResumePauseStore(this) }
    private val history by lazy { ListeningHistory.get(this) }
    private data class EventSnapshot(val bookId: String, val action: String, val at: Long, val track: Int,
        val position: Long, val duration: Long, val generation: Long, val chapter: String?, val before: HistoryPosition,
        val finished: Boolean = false, val persistIdleSeek: Boolean = false,
        val explicitSeek: Boolean = false, val outputConfirmed: Boolean = false)
    private val journal = Channel<EventSnapshot>(Channel.UNLIMITED)
    private var serviceChapters: Pair<String, List<AudioChapter>>? = null
    private var serviceTrackDurations: Pair<String, List<Long>>? = null
    private var chapterBookId: String? = null
    private var chapterLoad: Job? = null
    private var chapterLoadGeneration = 0L
    private var chapterTimerMessage: PlayerMessage? = null
    private var chapterTimerMessageKey: Pair<String, Long>? = null
    private var chapterTimerTimeline: Timeline? = null
    private var timerPauseHistoryPosition: HistoryPosition? = null
    // Nested Media3 callbacks are queued: retain identity until the corresponding discontinuity arrives.
    private var pendingRewind: Pair<Int, Long>? = null
    private var pendingHistorySeek: PendingHistorySeek? = null
    private val playerHandler = Handler(Looper.getMainLooper())
    private var playedBookId: String? = null
    private val outputClock = ConfirmedOutputClock()
    private val bookOutputEvidence = BookOutputEvidence()
    private data class OutputStart(val book: String, val request: String?, val anchor: Long, var epoch: Long, var pending: Boolean = true)
    private var outputStart: OutputStart? = null
    private var requestedOutput: Pair<String, String>? = null
    private var outputCorrection: Pair<Int, Long>? = null
    private val audioReadiness = AudioReadinessMonitor(::refreshAudioReadiness)
    private fun playbackPosition(): Long = outputStart?.takeIf { it.pending && player === localPlayer &&
        player.currentMediaItem?.mediaId?.substringBefore('/') == it.book }?.anchor ?: player.currentPosition.coerceAtLeast(0)
    private fun beginAudioReadiness(book: String, anchor: Long, request: String? = requestedOutput?.takeIf { it.first == book }?.second) {
        if (player !== localPlayer) return
        outputClock.reset()
        outputStart = OutputStart(book, request, anchor.coerceAtLeast(0), audioReadiness.arm())
        publishAudioReadiness()
    }
    private fun refreshAudioReadiness() {
        val start = outputStart ?: return
        if (!start.pending && player === localPlayer && player.playWhenReady && player.playbackState != Player.STATE_IDLE &&
            player.playbackState != Player.STATE_ENDED && audioReadiness.currentEpoch() > start.epoch &&
            player.currentMediaItem?.mediaId?.substringBefore('/') == start.book) {
            beginAudioReadiness(start.book, player.currentPosition, start.request)
            return
        }
        if (refreshAudioReadinessWithoutPublish()) publishAudioReadiness()
    }
    private fun audioReadinessBundle(): Bundle = Bundle().apply {
        refreshAudioReadinessWithoutPublish()
        val start = outputStart
        putLong(AudioReadinessCommands.EPOCH, audioReadiness.currentEpoch())
        putBoolean(AudioReadinessCommands.ENABLED, player === localPlayer)
        putString(AudioReadinessCommands.BOOK, player.currentMediaItem?.mediaId?.substringBefore('/'))
        putString(AudioReadinessCommands.REQUEST, start?.request)
        putBoolean(AudioReadinessCommands.PENDING, start?.pending == true)
        putLong(AudioReadinessCommands.POSITION, playbackPosition())
        putLong(AudioReadinessCommands.SAMPLED_AT, android.os.SystemClock.elapsedRealtime())
    }
    private fun refreshAudioReadinessWithoutPublish(): Boolean {
        val start = outputStart ?: return false
        val sample = audioReadiness.snapshot() ?: return false
        if (start.pending && player === localPlayer && player.playWhenReady &&
            player.currentMediaItem?.mediaId?.substringBefore('/') == start.book &&
            audioOutputReady(sample, start.epoch, audioReadiness.currentEpoch(), start.anchor, localPlayer.currentPosition,
                android.os.SystemClock.elapsedRealtime(), localPlayer.playbackParameters.speed)) {
            start.pending = false; start.epoch = sample.epoch; audioReadiness.watching = false
            outputClock.confirm(start.book)
            bookOutputEvidence.confirm(start.book)
            return true
        }
        return false
    }
    private fun publishAudioReadiness() {
        sendAppCustomCommand(AudioReadinessCommands.command, audioReadinessBundle())
    }
    private val app get() = application as AudiobookApp
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_notification_books)
        })
        outputMonitor = AudioOutputMonitor(this, app.sound::setOutput) { port -> localOutputs?.observed(port) }
        localPlayer = ExoPlayer.Builder(this, SoundRenderersFactory(this, soundProcessor, outputMonitor, audioReadiness))
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, app.nativeSources.wrapPlaybackDataSourceFactory(NativeDataSourceFactory(app.nativeSources.playbackDataSources, app.transfers.playbackDataSourceFactory()))))
                .setDrmSessionManagerProvider { item -> app.nativeSources.drmSessionManager(item) ?: app.audibleOffline.drmSessionManagerProvider().get(item) })
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_LOCAL).setSeekBackIncrementMs(seekPreference.current.backSeconds * 1000L).setSeekForwardIncrementMs(seekPreference.current.forwardSeconds * 1000L).build()
        localOutputs = LocalAudioOutputs(this, localPlayer::setPreferredAudioDevice) { snapshot ->
            sendAppCustomCommand(LocalAudioOutputCommands.command, snapshot)
        }
        player = localPlayer
        app.sleep.attach(ResumeBeforePlayPlayer(player) { prepareResume(player) }, sleepTimerStarted)
        val library = app.library
        val historyStore = history
        // Closing the queue drains captured events; destroying the service must not cancel these writes.
        historyStore.persistenceScope.launch {
            for (event in journal) {
                val book = library.dao.book(event.bookId) ?: continue
                if (historyStore.generation(book.id) != event.generation) continue
                if (event.persistIdleSeek) library.dao.progress(book.id, event.track, event.position, event.at)
                if (event.explicitSeek || (event.finished && event.outputConfirmed)) {
                    runCatching { app.nativeSources.playback(book)?.record(NativePlaybackEvent(book.id, event.track, event.position,
                        finished = if (event.finished) true else null, intent = if (event.finished) "finished" else "seek", eventAt = event.at)) }
                }
                val entry = ListeningEvent(bookId = book.id, action = event.action, occurredAt = event.at,
                    trackIndex = event.track, positionMs = event.position,
                    chapter = event.chapter ?: book.tracks.getOrNull(event.track)?.name.orEmpty(),
                    remainingMs = if (event.finished) 0 else historyRemaining(book, event.track, event.position, event.duration),
                    before = event.before.copy(chapter = event.before.chapter.ifBlank { book.tracks.getOrNull(event.before.trackIndex)?.name.orEmpty() }))
                historyStore.append(entry, event.generation)
                if (event.finished) {
                    if (event.outputConfirmed) ListeningActivityRepository.get(applicationContext).recordCompletion(book, automatic = true, at = event.at)
                    library.dao.progress(book.id, 0, 0, event.at)
                    library.dao.finish(book.id, true)
                    historyStore.complete(book.id, event.generation)
                }
                // Chapter probes are optional enrichment and never hold up Finished or the next journal entry.
                if (event.chapter == null || event.before.chapter.isBlank()) scope.launch {
                    val chapters = try { loadBookChapters(book)
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    val chapter = chapters.getOrNull(ChapterNavigation.indexAt(chapters, event.track, event.position))?.title
                    val beforeChapter = chapters.getOrNull(ChapterNavigation.indexAt(chapters, event.before.trackIndex, event.before.positionMs))?.title
                    withContext(Dispatchers.IO) { historyStore.updateChapter(entry.id, chapter.orEmpty(), event.generation, beforeChapter) }
                }
            }
        }
        scope.launch { app.sound.outputRefreshRequests.collect { outputMonitor.refresh() } }
        scope.launch {
            // AudioTrack routing (speaker, Bluetooth, wired or USB) happens after this PCM stage.
            // Remote renderers play their own stream and never pass through this processor.
            app.sound.state.collect { settings ->
                soundProcessor.setSettings(settings)
                app.sleep.setNormalPitch(settings.pitchFactor)
            }
        }
        playerListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                rewindTracker.onNewSelection()
                pendingRewind = null
                pendingHistorySeek = null
                val id = mediaItem?.mediaId?.substringBefore('/')
                bookOutputEvidence.select(id, newSelection = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                if (id != playedBookId) playedBookId = null
                if (id != null && pauseStore.read()?.bookId != id) pauseStore.clear()
                loadSelectedBookChapters(id)
                updateSleepContext()
                if (id != null && player.playWhenReady) beginAudioReadiness(id, player.currentPosition)
                else if (id == null) { outputStart = null; requestedOutput = null; audioReadiness.cancel() }
            }
            override fun onPlayerError(error: PlaybackException) {
                outputClock.reset()
                bookOutputEvidence.clear()
                val safe = playbackPosition()
                if (outputStart?.pending == true && player === localPlayer && player.currentPosition != safe) {
                    outputCorrection = player.currentMediaItemIndex to safe
                    player.seekTo(player.currentMediaItemIndex, safe)
                }
                outputStart = null; requestedOutput = null; audioReadiness.cancel()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) playedBookId = player.currentMediaItem?.mediaId?.substringBefore('/')
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updateSleepContext()
                val stoppedByTimer = app.sleep.consumeTimerPause(playWhenReady)
                if (!playWhenReady) {
                    val safePosition = playbackPosition()
                    if (outputStart?.pending == true && player === localPlayer && player.currentPosition != safePosition) {
                        outputCorrection = player.currentMediaItemIndex to safePosition
                        player.seekTo(player.currentMediaItemIndex, safePosition)
                    }
                    outputStart = null; requestedOutput = null; audioReadiness.cancel()
                    if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM || player.playbackState == Player.STATE_IDLE) rewindTracker.onNewSelection()
                    else {
                        rewindTracker.onPaused()
                        player.currentMediaItem?.mediaId?.substringBefore('/')?.let {
                            pauseStore.pause(it, player.currentMediaItemIndex, safePosition)
                        }
                        record(if (stoppedByTimer) "Stopped by sleep timer" else "Paused",
                            after = timerPauseHistoryPosition.takeIf { stoppedByTimer })
                    }
                } else {
                    player.currentMediaItem?.mediaId?.substringBefore('/')?.let { beginAudioReadiness(it, player.currentPosition) }
                    val before = historyPosition(player.currentMediaItemIndex, playbackPosition())
                    record(if (before.positionMs > 0) "Resumed" else "Started", before = before)
                }
                timerPauseHistoryPosition = null
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                updateSleepContext(seeking = reason == Player.DISCONTINUITY_REASON_SEEK)
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    val target = app.sleep.state.value.target as? SleepTarget.ChapterEnd
                    val id = newPosition.mediaItem?.mediaId?.substringBefore('/')
                    val absolute = sleepClock.position(newPosition.mediaItemIndex, newPosition.positionMs)
                    if (target != null && id != null && absolute != null && absolute >= target.positionMs && app.sleep.state.value.remainingSeconds != null) {
                        timerPauseHistoryPosition = historyPosition(oldPosition.mediaItemIndex, oldPosition.positionMs, id)
                        app.sleep.reachedChapterBoundary(id, target.positionMs)
                    }
                }
                outputClock.breakInterval()
                val correction = outputCorrection == (newPosition.mediaItemIndex to newPosition.positionMs)
                if (correction) { outputCorrection = null; return }
                val oldOutputAnchor = outputStart?.takeIf { it.pending && it.book == oldPosition.mediaItem?.mediaId?.substringBefore('/') }?.anchor
                val automatic = pendingRewind == (newPosition.mediaItemIndex to newPosition.positionMs)
                if (automatic) pendingRewind = null
                if (player.playWhenReady) newPosition.mediaItem?.mediaId?.substringBefore('/')?.let { beginAudioReadiness(it, newPosition.positionMs) }
                // Decoder adjustments belong to the original seek, not a second user action.
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    rewindTracker.onSeek()
                    pauseStore.clear()
                    val oldBookId = oldPosition.mediaItem?.mediaId?.substringBefore('/')
                    val newBookId = newPosition.mediaItem?.mediaId?.substringBefore('/')
                    val named = pendingHistorySeek?.takeIf {
                        it.matches(oldBookId, newBookId, newPosition.mediaItemIndex, newPosition.positionMs)
                    }
                    if (named != null) pendingHistorySeek = null
                    val namedNoOp = named != null && oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                        oldPosition.positionMs == newPosition.positionMs
                    if (oldBookId != null && oldBookId == newBookId && !namedNoOp) {
                        record(if (automatic) "Automatic rewind" else named?.request?.action?.journalName ?: "Seek",
                            before = historyPosition(oldPosition.mediaItemIndex, oldOutputAnchor ?: oldPosition.positionMs, oldBookId),
                            after = historyPosition(newPosition.mediaItemIndex, newPosition.positionMs, newBookId),
                            bookId = newBookId, explicitSeek = named != null)
                    }
                }
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED)) playbackWake.trySend(Unit)
                sessionPlayer?.refreshMetadata()
                if (!events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED)) return
                // The `books` row feeds every library collector, so only durable checkpoints write it: a stop/pause,
                // the end of media and item transitions. Seeks, buffering and starts use the playback_progress table.
                val stopped = events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED) && !player.isPlaying && !player.playWhenReady
                saveProgress(checkpoint = stopped || player.playbackState == Player.STATE_ENDED || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION))
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) { updateSleepContext(); app.sleep.tick() }
                val id = player.currentMediaItem?.mediaId?.substringBefore('/')
                if (isNaturalBookCompletion(playbackState == Player.STATE_ENDED, player.currentMediaItemIndex,
                        player.mediaItemCount, id != null && id == playedBookId, player.playWhenReady)) {
                    pauseStore.clear()
                    record("Finished", finished = true, before = historyPosition(player.currentMediaItemIndex, player.currentPosition - 1000))
                    playedBookId = null
                    rewindTracker.onNewSelection()
                }
            }
        }
        player.addListener(playerListener)
        session = MediaLibrarySession.Builder(this, sessionPlayerFor(player), object : MediaLibrarySession.Callback {
            override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> {
                if (!controllerAccess(controller).canSetMediaItems)
                    return Futures.immediateFailedFuture(SecurityException("Controller cannot select library items"))
                if (controller.uid == applicationInfo.uid && !isDrivingBridge(controller)) return serviceFuture {
                    checkLoanPlayback(mediaItems)
                    resolveMediaItems(mediaItems).get()
                }
                return Futures.immediateFailedFuture(SecurityException("Select a driving library book"))
            }
            override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                if (!controllerAccess(controller).canSetMediaItems)
                    return Futures.immediateFailedFuture(SecurityException("Controller cannot select library items"))
                if (controller.uid == applicationInfo.uid && !isDrivingBridge(controller)) return serviceFuture {
                    checkLoanPlayback(mediaItems)
                    MediaSession.MediaItemsWithStartPosition(resolveMediaItems(mediaItems).get(), startIndex, startPositionMs)
                }
                return serviceFuture {
                    check(isCarController(controller)) { "Driving host is not authorized" }
                    require(mediaItems.size == 1) { "Select one library book" }
                    val catalog = drivingCatalog()
                    val request = mediaItems.single()
                    val query = request.requestMetadata.searchQuery
                    val book = when {
                        query != null && query.isBlank() -> catalog.resumeBook()
                        query != null -> catalog.search(query, 0, 1).firstOrNull()?.let { catalog.playableBook(it.mediaId) }
                        else -> catalog.playableBook(request.mediaId)
                    } ?: throw IllegalArgumentException("Unavailable driving book")
                    validateDrivingBook(book)
                    drivingQueue(book)
                }
            }
            override fun onPlaybackResumption(session: MediaSession, controller: MediaSession.ControllerInfo)
                : ListenableFuture<MediaSession.MediaItemsWithStartPosition> = serviceFuture {
                check(controllerAccess(controller).canResumeSavedPlayback) { "Controller is not authorized" }
                val book = drivingCatalog().resumeBook() ?: throw IllegalStateException("No saved local listen")
                validateDrivingBook(book)
                drivingQueue(book)
            }
            override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
                if (isCarController(browser)) LibraryResult.ofItem(DrivingCatalog(emptyList()).rootItem(), params)
                else LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = browse(browser) {
                it.item(mediaId)?.let { item -> LibraryResult.ofItem(item, null) }
                    ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
            override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                parentId: String, page: Int, pageSize: Int, params: LibraryParams?)
                : ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = browse(browser) {
                val children = it.children(parentId, page, pageSize)
                when {
                    children == null -> LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                    it.isEmpty() -> LibraryResult.ofError(SessionError(SessionError.ERROR_SESSION_SETUP_REQUIRED,
                        "Download a book in Kvekk on your phone before driving.", Bundle.EMPTY))
                    else -> LibraryResult.ofItemList(children, params)
                }
            }
            override fun onSubscribe(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                parentId: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> = browse(browser) {
                val items = it.children(parentId, 0, Int.MAX_VALUE)
                if (items == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) else {
                    session.notifyChildrenChanged(browser, parentId, items.size, params)
                    LibraryResult.ofVoid(params)
                }
            }
            override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> = browse(browser) {
                session.notifySearchResultChanged(browser, query, it.search(query, 0, Int.MAX_VALUE).size, params)
                LibraryResult.ofVoid(params)
            }
            override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                query: String, page: Int, pageSize: Int, params: LibraryParams?)
                : ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = browse(browser) {
                LibraryResult.ofItemList(it.search(query, page, pageSize), params)
            }
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                val access = controllerAccess(controller)
                if (!access.accepted) return MediaSession.ConnectionResult.reject()
                if (isDrivingHost(controller)) grantUriPermission(controller.packageName, DrivingArtworkProvider.rootUri(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                val commands = (if (isCarController(controller)) MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                    else MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS).buildUpon()
                SystemMediaControls.commands.forEach(commands::add)
                if (isDrivingBridge(controller)) { commands.add(DrivingBridgeCommands.state); commands.add(DrivingBridgeCommands.seek) }
                if (controller.uid == applicationInfo.uid) { commands.add(HistorySeekCommands.command); commands.add(AudioReadinessCommands.command); commands.add(LocalAudioOutputCommands.command) }
                // Keep the system progress display, but do not advertise arbitrary scrubbing to
                // external controllers. Deliberate in-app seeks retain the full player API.
                val playerCommands = mediaControllerCommands(
                    isAppController = controller.uid == applicationInfo.uid,
                    isNotificationController = session.isMediaNotificationController(controller),
                ).buildUpon().apply {
                    if (!access.isAppController || session.isMediaNotificationController(controller)) {
                        remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        if (!access.isDrivingController) remove(Player.COMMAND_SET_MEDIA_ITEM)
                    }
                }.build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(commands.build())
                    .setAvailablePlayerCommands(playerCommands).build()
            }
            override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                if (!controllerAccess(controller).accepted)
                    return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                if (customCommand.customAction == DrivingBridgeCommands.STATE || customCommand.customAction == DrivingBridgeCommands.SEEK) {
                    if (!isDrivingBridge(controller)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    if (customCommand.customAction == DrivingBridgeCommands.SEEK) {
                        val id = player.currentMediaItem?.mediaId?.substringBefore('/')
                        val chapters = serviceChapters?.takeIf { it.first == id }?.second.orEmpty()
                        val chapter = chapters.getOrNull(args.getInt(DrivingBridgeCommands.CHAPTER_INDEX, -1))
                        if (id == null || args.getString(DrivingBridgeCommands.BOOK_ID) != id || chapter == null)
                            return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                        val duration = if (chapter.trackIndex == player.currentMediaItemIndex && player.duration > 0) player.duration
                            else serviceTrackDurations?.takeIf { it.first == id }?.second?.getOrNull(chapter.trackIndex) ?: 0L
                        val next = chapters.getOrNull(args.getInt(DrivingBridgeCommands.CHAPTER_INDEX, -1) + 1)
                            ?.takeIf { it.trackIndex == chapter.trackIndex }?.startMs
                        val clock = drivingChapterClock(chapter, chapter.trackIndex, chapter.startMs, duration, emptyList(), next)
                            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                        seekPositionWithHistory(chapter.trackIndex, clock.trackPosition(args.getLong(DrivingBridgeCommands.POSITION_MS)))
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, drivingState()))
                }
                if (customCommand.customAction == LocalAudioOutputCommands.NAME) {
                    if (controller.uid != applicationInfo.uid) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    val accepted = !args.containsKey("select") || localOutputs?.select(args.getInt("select")) == true
                    val extras = localOutputs?.snapshot() ?: Bundle.EMPTY
                    val result = if (accepted) SessionResult(SessionResult.RESULT_SUCCESS, extras)
                        else SessionResult(SessionError.ERROR_BAD_VALUE, extras)
                    return Futures.immediateFuture(result)
                }
                if (customCommand.customAction == AudioReadinessCommands.NAME) {
                    if (controller.uid != applicationInfo.uid) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    if (args.getBoolean(AudioReadinessCommands.ARM)) {
                        val book = args.getString(AudioReadinessCommands.BOOK)
                        val request = args.getString(AudioReadinessCommands.REQUEST)
                        if (book != null && request != null) {
                            requestedOutput = book to request
                            if (player.currentMediaItem?.mediaId?.substringBefore('/') == book)
                                beginAudioReadiness(book, args.getLong(AudioReadinessCommands.POSITION), request)
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, audioReadinessBundle()))
                }
                val result = when {
                    customCommand == SystemMediaControls.previous -> skipChapter(false)
                    customCommand == SystemMediaControls.next -> skipChapter(true)
                    customCommand == SystemMediaControls.rewind -> skipWithHistory(-seekPreference.current.backSeconds * 1000L)
                    customCommand == SystemMediaControls.forward -> skipWithHistory(seekPreference.current.forwardSeconds * 1000L)
                    customCommand.customAction != HistorySeekCommands.NAME -> SessionResult.RESULT_ERROR_NOT_SUPPORTED
                    controller.uid != applicationInfo.uid -> SessionResult.RESULT_ERROR_PERMISSION_DENIED
                    else -> HistorySeekCommands.decode(args)?.let(::seekWithHistory) ?: SessionError.ERROR_BAD_VALUE
                }
                // Media3 1.8 cannot round-trip RESULT_INFO_SKIPPED in a SessionResult bundle.
                // A valid command already at its destination is still successfully handled.
                return Futures.immediateFuture(SessionResult(
                    if (result == SessionResult.RESULT_INFO_SKIPPED) SessionResult.RESULT_SUCCESS else result))
            }
        }).setLibraryErrorReplicationMode(MediaLibrarySession.LIBRARY_ERROR_REPLICATION_MODE_NONE)
            .setMediaButtonPreferences(SystemMediaControls.buttons(seekPreference.current)).setSessionActivity(PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        scope.launch {
            seekPreference.state.collect { session?.setMediaButtonPreferences(SystemMediaControls.buttons(it)) }
        }
        scope.launch { app.sleep.state.collect { refreshChapterTimerMessage() } }
        scope.launch {
            app.sleep.state.map { Triple(it.remainingSeconds != null, it.target is SleepTarget.Minutes, it.expired) }.distinctUntilChanged()
                .collect { playbackWake.trySend(Unit) }
        }
        scope.launch {
            while (isActive) {
                // No recurring wakeups while paused/idle without a timer or its snooze window.
                val sleep = app.sleep.state.value
                if (needsPlaybackClock(player.isPlaying, sleep)) {
                    withTimeoutOrNull(1000) { playbackWake.receive() }
                } else playbackWake.receive()
                sessionPlayer?.refreshMetadata()
                updateSleepContext()
                app.sleep.tick()
                rememberCastPosition()
                if (player.isPlaying) saveProgress()
            }
        }
        app.cast.castContext?.let { cast ->
            castPlayer = CastPlayer(cast, castConverter).also { remote ->
                remote.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                    override fun onCastSessionAvailable() = switchTo(remote)
                    override fun onCastSessionUnavailable() = switchTo(localPlayer)
                })
                if (remote.isCastSessionAvailable) switchTo(remote)
            }
        }
    }
    private fun controllerAccess(controller: MediaSession.ControllerInfo) = AudioControllerAccess(
        callerUid = controller.uid,
        appUid = applicationInfo.uid,
        platformTrusted = controller.isTrusted,
        verifiedDrivingHost = isDrivingHost(controller),
        callerPackage = controller.packageName,
        appPackage = packageName,
        controllerVersion = controller.controllerVersion,
        interfaceVersion = controller.interfaceVersion,
        currentMedia3Version = MediaLibraryInfo.VERSION_INT,
    )

    /** These events contain private book, position and device details, beyond platform metadata. */
    private fun sendAppCustomCommand(command: SessionCommand, args: Bundle) {
        val currentSession = session ?: return
        currentSession.connectedControllers.filter { controllerAccess(it).receivesPrivateEvents }.forEach {
            currentSession.sendCustomCommand(it, command, args)
        }
    }

    private val drivingHostTrust by lazy { DrivingHostTrust(this) }
    private fun isDrivingHost(controller: MediaSession.ControllerInfo): Boolean =
        drivingHostTrust.allows(controller.packageName, controller.uid, controller.isTrusted)

    private fun isDrivingBridge(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == applicationInfo.uid && controller.connectionHints.getBoolean(DrivingBridgeCommands.BRIDGE_HINT)

    private fun isCarController(controller: MediaSession.ControllerInfo): Boolean = isDrivingHost(controller) || isDrivingBridge(controller)

    private fun drivingState(): Bundle {
        val item = player.currentMediaItem ?: return Bundle()
        val id = item.mediaId.substringBefore('/')
        val raw = serviceChapters?.takeIf { it.first == id }?.second.orEmpty()
        val chapters = chapterNumberingProjection.project(id, raw, chapterNumberingStore.read(id))
        val index = ChapterNavigation.indexAt(chapters, player.currentMediaItemIndex, playbackPosition())
        val clock = chapters.getOrNull(index)?.let { drivingChapterClock(it, player.currentMediaItemIndex,
            playbackPosition(), player.duration, serviceTrackDurations?.takeIf { it.first == id }?.second.orEmpty(),
            chapters.getOrNull(index + 1)?.takeIf { next -> next.trackIndex == it.trackIndex }?.startMs) }
        return Bundle().apply {
            putString(DrivingBridgeCommands.BOOK_ID, id)
            putString("title", item.mediaMetadata.title?.toString())
            putString("author", item.mediaMetadata.artist?.toString())
            putString("artworkUri", DrivingArtworkProvider.contentUri(id).toString())
            putInt(DrivingBridgeCommands.CHAPTER_INDEX, index)
            putString("chapterTitle", chapters.getOrNull(index)?.title)
            putStringArrayList(DrivingBridgeCommands.CHAPTER_TITLES, ArrayList(chapters.map { it.title }))
            putIntArray(DrivingBridgeCommands.CHAPTER_TRACKS, chapters.map { it.trackIndex }.toIntArray())
            putLongArray(DrivingBridgeCommands.CHAPTER_STARTS, chapters.map { it.startMs }.toLongArray())
            putBoolean("chapterClockAvailable", clock != null)
            putLong(DrivingBridgeCommands.POSITION_MS, clock?.positionMs ?: playbackPosition())
            putLong(DrivingBridgeCommands.DURATION_MS, clock?.durationMs ?: player.duration.coerceAtLeast(0))
            clock?.bookPercent?.let { putInt(DrivingBridgeCommands.BOOK_PERCENT, it) }
        }
    }

    private suspend fun drivingCatalog(): DrivingCatalog = withContext(Dispatchers.IO) {
        DrivingCatalog(app.library.dao.allBooks())
    }

    private suspend fun validateDrivingBook(book: app.mybooks.data.Book) = withContext(Dispatchers.IO) {
        check(!blocksManagedLibbyPlayback(book)) { "Open this title in Libby to choose your loan and listen." }
        check(book.tracks.all { track ->
            runCatching {
                val uri = Uri.parse(track.uri)
                if (uri.scheme == "content") contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
                else java.io.File(if (uri.scheme == "file") uri.path.orEmpty() else track.uri).canRead()
            }.getOrDefault(false)
        }) { "This download is unavailable. Open Kvekk on your phone to restore access." }
    }

    private fun drivingQueue(book: app.mybooks.data.Book): MediaSession.MediaItemsWithStartPosition {
        // Resolve with exactly the phone's track builder and protection/Cast path. Saved progress is authoritative.
        val items = resolveMediaItems(book.tracks.indices.map { libraryMediaItem(book, it) }).get()
        val alreadySelected = player.currentMediaItem?.mediaId?.substringBefore('/') == book.id && player.playbackState != Player.STATE_ENDED
        val index = when { alreadySelected -> player.currentMediaItemIndex; book.finished -> 0; else -> book.trackIndex }.coerceIn(items.indices)
        val position = when { alreadySelected -> playbackPosition(); book.finished -> 0L; else -> book.positionMs }.coerceAtLeast(0)
        return MediaSession.MediaItemsWithStartPosition(items, index, position)
    }

    private fun <T> serviceFuture(block: suspend () -> T): ListenableFuture<T> {
        val result = com.google.common.util.concurrent.SettableFuture.create<T>()
        val job = scope.launch {
            try { result.set(block()) }
            catch (e: CancellationException) { result.cancel(false); throw e }
            catch (e: Exception) { result.setException(e) }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
        return result
    }

    private fun <T : Any> browse(controller: MediaSession.ControllerInfo,
        block: (DrivingCatalog) -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> = serviceFuture {
        if (!isCarController(controller)) LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED)
        else block(drivingCatalog())
    }

    private suspend fun checkLoanPlayback(mediaItems: List<MediaItem>) {
        if (!DistributionChannel.isPlayDistribution) return
        withContext(Dispatchers.IO) {
            for (id in mediaItems.map { it.mediaId.substringBefore('/') }.distinct()) {
                val book = app.library.dao.book(id) ?: continue
                check(!blocksManagedLibbyPlayback(book)) { "Open this title in Libby to choose your loan and listen." }
            }
        }
    }

    private fun resolveMediaItems(mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> {
        if (player !== localPlayer && mediaItems.any {
                !ProtectedOfflinePlayback.canCast(it) ||
                    app.nativeSources.ownsProtectedUri(it.localConfiguration?.uri?.toString().orEmpty())
            }) {
            switchTo(localPlayer)
            app.cast.disconnect()
            notifyPlaybackNotice(ProtectedOfflinePlayback.CAST_STOPPED_ERROR)
            return Futures.immediateFailedFuture(IllegalStateException(ProtectedOfflinePlayback.CAST_STOPPED_ERROR))
        }
        return try {
            Futures.immediateFuture(mediaItems.map { item ->
                val uri = item.localConfiguration?.uri?.toString()
                val isProtected = uri?.startsWith("audible-offline:") == true ||
                    (uri != null && app.nativeSources.ownsProtectedUri(uri))
                val original = if (isProtected) item.buildUpon().setMediaMetadata(
                    item.mediaMetadata.buildUpon().setExtras(Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply {
                        putString(ProtectedOfflinePlayback.ORIGINAL_URI, uri)
                    }).build()).build() else item
                val resolved = app.audibleOffline.playbackMediaItem(original)
                app.nativeSources.resolvePlaybackMediaItem(resolved)
            })
        } catch (error: Exception) {
            val message = error.message?.trim()?.takeIf {
                it.isNotBlank() && it.length <= 200 && it.none(Char::isISOControl) && !it.contains("://")
            } ?: "This protected offline book is unavailable. Download it again to renew access."
            notifyPlaybackNotice(message, mediaItems.firstOrNull())
            Futures.immediateFailedFuture(IllegalStateException(message))
        }
    }
    /** Seek while audio is still paused; the playback thread receives seek before play. */
    private fun prepareResume(target: Player) {
        if (target.playWhenReady || target.playbackState == Player.STATE_ENDED || target.currentMediaItem == null) return
        val profile = rewindPreference.profile
        val persistedTarget = target.currentMediaItem?.mediaId?.substringBefore('/')?.let {
            pauseStore.read()?.target(it, target.currentMediaItemIndex, target.currentPosition,
                System.currentTimeMillis(), profile)
        }
        val position = rewindTracker.onResume(target.currentPosition, profile) ?: persistedTarget
        pauseStore.clear()
        if (position != null) {
            pendingRewind = target.currentMediaItemIndex to position
            target.seekTo(position)
        }
    }

    private fun sessionMetadata(target: Player, base: MediaMetadata): MediaMetadata {
        val item = target.currentMediaItem ?: return base
        val bookId = item.mediaId.substringBefore('/')
        val source = item.mediaMetadata
        val title = source.title?.toString().orEmpty()
        val raw = serviceChapters?.takeIf { it.first == bookId }?.second.orEmpty()
        val chapters = chapterNumberingProjection.project(bookId, raw, chapterNumberingStore.read(bookId))
        val chapter = sessionChapterLabel(chapters, target.currentMediaItemIndex, target.currentPosition,
            title, source.subtitle?.toString(), target.mediaItemCount)
        // Both native Media3 and legacy TITLE/ARTIST and DISPLAY_TITLE/SUBTITLE readers receive the chapter.
        // Keep author separately and leave the actual playlist/book metadata untouched.
        return base.buildUpon().setTitle(source.title).setDisplayTitle(source.title)
            .setArtist(chapter ?: source.artist).setSubtitle(chapter ?: source.subtitle)
            .setWriter(source.artist).setAlbumArtist(source.artist).setAlbumTitle(source.title)
            .setDescription(source.artist).build()
    }

    /** Read settings at the moment a notification/headset seek command is handled. */
    private fun sessionPlayerFor(target: Player): Player = object : SessionSeekPlayer(
        target, { prepareResume(target) }, { seekPreference.current }, { skipWithHistory(it) }, { sessionMetadata(target, it) }
    ) {
        override fun seekTo(positionMs: Long) { seekPositionWithHistory(player.currentMediaItemIndex, positionMs) }
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) { seekPositionWithHistory(mediaItemIndex, positionMs) }
        // Until the receiver confirms its queue, keep showing the book the phone player still holds (stopped
        // at the handover point) instead of an empty player.
        private val loading get() = target !== localPlayer && target.currentTimeline.isEmpty && localPlayer.mediaItemCount > 0
        override fun getCurrentTimeline(): Timeline = if (loading) localPlayer.currentTimeline else super.getCurrentTimeline()
        override fun getCurrentMediaItemIndex(): Int = if (loading) localPlayer.currentMediaItemIndex else super.getCurrentMediaItemIndex()
        override fun getCurrentPeriodIndex(): Int = if (loading) localPlayer.currentPeriodIndex else super.getCurrentPeriodIndex()
        override fun getCurrentMediaItem(): MediaItem? = if (loading) localPlayer.currentMediaItem else super.getCurrentMediaItem()
        override fun getMediaItemCount(): Int = if (loading) localPlayer.mediaItemCount else super.getMediaItemCount()
        override fun getMediaItemAt(index: Int): MediaItem = if (loading) localPlayer.getMediaItemAt(index) else super.getMediaItemAt(index)
        override fun getMediaMetadata(): MediaMetadata = if (loading) localPlayer.mediaMetadata else super.getMediaMetadata()
        override fun getCurrentPosition(): Long = if (target === localPlayer) playbackPosition() else if (loading) localPlayer.currentPosition else super.getCurrentPosition()
        override fun getContentPosition(): Long = if (target === localPlayer) playbackPosition() else if (loading) localPlayer.contentPosition else super.getContentPosition()
        override fun getDuration(): Long = if (loading) localPlayer.duration else super.getDuration()
        override fun getContentDuration(): Long = if (loading) localPlayer.contentDuration else super.getContentDuration()
        // While casting, the phone player keeps the original items (stopped) so playback can come back to it.
        override fun setMediaItems(mediaItems: List<MediaItem>) = setMediaItems(mediaItems, true)
        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
            if (target === localPlayer) return super.setMediaItems(mediaItems, resetPosition)
            localPlayer.setMediaItems(mediaItems, resetPosition)
            loadCast(target, mediaItems, 0, if (resetPosition) C.TIME_UNSET else target.currentPosition, target.playWhenReady)
        }
        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
            if (target === localPlayer) return super.setMediaItems(mediaItems, startIndex, startPositionMs)
            localPlayer.setMediaItems(mediaItems, startIndex, startPositionMs)
            loadCast(target, mediaItems, startIndex, startPositionMs, target.playWhenReady)
        }
        override fun setMediaItem(mediaItem: MediaItem) = setMediaItems(listOf(mediaItem), true)
        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = setMediaItems(listOf(mediaItem), resetPosition)
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = setMediaItems(listOf(mediaItem), 0, startPositionMs)
        override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
            if (target === localPlayer) return super.addMediaItems(index, mediaItems)
            localPlayer.addMediaItems(index, mediaItems)
            target.addMediaItems(index, mediaItems)
        }
        override fun addMediaItems(mediaItems: List<MediaItem>) = addMediaItems(target.mediaItemCount, mediaItems)
        override fun addMediaItem(mediaItem: MediaItem) = addMediaItems(target.mediaItemCount, listOf(mediaItem))
        override fun addMediaItem(index: Int, mediaItem: MediaItem) = addMediaItems(index, listOf(mediaItem))
        override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) {
            if (target === localPlayer) return super.replaceMediaItems(fromIndex, toIndex, mediaItems)
            localPlayer.replaceMediaItems(fromIndex, toIndex, mediaItems)
            target.replaceMediaItems(fromIndex, toIndex, mediaItems)
        }
        override fun replaceMediaItem(index: Int, mediaItem: MediaItem) = replaceMediaItems(index, index + 1, listOf(mediaItem))
        override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
            if (target !== localPlayer) localPlayer.removeMediaItems(fromIndex, toIndex)
            super.removeMediaItems(fromIndex, toIndex)
        }
        override fun removeMediaItem(index: Int) = removeMediaItems(index, index + 1)
        override fun clearMediaItems() {
            if (target !== localPlayer) localPlayer.clearMediaItems()
            super.clearMediaItems()
        }
    }.also { sessionPlayer = it }
    /**
     * Moves the current book, track, position and play state between the phone and a Cast receiver.
     * The listener is detached first so the handover is not journaled as a pause or seek. Returning to the
     * phone (the session ended or the receiver went away) leaves playback paused rather than suddenly
     * playing from the phone speaker.
     */
    private fun switchTo(target: Player) {
        if (target !== localPlayer && (0 until localPlayer.mediaItemCount).any { !ProtectedOfflinePlayback.canCast(localPlayer.getMediaItemAt(it)) }) {
            localPlayer.pause()
            notifyPlaybackNotice(ProtectedOfflinePlayback.CAST_ERROR)
            app.cast.disconnect()
            return
        }
        val previous = player
        if (previous === target) return
        bookOutputEvidence.clear() // Cast handover or return requires fresh local output evidence.
        saveProgress(checkpoint = true)
        rememberCastPosition()
        val playWhenReady = previous.playWhenReady
        val hasBook = localPlayer.mediaItemCount > 0
        previous.removeListener(playerListener)
        pendingRewind = null
        pendingHistorySeek = null
        if (target === localPlayer) {
            // Without a receiver report, the phone player still holds the position from before casting.
            castPosition?.let { (index, position) -> if (index in 0 until localPlayer.mediaItemCount) localPlayer.seekTo(index, position) }
            localPlayer.playWhenReady = false
            castServer?.stop()
            castServer = null
            castOriginals.clear()
        } else {
            val index = localPlayer.currentMediaItemIndex
            val position = localPlayer.currentPosition.coerceAtLeast(0)
            localPlayer.stop()
            if (hasBook) loadCast(target, (0 until localPlayer.mediaItemCount).map(localPlayer::getMediaItemAt), index, position, playWhenReady)
        }
        castPosition = null
        player = target
        playbackWake.trySend(Unit)
        target.addListener(playerListener)
        app.sleep.attach(ResumeBeforePlayPlayer(target) { prepareResume(target) }, sleepTimerStarted)
        updateSleepContext()
        refreshChapterTimerMessage()
        session?.player = sessionPlayerFor(target)
        if (target === localPlayer && playWhenReady && hasBook) record("Paused", allowIdle = true)
    }
    private fun loadCast(remote: Player, items: List<MediaItem>, startIndex: Int, startPositionMs: Long, playWhenReady: Boolean) {
        if (items.any { !ProtectedOfflinePlayback.canCast(it) }) {
            notifyPlaybackNotice(ProtectedOfflinePlayback.CAST_ERROR)
            remote.pause()
            return
        }
        castPosition = null
        castPausedStartId = if (playWhenReady) null else items.getOrNull(startIndex)?.mediaId
        try {
            remote.setMediaItems(items, startIndex, startPositionMs)
        } finally { castPausedStartId = null }
        remote.playWhenReady = playWhenReady
        remote.prepare()
    }
    private fun rememberCastPosition() {
        val remote = player.takeIf { it !== localPlayer } ?: return
        if (remote.currentMediaItem != null && remote.playbackState != Player.STATE_IDLE)
            castPosition = remote.currentMediaItemIndex to remote.currentPosition.coerceAtLeast(0)
    }
    /** A receiver-playable copy: local files are served over the LAN and every item carries its MIME type. */
    private fun castItem(item: MediaItem): MediaItem {
        check(ProtectedOfflinePlayback.canCast(item)) { ProtectedOfflinePlayback.CAST_ERROR }
        val uri = item.localConfiguration?.uri ?: return item
        val server = castServer ?: CastMediaServer(applicationContext).also { castServer = it }
        val mime = item.localConfiguration?.mimeType ?: castMimeType(uri.lastPathSegment) { contentResolver.getType(uri) }
        val served = if (uri.isLocalFile()) server.urlFor(uri, mime) ?: uri else uri
        val artwork = item.mediaMetadata.artworkUri?.let { art ->
            if (art.isLocalFile()) server.urlFor(art, contentResolver.getType(art) ?: "image/jpeg") else art
        }
        castOriginals[served.toString()] = item
        return item.buildUpon().setUri(served).setMimeType(mime)
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(artwork).build()).build()
    }
    private fun notifyPlaybackNotice(message: String, item: MediaItem? = null) {
        sendAppCustomCommand(ProtectedOfflinePlayback.notice, Bundle().apply {
            putString(ProtectedOfflinePlayback.MESSAGE, message)
            item?.let {
                putString(ProtectedOfflinePlayback.BOOK_ID, it.mediaId.substringBefore('/'))
                it.mediaMetadata.extras?.takeIf { extras -> extras.containsKey(ProtectedOfflinePlayback.START_GENERATION) }?.let { extras ->
                    putLong(ProtectedOfflinePlayback.START_GENERATION, extras.getLong(ProtectedOfflinePlayback.START_GENERATION))
                }
            }
        })
    }
    private fun Uri.isLocalFile() = scheme == "file" || scheme == "content"
    private fun skipWithHistory(deltaMs: Long): Int {
        val id = player.currentMediaItem?.mediaId?.substringBefore('/') ?: return SessionResult.RESULT_ERROR_INVALID_STATE
        return seekWithHistory(HistorySeekRequest(id, if (deltaMs < 0) HistorySeekAction.SKIP_BACK else HistorySeekAction.SKIP_FORWARD, deltaMs = deltaMs))
    }
    private fun skipChapter(forward: Boolean): Int {
        val id = player.currentMediaItem?.mediaId?.substringBefore('/') ?: return SessionResult.RESULT_ERROR_INVALID_STATE
        val chapters = serviceChapters?.takeIf { it.first == id }?.second.orEmpty()
        val track = player.currentMediaItemIndex
        val position = player.currentPosition.coerceAtLeast(0)
        val target = if (chapters.isNotEmpty()) {
            val index = if (forward) ChapterNavigation.nextTarget(chapters, track, position)
                else ChapterNavigation.previousTarget(chapters, track, position)
            val chapter = chapters.getOrNull(index) ?: return SessionResult.RESULT_INFO_SKIPPED
            chapter.trackIndex to chapter.startMs
        } else {
            val index = if (forward) track + 1
                else if (position >= ChapterNavigation.RESTART_THRESHOLD_MS) track else (track - 1).coerceAtLeast(0)
            if (index !in 0 until player.mediaItemCount) return SessionResult.RESULT_INFO_SKIPPED
            index to 0L
        }
        return seekWithHistory(HistorySeekRequest(id, HistorySeekAction.CHAPTER_SELECTED,
            trackIndex = target.first, positionMs = target.second))
    }
    private fun seekPositionWithHistory(track: Int, positionMs: Long) {
        val id = player.currentMediaItem?.mediaId?.substringBefore('/') ?: return
        seekWithHistory(HistorySeekRequest(id, HistorySeekAction.SEEK, trackIndex = track, positionMs = positionMs))
    }
    /** Runs entirely on the MediaSession/player application looper; playWhenReady is never changed. */
    private fun seekWithHistory(request: HistorySeekRequest): Int {
        if (player.currentMediaItem == null || player.isPlayingAd) return SessionResult.RESULT_ERROR_INVALID_STATE
        val id = player.currentMediaItem?.mediaId?.substringBefore('/')
        val current = historyPosition(player.currentMediaItemIndex, playbackPosition())
        val target = request.resolve(id, (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId.substringBefore('/') },
            current, ::trackDuration) ?: return SessionError.ERROR_BAD_VALUE
        rewindTracker.onSeek()
        pauseStore.clear()
        if (target.trackIndex == current.trackIndex && target.positionMs == current.positionMs) return SessionResult.RESULT_INFO_SKIPPED
        val pending = PendingHistorySeek(request, target)
        pendingHistorySeek = pending
        return try {
            player.seekTo(target.trackIndex, target.positionMs)
            SessionResult.RESULT_SUCCESS
        } finally {
            // ExoPlayer's synthetic SEEK event is synchronous, or queued until its current listener
            // dispatch finishes. Expire any ignored seek before another main-loop command can run.
            playerHandler.post { if (pendingHistorySeek === pending) pendingHistorySeek = null }
        }
    }
    private var sleepTimeline: Timeline? = null
    private var sleepChapters: List<AudioChapter>? = null
    private var sleepBookId: String? = null
    private var sleepClock = SleepBookClock(emptyList(), emptyList())
    private fun updateSleepContext(seeking: Boolean = false) {
        val id = player.currentMediaItem?.mediaId?.substringBefore('/')
        val track = player.currentMediaItemIndex
        val timeline = player.currentTimeline
        if (id == null || track !in 0 until timeline.windowCount) {
            app.sleep.updateContext(null, 0, emptyList(), seeking)
            return
        }
        val chapters = serviceChapters?.takeIf { it.first == id }?.second.orEmpty()
        if (sleepTimeline !== timeline || sleepChapters !== chapters || sleepBookId != id) {
            sleepTimeline = timeline; sleepChapters = chapters; sleepBookId = id
            val durations = List(timeline.windowCount) { timeline.getWindow(it, Timeline.Window()).durationMs }
            sleepClock = SleepBookClock(durations, chapters)
        }
        val position = sleepClock.position(track, player.currentPosition)
        app.sleep.updateContext(id.takeIf { position != null }, position ?: 0, sleepClock.chapterEnds, seeking)
        refreshChapterTimerMessage()
    }

    /** Position messages follow Media3's media clock across speed changes, pauses and seeks. */
    private fun refreshChapterTimerMessage() {
        val sleep = app.sleep.state.value
        val target = (sleep.target as? SleepTarget.ChapterEnd)?.takeIf { sleep.remainingSeconds != null }
        val id = player.currentMediaItem?.mediaId?.substringBefore('/')
        val key = if (player === localPlayer && target != null && id != null) id to target.positionMs else null
        val timeline = player.currentTimeline
        if (key != null && chapterTimerMessageKey == key && chapterTimerTimeline === timeline) return
        chapterTimerMessage?.cancel(); chapterTimerMessage = null
        chapterTimerMessageKey = null; chapterTimerTimeline = null
        if (key == null || target == null || id == null) return
        val boundary = sleepClock.boundary(target.positionMs) ?: return
        if (boundary.first !in 0 until timeline.windowCount) return
        val duration = timeline.getWindow(boundary.first, Timeline.Window()).durationMs
        val at = if (duration > 0 && boundary.second == duration) C.TIME_END_OF_SOURCE else boundary.second
        chapterTimerMessageKey = key; chapterTimerTimeline = timeline
        chapterTimerMessage = localPlayer.createMessage { _, _ ->
            if (player === localPlayer && player.currentMediaItem?.mediaId?.substringBefore('/') == id &&
                app.sleep.state.value.target == target && app.sleep.state.value.remainingSeconds != null) {
                timerPauseHistoryPosition = historyPosition(boundary.first, boundary.second, id)
                updateSleepContext()
                if (!app.sleep.reachedChapterBoundary(id, target.positionMs)) timerPauseHistoryPosition = null
            }
        }.setLooper(player.applicationLooper).setPosition(boundary.first, at).setDeleteAfterDelivery(true).send()
    }

    private fun trackDuration(index: Int): Long {
        val timelineDuration = if (index == player.currentMediaItemIndex) player.duration
            else if (index in 0 until player.currentTimeline.windowCount) player.currentTimeline.getWindow(index, Timeline.Window()).durationMs
            else 0
        if (timelineDuration > 0) return timelineDuration
        val id = player.currentMediaItem?.mediaId?.substringBefore('/') ?: return 0
        val storedDuration = serviceTrackDurations?.takeIf { it.first == id }?.second?.getOrNull(index) ?: 0
        if (storedDuration > 0) return storedDuration
        return serviceChapters?.takeIf { it.first == id }?.second
            ?.lastOrNull { it.trackIndex == index }?.endMs?.takeIf { it > 0 } ?: 0
    }

    private fun historyPosition(track: Int, position: Long, id: String? = player.currentMediaItem?.mediaId?.substringBefore('/')): HistoryPosition {
        val chapters = serviceChapters?.takeIf { it.first == id }?.second
        val chapter = chapters?.getOrNull(ChapterNavigation.indexAt(chapters, track, position))?.title.orEmpty()
        return HistoryPosition(track, position.coerceAtLeast(0), chapter)
    }
    /** Selection can keep playWhenReady unchanged, so chapter detection cannot depend on a Started event. */
    private fun loadSelectedBookChapters(bookId: String?) {
        if (chapterBookId == bookId) return
        chapterBookId = bookId
        chapterLoad?.cancel()
        serviceChapters = null
        serviceTrackDurations = null
        val generation = ++chapterLoadGeneration
        if (bookId == null) return
        chapterLoad = scope.launch {
            val book = app.library.dao.book(bookId) ?: return@launch
            if (generation != chapterLoadGeneration || player.currentMediaItem?.mediaId?.substringBefore('/') != bookId) return@launch
            serviceTrackDurations = bookId to book.tracks.map { it.durationMs }
            val chapters = try {
                loadBookChapters(book)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (generation != chapterLoadGeneration || player.currentMediaItem?.mediaId?.substringBefore('/') != bookId) return@launch
            serviceChapters = bookId to chapters
            sessionPlayer?.refreshMetadata()
            updateSleepContext()
        }
    }
    private suspend fun loadBookChapters(book: app.mybooks.data.Book): List<AudioChapter> {
        app.nativeSources.playback(book)?.let { capability ->
            try {
                capability.chapters(book)?.takeIf { it.isNotEmpty() }?.let { return it }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Offline local chapters remain usable. */ }
        }
        return ChapterRepository.get(applicationContext).load(book.acquisitionId,
            book.tracks.mapIndexed { index, track -> ChapterTrack(index, track.uri, track.name, track.durationMs, track.sizeBytes, track.offlinePackage, track.chapters) })
    }
    private fun record(action: String, finished: Boolean = false, before: HistoryPosition? = null,
        after: HistoryPosition? = null, bookId: String? = player.currentMediaItem?.mediaId?.substringBefore('/'),
        explicitSeek: Boolean = false, allowIdle: Boolean = false) {
        val id = bookId ?: return
        val idle = player.playbackState == Player.STATE_IDLE
        if (idle && !explicitSeek && !allowIdle) return
        val generation = history.generation(id) ?: return
        val track = after?.trackIndex ?: player.currentMediaItemIndex
        val position = after?.positionMs ?: playbackPosition()
        val chapters = serviceChapters?.takeIf { it.first == id }?.second
        val chapter = chapters?.getOrNull(ChapterNavigation.indexAt(chapters, track, position))?.title
        journal.trySend(EventSnapshot(id, action, System.currentTimeMillis(), track,
            position, trackDuration(track).takeIf { it > 0 } ?: 0, generation, chapter,
            before ?: historyPosition(track, position, id), finished, persistIdleSeek = idle && explicitSeek,
            explicitSeek = explicitSeek, outputConfirmed = player === localPlayer && (outputClock.isConfirmed(id) || finished && bookOutputEvidence.hasConfirmed(id))))
    }
    private fun saveProgress(checkpoint: Boolean = false, durable: Boolean = false) {
        if (player.playbackState == Player.STATE_ENDED) return
        val item = player.currentMediaItem ?: return
        val id = item.mediaId.substringBefore('/')
        val track = player.currentMediaItemIndex
        val position = playbackPosition()
        // Sample output eligibility on the player looper; seek distances never become listened time.
        val outputConfirmed = player === localPlayer && outputClock.isConfirmed(id) && outputStart?.pending != true
        val at = System.currentTimeMillis()
        val interval = outputClock.sampleInterval(id, outputConfirmed && player.isPlaying,
            android.os.SystemClock.elapsedRealtime(), track, position, at)
        val listenedMs = interval?.listenedMs ?: 0
        val activity = ListeningActivityRepository.get(applicationContext)
        if (interval != null && listenedMs > 0) activity.recordInterval(id, listenedMs, interval.startedAt)
        if (checkpoint && !player.isPlaying) activity.flush()
        val generation = history.generation(id)
        // Preserve the existing local persistence lifetime and ordering for every source.
        // A durable write (service teardown) must outlive [scope], which is cancelled right after.
        if (player.playbackState != Player.STATE_IDLE) (if (durable) history.persistenceScope else scope).launch {
            if (checkpoint) app.library.dao.progress(id, track, position, at)
            else app.library.dao.persistPlayback(id, track, position, at)
        }
        // Native-source durable writes outlive service teardown and cannot revive a removed book.
        if (outputConfirmed && listenedMs > 0 && generation != null) history.persistenceScope.launch {
            if (history.generation(id) == generation) {
                val book = app.library.dao.book(id) ?: return@launch
                runCatching { app.nativeSources.playback(book)?.record(NativePlaybackEvent(id, track, position, listenedMs = listenedMs, eventAt = at,
                    startTrack = interval?.startTrack, startPosition = interval?.startPosition, startedAt = interval?.startedAt)) }
                // Audiobookshelf coalesces listening ticks in memory; a pause/stop/teardown checkpoint persists them now.
                if (checkpoint && book.sourceId == AudiobookshelfRepository.SOURCE_ID) runCatching { app.audiobookshelf.flushProgress() }
            }
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session.takeIf { controllerAccess(controllerInfo).canRouteToSession }
    override fun onTaskRemoved(rootIntent: Intent?) { if (!player.playWhenReady) { saveProgress(checkpoint = true, durable = true); stopSelf() } }
    override fun onDestroy() {
        saveProgress(checkpoint = true, durable = true)
        ListeningActivityRepository.get(applicationContext).flush()
        audioReadiness.cancel(); outputStart = null; requestedOutput = null
        localOutputs?.close(); localOutputs = null
        outputMonitor.close()
        playerHandler.removeCallbacksAndMessages(null)
        pendingHistorySeek = null
        chapterTimerMessage?.cancel(); chapterTimerMessage = null
        app.sleep.detach()
        journal.close()
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release()
        castServer?.stop()
        scope.cancel(); session?.release(); localPlayer.release(); super.onDestroy()
    }
}

/** A final playlist end after real playback, never a restored or merely prepared item. */
internal fun isNaturalBookCompletion(ended: Boolean, trackIndex: Int, trackCount: Int, hasPlayed: Boolean, playWhenReady: Boolean) =
    ended && trackCount > 0 && trackIndex == trackCount - 1 && hasPlayed && playWhenReady

/** Monotonic wall time between confirmed output samples; never derives listening from position. */
internal class ConfirmedOutputClock {
    private var confirmedBook: String? = null
    private var previousSample: Long? = null
    private data class Point(val track: Int, val position: Long, val at: Long)
    data class Interval(val listenedMs: Long, val startTrack: Int, val startPosition: Long, val startedAt: Long)
    private var previousPoint: Point? = null
    fun reset() { confirmedBook = null; previousSample = null; previousPoint = null }
    fun confirm(book: String) { confirmedBook = book; previousSample = null; previousPoint = null }
    fun isConfirmed(book: String) = confirmedBook == book
    fun breakInterval() { previousSample = null; previousPoint = null }
    fun sampleInterval(book: String, playing: Boolean, now: Long, track: Int, position: Long, at: Long): Interval? {
        val previous = previousPoint
        val elapsed = sample(book, playing, now)
        previousPoint = if (playing && isConfirmed(book)) Point(track, position, at) else null
        return if (elapsed > 0 && previous != null) Interval(elapsed, previous.track, previous.position, previous.at) else null
    }
    fun sample(book: String, playing: Boolean, now: Long): Long {
        val previous = previousSample
        previousSample = now.takeIf { playing && isConfirmed(book) }
        return if (previousSample != null && previous != null) (now - previous).coerceIn(0, 5_000) else 0
    }
}

/** Sink epochs may reset just before STATE_ENDED. Completion retains evidence for this local book,
 * independently of the current epoch used to gate position/time. New selections and Cast clear it. */
internal class BookOutputEvidence {
    private var confirmedBook: String? = null
    fun confirm(book: String) { confirmedBook = book }
    fun select(book: String?, newSelection: Boolean = false) {
        if (newSelection || confirmedBook != book) confirmedBook = null
    }
    fun clear() { confirmedBook = null }
    fun hasConfirmed(book: String): Boolean = confirmedBook == book
}

/** Countdown/fade and the brief post-expiry snooze window need a clock even while paused. */
internal fun needsPlaybackClock(isPlaying: Boolean, sleep: SleepState): Boolean =
    isPlaying || (sleep.remainingSeconds != null && sleep.target is SleepTarget.Minutes) || sleep.expired
