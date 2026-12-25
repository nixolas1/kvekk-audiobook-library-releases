@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import app.mybooks.R
import app.mybooks.playback.canCastAudioUri
import app.mybooks.playback.ProtectedOfflinePlayback

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.geometry.Size
import app.mybooks.playback.LastSleepSession
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.platform.LocalContext
import app.mybooks.playback.ChapterNumbering
import app.mybooks.playback.SeekPreference
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.PlayerTime
import app.mybooks.data.ListeningSettings
import app.mybooks.playback.PlaybackConnection
import app.mybooks.playback.HistoryPosition
import app.mybooks.playback.PlaybackState
import app.mybooks.playback.BookPreviewState

/** Whether the player screen should open by itself at launch: only for a restored book, never over an install link or another screen. */
internal fun shouldAutoOpenPlayer(handled: Boolean, restoredBookId: String?, installUrl: String?, otherOpen: Boolean, releaseKey: String? = null): Boolean =
    !handled && restoredBookId != null && installUrl == null && releaseKey == null && !otherOpen

/** Only Media3's terminal state identifies completion, independent of duration rounding. */
internal fun miniPlayerShowsFinished(state: PlaybackState, book: Book?): Boolean =
    book != null && book.id == state.bookId && book.finished && state.ended &&
        !state.playing && !state.loading && state.error == null

@Composable internal fun MiniPlayer(state: PlaybackState, book: Book?, position: () -> Long = { state.positionMs }, onClick: () -> Unit, onToggle: () -> Unit, onRewind: () -> Unit = {}, onCoverBounds: (androidx.compose.ui.geometry.Rect) -> Unit = {}, hideCover: Boolean = false, onContainerBounds: (androidx.compose.ui.geometry.Rect) -> Unit = {}, dragModifier: Modifier = Modifier, onCoverTint: ((Color?) -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val container = colors.miniPlayerContainer
    val content = colors.onSurface
    val accent = colors.primary
    val context = LocalContext.current
    val app = context.applicationContext as AudiobookApp
    val settings by app.preferences.state.collectAsStateWithLifecycle()
    val seekIntervals by remember(context) { SeekPreference.get(context) }.state.collectAsStateWithLifecycle()
    val trackDurations = book?.tracks?.map { it.durationMs }.orEmpty()
    val trackIndex = listenProgress(trackDurations, book?.tracks?.map { it.name }.orEmpty(), state.trackName,
        0, state.durationMs, state.trackIndex).fileIndex ?: state.trackIndex
    val lengths = remember(state.chapters, trackDurations, trackIndex, state.durationMs) {
        fileLengths(state.chapters, trackDurations, trackIndex, state.durationMs)
    }
    val remaining by remember(lengths, trackIndex, state.speed, settings.remainingAtPlaybackSpeed, position) {
        derivedStateOf {
            playerTimeText(PlayerTime.BOOK_REMAINING, 0, null,
                bookClock(lengths, trackIndex, position()), state.speed, settings.remainingAtPlaybackSpeed)
        }
    }
    Surface(onClick = onClick, modifier = dragModifier.onGloballyPositioned { onContainerBounds(it.boundsInRoot()) }, color = container, contentColor = content) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                NaturalCover(book?.title ?: state.title, book?.coverUrl,
                    Modifier.widthIn(max = 56.dp).height(42.dp).graphicsLayer { alpha = if (hideCover) 0f else 1f }.onGloballyPositioned { onCoverBounds(it.boundsInRoot()) }.clearAndSetSemantics { contentDescription = "Current book cover" },
                    maxHeight = 42.dp, onImageLoaded = onCoverTint?.let { callback -> { drawable -> callback(playerArtworkTint(drawable)) } })
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp)
                    Text(if (miniPlayerShowsFinished(state, book)) "Finished" else remaining, modifier = Modifier.testTag("mini-player-caption"),
                        color = content.copy(alpha = .75f), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val (rewindRotation, animateRewind) = rememberSeekRotation(back = true)
                IconButton(onClick = { onRewind(); animateRewind() }, Modifier.size(48.dp)) {
                    Box(Modifier.semantics { contentDescription = "Rewind ${seekIntervals.backSeconds} seconds" }, contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(38.dp).graphicsLayer { rotationZ = rewindRotation.value }) {
                            val inset = 3.dp.toPx()
                            drawArc(content, -140f, 295f, false,
                                topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                                size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
                            drawPath(androidx.compose.ui.graphics.Path().apply {
                                moveTo(size.width * .07f, size.height * .29f)
                                lineTo(size.width * .10f, size.height * .07f)
                                lineTo(size.width * .30f, size.height * .23f)
                                close()
                            }, content)
                        }
                        Text(seekIntervals.backSeconds.toString(), fontSize = 10.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.width(12.dp))
                IconButton(onClick = onToggle, Modifier.size(48.dp)) {
                    Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(content), contentAlignment = Alignment.Center) {
                        CompositionLocalProvider(LocalContentColor provides container) { PlaybackToggleIcon(state.playing, Modifier.size(30.dp), loading = state.loading) }
                    }
                }
            }
            if (state.durationMs > 0) LinearProgressIndicator(progress = { (position().toFloat() / state.durationMs).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(2.dp), color = accent, trackColor = container)
        }
    }
}

internal fun sampleMiniPlayerCaption(state: BookPreviewState): String {
    val detail = previewRemainingTime(state.durationMs, state.positionMs) ?: if (state.loading) "Loading…" else null
    return listOfNotNull(state.author.takeIf { it.isNotBlank() }, detail).joinToString(" · ")
}

@Composable internal fun SampleMiniPlayer(state: BookPreviewState, onClick: () -> Unit, onToggle: () -> Unit, onDismiss: () -> Unit) {
    val container = MaterialTheme.colorScheme.miniPlayerContainer
    val content = MaterialTheme.colorScheme.onSurface
    val caption = sampleMiniPlayerCaption(state)
    Surface(onClick = onClick, color = container, contentColor = content) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                NaturalCover(state.title, state.coverUrl, Modifier.widthIn(max = 56.dp).height(42.dp)
                    .clearAndSetSemantics { contentDescription = "Sample cover" }, maxHeight = 42.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Sample · ${state.title.ifBlank { "Book sample" }}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp)
                    if (caption.isNotEmpty()) Text(caption,
                        modifier = Modifier.testTag("sample-mini-player-caption"), color = content.copy(alpha = .75f),
                        fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onToggle, Modifier.size(48.dp)) {
                    Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(content), contentAlignment = Alignment.Center) {
                        CompositionLocalProvider(LocalContentColor provides container) {
                            PlaybackToggleIcon(state.playing, Modifier.size(30.dp), loading = state.loading)
                        }
                    }
                }
                IconButton(onClick = onDismiss, Modifier.size(48.dp).semantics { contentDescription = "Close sample player" }) {
                    Icon(Icons.Rounded.Close, contentDescription = null)
                }
            }
            if (state.durationMs > 0) LinearProgressIndicator(
                progress = { (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp), color = MaterialTheme.colorScheme.primary, trackColor = container)
        }
    }
}

/** Full-height player: tappable cover, read-only progress, transport, then speed / EQ / sleep. */
@Composable internal fun PlayerPanel(app: AudiobookApp, connection: PlaybackConnection, state: PlaybackState, book: Book?, defaultSleepMinutes: Int, onClose: () -> Unit, onMessage: (String) -> Unit, entranceGate: PlayerEntranceGate? = null, entranceToken: Int = 0, sheetMotion: PlayerEntranceMotion? = null, dragHandle: Modifier = Modifier, onChangeCover: (String) -> Unit = {}, onOpenBookDetails: (Book) -> Unit = {}) {
    // Without the per-second chapter fields, so an idle sleep timer does not recompose the whole panel at 1 Hz; SleepSheet reads the full state.
    val sleep by app.sleep.playerState.collectAsStateWithLifecycle()
    val sound by app.sound.state.collectAsStateWithLifecycle()
    val output by app.sound.output.collectAsStateWithLifecycle()
    val serverState by app.audiobookshelf.state.collectAsStateWithLifecycle()
    val settings by app.preferences.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    var tool by rememberSaveable { mutableIntStateOf(-1) }
    // Keep a draft while visiting EQ, but discard it when playback changes books.
    val sleepDraft = key(book?.id) { rememberSaveableStateHolder() }
    val position = connection.position.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val seekPreference = remember(context) { SeekPreference.get(context) }
    val seekIntervals by seekPreference.state.collectAsStateWithLifecycle()
    val renewalScope = rememberCoroutineScope()
    var renewingOfflineAccess by remember { mutableStateOf(false) }
    var historyOpen by rememberSaveable(state.bookId) { mutableStateOf(false) }
    var bookmarksOpen by rememberSaveable(state.bookId) { mutableStateOf(false) }
    var companionOpen by rememberSaveable(state.bookId) { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    var chapterList by rememberSaveable(state.bookId) { mutableStateOf(false) }
    var timeOptions by rememberSaveable { mutableStateOf(false) }
    var playerSettings by rememberSaveable { mutableStateOf(false) }
    var coverOptions by rememberSaveable(state.bookId) { mutableStateOf(false) }
    val screen = LocalConfiguration.current
    val horizontalPadding = if (screen.screenWidthDp < 360) 16.dp else 24.dp
    val fontScale = LocalDensity.current.fontScale
    // Metadata visibility never changes the artwork's size.
    val coverHeight = (screen.screenHeightDp * .306f /
        fontScale.coerceAtLeast(1f)).coerceIn(119f, 306f).dp
    if (book == null) {
        Text(stringResource(R.string.ui_choose_a_book_from_your_library_to_start_list_c651b0), Modifier.padding(24.dp), color = colors.onSurfaceVariant)
        return
    }
    val trackDurations = remember(book.tracks) { book.tracks.map { it.durationMs } }
    val fileProgress = remember(book.tracks, state.trackName, state.trackIndex, state.durationMs) {
        listenProgress(trackDurations, book.tracks.map { it.name }, state.trackName, 0, state.durationMs, state.trackIndex)
    }
    val lengths = remember(state.chapters, trackDurations, state.trackIndex, state.durationMs) { fileLengths(state.chapters, trackDurations, state.trackIndex, state.durationMs) }
    // Position-dependent facts the layout needs; derivedStateOf recomposes only when the answer changes, not on every tick.
    val chapterKnown by remember(state.chapters, state.currentChapterIndex, state.trackIndex, state.durationMs) {
        derivedStateOf { currentChapter(state.chapters, state.currentChapterIndex, state.trackIndex, position.value, state.durationMs) != null }
    }
    val previousTarget by remember(state.chapters, state.currentChapterIndex, state.trackIndex, state.durationMs) {
        derivedStateOf { currentChapter(state.chapters, state.currentChapterIndex, state.trackIndex, position.value, state.durationMs)?.let(::previousChapterTarget) }
    }
    val nextAvailable by remember(state.chapters, state.currentChapterIndex, state.trackIndex, state.durationMs) {
        derivedStateOf { currentChapter(state.chapters, state.currentChapterIndex, state.trackIndex, position.value, state.durationMs)?.let(::hasNextChapter) == true }
    }
    val motion = sheetMotion ?: remember(book.id, entranceToken) {
        PlayerEntranceMotion(entranceGate?.pending(entranceToken) == true, PlayerMotionPreview.variant)
    }
    var artworkReady by remember(book.id, book.coverUrl) { mutableStateOf(book.coverUrl.isNullOrBlank()) }
    LaunchedEffect(motion) {
        entranceGate?.consume(entranceToken)
        if (sheetMotion == null && motion.animate) motion.controls.animateTo(340f, tween(340, easing = androidx.compose.animation.core.LinearEasing))
    }
    LaunchedEffect(motion, artworkReady) {
        if (sheetMotion == null && motion.animate && artworkReady) motion.cover.animateTo(340f, tween(340, easing = androidx.compose.animation.core.LinearEasing))
    }
    var coverFeedback by remember(book.id) { mutableStateOf<Boolean?>(null) }
    var coverTap by remember(book.id) { mutableIntStateOf(0) }
    val coverFeedbackAlpha = remember(book.id) { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(coverTap) {
        if (coverTap > 0) {
            // A new tap interrupts from the current opacity instead of flashing or delaying playback.
            coverFeedbackAlpha.animateTo(0f, androidx.compose.animation.core.keyframes {
                durationMillis = 560
                coverFeedbackAlpha.value at 0 using androidx.compose.animation.core.LinearOutSlowInEasing
                1f at 120
                1f at 380 using androidx.compose.animation.core.FastOutLinearInEasing
                0f at 560
            })
            coverFeedback = null
        }
    }
    val artwork: @Composable (Modifier, Boolean) -> Unit = { artModifier, interactive ->
        PlayerArtwork(book.title, book.coverUrl, coverHeight, artModifier.then(if (interactive) Modifier.playerCoverActions(enabled = motion.progress?.invoke()?.let { it >= .95f } != false, onChangeCover = { coverOptions = true }, onToggle = { coverFeedback = state.playing || state.loading; coverTap++; connection.toggle() }).semantics { customActions = listOf(CustomAccessibilityAction("Cover options") { coverOptions = true; true }); contentDescription = if (state.loading) "Cancel loading from cover" else if (state.playing) "Pause from cover" else "Play from cover" } else Modifier), onReady = { artworkReady = true }, motion = sheetMotion) {
                        BookProgressBar(lengths, state.trackIndex, position, motion.progress?.invoke() ?: 1f)
                        coverFeedback?.let { playing ->
                            Surface(Modifier.align(Alignment.Center).size(72.dp).graphicsLayer {
                                alpha = coverFeedbackAlpha.value
                                val scale = .92f + .08f * coverFeedbackAlpha.value
                                scaleX = scale; scaleY = scale
                            }, shape = RoundedCornerShape(36.dp), color = Color.Black.copy(alpha = .6f), contentColor = Color.White) {
                                Box(contentAlignment = Alignment.Center) { PlaybackToggleIcon(playing, Modifier.size(42.dp)) }
                            }
                        }
                    }
    }
    var panelTop by remember { mutableFloatStateOf(0f) }
    val hasChapters = state.chapters.isNotEmpty()
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned {
        panelTop = it.positionInRoot().y - motion.sheetOffset
    }) {
        // Equal gaps center artwork between the toolbar and bottom controls; overflow remains scrollable.
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(start = horizontalPadding, end = horizontalPadding, bottom = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().playerControlsEntrance(motion).then(dragHandle).testTag("player-toolbar"), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Close player") }
                Spacer(Modifier.weight(1f))
                CastButton(app.cast, connection = connection, output = output, blockedMessage = if (book.tracks.any { !canCastAudioUri(it.uri) })
                    ProtectedOfflinePlayback.CAST_ERROR else null, onBlocked = onMessage)
                IconButton(onClick = { bookmarksOpen = true }) { Icon(Icons.Rounded.Bookmark, "Bookmarks") }
                Box {
                    IconButton(onClick = { overflowOpen = true }, modifier = Modifier.testTag("player-overflow")) {
                        Icon(Icons.Rounded.MoreVert, "More player options")
                    }
                    DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Title Details") },
                            leadingIcon = { Icon(Icons.Rounded.Info, null) },
                            onClick = { overflowOpen = false; onOpenBookDetails(book) },
                        )
                        CompanionPlayerMenuItem { overflowOpen = false; companionOpen = true }
                        DropdownMenuItem(
                            text = { Text("Listening history") },
                            leadingIcon = { Icon(Icons.Rounded.History, null) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = { overflowOpen = false; historyOpen = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Player settings") },
                            leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = { overflowOpen = false; playerSettings = true },
                        )
                    }
                }
            }
                val mapping = serverState.mappings.firstOrNull { it.bookId == book.id }
                val originServer = (serverState.knownConnections + listOfNotNull(serverState.connection)).firstOrNull {
                    it.id == mapping?.connectionId && it.accountId == mapping?.accountId && it.libraryId == mapping?.libraryId
                }?.libraryName
                playbackOrigin(book, state.trackIndex, originServer)?.let { origin ->
                    Text(origin,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("player-origin"),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.fillMaxWidth().testTag("player-artwork-block"), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (sheetMotion == null) artwork(Modifier.playerCoverEntrance(motion), true)
                    else artwork(Modifier.onGloballyPositioned { coordinates ->
                        val point = coordinates.positionInRoot()
                        val slide = motion.sheetOffset
                        val bounds = androidx.compose.ui.geometry.Rect(point.x, point.y - slide,
                            point.x + coordinates.size.width, point.y - slide + coordinates.size.height)
                        if (motion.fullBounds != bounds) motion.fullBounds = bounds
                    }.graphicsLayer { alpha = 0f }.clearAndSetSemantics {}, false)

                    if (!settings.hideNowPlayingMetadata) {
                        Spacer(Modifier.height(16.dp))
                        Text(book.title, Modifier.playerTitleEntrance(motion), textAlign = TextAlign.Center, fontFamily = FontFamily.Serif, fontSize = 24.sp, lineHeight = 30.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(book.author, Modifier.padding(top = 2.dp).playerTitleEntrance(motion), color = colors.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().playerControlsEntrance(motion).testTag("player-playback-controls"), horizontalAlignment = Alignment.CenterHorizontally) {
                // Reserve the chapter/file slot while metadata loads so transport and artwork do not settle twice.
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).playerTimeEntrance(motion), contentAlignment = Alignment.CenterStart) {
                    when {
                        hasChapters -> ChapterHeader(chapterTitle(state.chapters, state.currentChapterIndex)) { chapterList = true }
                        state.chaptersLoading -> Text(stringResource(R.string.ui_looking_for_chapters_45798a), color = colors.onSurfaceVariant, fontSize = 12.sp)
                        fileProgress.fileCount > 1 -> Text(
                            joinMeta(fileProgress.fileIndex?.let { "File ${it + 1} of ${fileProgress.fileCount}" } ?: "${fileProgress.fileCount} files", state.trackName.takeIf { it.isNotBlank() }),
                            color = colors.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                Spacer(Modifier.height(12.dp))
                PlayerScrubber(connection, state, book, position, lengths, settings, motion, sleep.lastSession?.takeIf { it.bookId == book.id }, sleep.target, sleep.remainingSeconds.takeUnless { sleep.expired }) { timeOptions = true }
                Spacer(Modifier.height(4.dp + with(LocalDensity.current) { 6f.toDp() }))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    if (hasChapters || book.tracks.size > 1) Box(Modifier.playerSideEntrance(motion, left = true)) {
                    if (hasChapters) {
                        val target = previousTarget
                        ChapterSkipButton(true, "Previous chapter", 48.dp, 28.dp, enabled = target != null) { target?.let(connection::seekChapter) }
                    } else if (book.tracks.size > 1) ChapterSkipButton(true, "Previous file", 48.dp, 30.dp, onClick = connection::previous)
                    }
                    Box(Modifier.playerSideEntrance(motion, left = true)) {
                    IntervalButton(seekIntervals.backSeconds, back = true) { connection.skip(-seekPreference.current.backSeconds * 1000L) }
                    }
                    FilledIconButton(onClick = connection::toggle, Modifier.size(76.dp)) { PlaybackToggleIcon(state.playing, Modifier.size(46.dp), loading = state.loading) }
                    Box(Modifier.playerSideEntrance(motion, left = false)) {
                    IntervalButton(seekIntervals.forwardSeconds, back = false) { connection.skip(seekPreference.current.forwardSeconds * 1000L) }
                    }
                    if (hasChapters || book.tracks.size > 1) Box(Modifier.playerSideEntrance(motion, left = false)) {
                    if (hasChapters) ChapterSkipButton(false, "Next chapter", 48.dp, 28.dp, enabled = nextAvailable, onClick = connection::nextChapter)
                    else if (book.tracks.size > 1) ChapterSkipButton(false, "Next file", 48.dp, 30.dp, onClick = connection::next)
                    }
                }

                Spacer(Modifier.height(32.dp))
                val timerActive = sleep.remainingSeconds != null
                val speedActive = kotlin.math.abs(state.speed - 1f) > .01f
                val soundActive = sound.loudnessLevel > 0 || (sound.enabled && sound.gainsDb.any { kotlin.math.abs(it) > .01f }) ||
                    kotlin.math.abs(sound.pitchSemitones) > .01f || kotlin.math.abs(sound.balance) > .01f
                Row(Modifier.fillMaxWidth().playerTimeEntrance(motion), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolTab(Icons.Rounded.Speed, if (sleep.sleepActive) "Sleep pace" else speedLabel(state.speed), "Playback speed", tool == 0, Modifier.weight(1f), active = speedActive) { tool = if (tool == 0) -1 else 0 }
                    ToolTab(Icons.Rounded.Bedtime, if (timerActive) (if (sleep.target is app.mybooks.playback.SleepTarget.ChapterEnd) "End of chapter · " else "") + clock(sleep.remainingSeconds!! * 1000) else "Sleep", "Sleep timer", tool == 1, Modifier.weight(1f), active = timerActive) { tool = if (tool == 1) -1 else 1 }
                    ToolTab(Icons.Rounded.Equalizer, "EQ", "Equalizer", tool == 2, Modifier.weight(1f), active = soundActive) { tool = if (tool == 2) -1 else 2 }
                }
            }
        }
        if (sheetMotion != null && motion.fullBounds != null) {
            Box(Modifier.fillMaxWidth().padding(horizontal = horizontalPadding).offset { androidx.compose.ui.unit.IntOffset(0,
                (motion.fullBounds!!.top - panelTop).toInt()) }) {
                artwork(Modifier.playerCoverEntrance(motion).then(dragHandle), true)
            }
        }
        if (coverOptions) PlayerCoverOptionsDialog(settings.hideNowPlayingMetadata,
            onDismiss = { coverOptions = false },
            onChangeCover = { coverOptions = false; onChangeCover(book.id) },
            onToggleMetadata = {
                app.preferences.update(app.preferences.state.value.copy(hideNowPlayingMetadata = !app.preferences.state.value.hideNowPlayingMetadata))
                coverOptions = false
            })
        if (tool == 0) PlaybackSpeedSheet(state.speed, sleep.sleepActive, app.sleep::setSpeed,
            onOpenSleep = { tool = 1 }, onDismiss = { tool = -1 })
        if (tool == 1) sleepDraft.SaveableStateProvider(book.id) { SleepSheet(app.sleep.state.collectAsStateWithLifecycle().value, defaultSleepMinutes, app.sleep::start, app.sleep::snooze,
            app.sleep::cancel, app.sleep::setSleepMode, onDismiss = { tool = -1; sleepDraft.removeState(book.id) },
            sleepSpeed = settings.sleepSpeed, sleepPitch = settings.sleepPitch, onOpenSleepEq = { tool = 3 }, onChapterEnd = { end -> app.sleep.startChapterEnd(book.id, end) },
            onReturnToStart = sleep.lastSession?.takeIf { it.bookId == book.id }?.let { session -> sleepReturnPosition(lengths, session.startMs)?.let { target ->
                { connection.seekTrack(target.first, target.second) }
            } })
        }
        if (tool == 3) SleepModeEqSheet(settings, app.preferences::update, onDismiss = { tool = 1 })
        if (historyOpen) ListeningHistorySheet(book, current = HistoryPosition(state.trackIndex, position.value, state.chapters.getOrNull(state.currentChapterIndex)?.title.orEmpty()), chapters = state.chapters, onReturn = { event ->
            connection.returnToHistory(event)
            historyOpen = false
        }, onDismiss = { historyOpen = false }, sleepSession = sleep.lastSession?.takeIf { it.bookId == book.id },
            onSleepReturn = { session -> sleepReturnPosition(lengths, session.startMs)?.let { connection.seekTrack(it.first, it.second) }; historyOpen = false }, playing = state.playing)
        if (bookmarksOpen) BookmarksSheet(book, connection) { bookmarksOpen = false }
        if (playerSettings) PlayerPreferencesSheet(settings, app.preferences::update,
            onTimeDisplay = { playerSettings = false; timeOptions = true }, onDismiss = { playerSettings = false },
            renewingOfflineAccess = renewingOfflineAccess,
            onRenewOfflineAccess = if (book.tracks.any { app.audibleOffline.owns(it.uri) }) ({
                renewingOfflineAccess = true
                renewalScope.launch {
                    try {
                        if (connection.renewOfflineAccess(book.id)) onMessage("Offline access renewed. Playback remains paused.")
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { onMessage("Could not renew offline access. Check your connection and Audible sign-in, then retry.") }
                    finally { renewingOfflineAccess = false }
                }
            }) else null)
        if (timeOptions) PlayerTimesSheet(settings, app.preferences::update) { timeOptions = false }
        if (tool == 2) EqualizerSheet(sound, app.sound, sleep.sleepActive) { tool = -1 }
        if (chapterList && hasChapters) ChapterSheet(chapterRows(state.chapters, lengths), state.currentChapterIndex.takeIf { chapterKnown }, book.tracks.size > 1, { chapterList = false }, onSelect = { connection.seekChapter(it); chapterList = false }, numbering = state.chapterNumbering, onNumberingChange = connection::setChapterNumbering)
        if (companionOpen) CompanionPlayerViewer(app, book, state.chapters.map { it.title }, chapterTitle(state.chapters, state.currentChapterIndex), state.currentChapterIndex, onDismiss = { companionOpen = false })
    }
}

/** Use the recording's actual artwork shape, with an equal height budget for square and portrait covers. */
@Composable private fun PlayerArtwork(title: String, url: String?, maxHeight: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier, onReady: () -> Unit = {}, motion: PlayerEntranceMotion? = null, progress: @Composable BoxScope.() -> Unit) {
    var ratio by remember(url) { mutableFloatStateOf(.75f) }
    var failed by remember(url) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * ratio)
        val height = width / ratio
        val expansion = motion?.progress?.invoke() ?: 1f
        val miniScale = motion?.miniBounds?.height?.let { miniHeight ->
            motion.fullBounds?.height?.takeIf { it > 0f }?.let { miniHeight / it }
        } ?: 1f
        val scale = miniScale + (1f - miniScale) * playerArtworkExpansion(expansion)
        val radius = ((8f + 2f * expansion) / scale.coerceAtLeast(.01f)).dp
        val shape = RoundedCornerShape(radius)
        Box(modifier.width(width).height(height).shadow(12.dp * expansion, shape).clip(shape)) {
            Cover(title, null, Modifier.fillMaxSize().clearAndSetSemantics {}, elevated = true)
            if (!url.isNullOrBlank() && !failed) AsyncImage(
                model = url, contentDescription = "$title cover", contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(), onError = { failed = true; onReady() },
                onSuccess = { loaded ->
                    onReady()
                    val image = loaded.result.drawable
                    if (image.intrinsicWidth > 0 && image.intrinsicHeight > 0) {
                        ratio = (image.intrinsicWidth.toFloat() / image.intrinsicHeight).coerceIn(.4f, 2f)
                    }
                })
            progress()
        }
    }
}

/** Position-driven part of the player: only this subtree recomposes on each playback tick. */
@Composable private fun PlayerScrubber(connection: PlaybackConnection, state: PlaybackState, book: Book, position: State<Long>, lengths: List<Long?>, settings: ListeningSettings, motion: PlayerEntranceMotion, sleepSession: LastSleepSession?, sleepTarget: app.mybooks.playback.SleepTarget?, sleepRemainingSeconds: Long?, onTimeOptions: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val positionMs = position.value
    val trackDurations = remember(book.tracks) { book.tracks.map { it.durationMs } }
    val progress = remember(book.tracks, trackDurations, state.trackName, state.trackIndex, positionMs, state.durationMs) {
        listenProgress(trackDurations, book.tracks.map { it.name }, state.trackName, positionMs, state.durationMs, state.trackIndex)
    }
    val chapter = remember(state.chapters, state.currentChapterIndex, state.trackIndex, positionMs, state.durationMs) {
        currentChapter(state.chapters, state.currentChapterIndex, state.trackIndex, positionMs, state.durationMs)
    }
    var scrubPosition by remember(state.bookId, state.trackIndex) { mutableStateOf<Float?>(null) }
    var scrubChapter by remember(state.bookId, state.trackIndex) { mutableStateOf<ChapterView?>(null) }
    val displayedChapter = if (scrubPosition != null) scrubChapter else chapter
    Column(Modifier.fillMaxWidth()) {
        // With a known chapter, progress spans that chapter; otherwise it spans the current file.
        val chapterSpan = displayedChapter?.durationMs
        val scope = if (displayedChapter != null && chapterSpan != null) "Chapter" else null
        val total = (if (scope != null) chapterSpan!! else progress.fileTotalMs).coerceAtLeast(1).toFloat()
        val elapsedNow = if (scope != null) displayedChapter!!.elapsedMs else progress.fileElapsedMs
        val known = if (scope != null) chapterSpan!! else progress.fileTotalMs
        val shown = (scrubPosition ?: elapsedNow.toFloat()).coerceIn(0f, total)
        val shownMs = shown.toLong()
        val previewPosition = scrubberSeekPosition(shownMs, if (scope != null) displayedChapter else null, known)
        val bookTime = bookClock(lengths, state.trackIndex, previewPosition)
        Row(Modifier.fillMaxWidth().playerTimeEntrance(motion).heightIn(min = 36.dp).clickable(onClick = onTimeOptions)
            .semantics { contentDescription = "Configure time display" }.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            listOf(settings.leftTime, settings.middleTime, settings.rightTime).forEachIndexed { index, kind ->
                Text(playerTimeText(kind, shownMs, known.takeIf { it > 0 }, bookTime, state.speed, settings.remainingAtPlaybackSpeed),
                    Modifier.weight(if (index == 1) 1.5f else 1f), color = if (index == 1) colors.onSurfaceVariant else colors.onSurface,
                    fontSize = if (index == 1) 12.sp else 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = when (index) { 0 -> TextAlign.Start; 1 -> TextAlign.Center; else -> TextAlign.End })
            }
        }

        Slider(value = shown, onValueChange = {
            if (scrubPosition == null) scrubChapter = chapter
            scrubPosition = it
        },
            onValueChangeFinished = {
                scrubPosition?.let { draft ->
                    connection.seek(scrubberSeekPosition(draft.toLong(), if (scope != null) displayedChapter else null, known))
                }
                scrubPosition = null
            }, valueRange = 0f..total, enabled = state.seekable && known > 0,
            track = { slider ->
                val absoluteFileStart = bookClock(lengths, state.trackIndex, 0).elapsedMs
                val viewStart = absoluteFileStart?.plus(if (scope != null) displayedChapter!!.startMs else 0)
                // An armed timer fades the track ahead of the thumb toward its projected stop; an ended one fades what was played.
                val stop = sleepStopMark(sleepStopPositionMs(sleepTarget, sleepRemainingSeconds, bookClock(lengths, state.trackIndex, positionMs).elapsedMs, state.speed),
                    viewStart, elapsedNow, total.toLong(), sleepRecoveryMs(state.speed))
                val dotColor = colors.onSurface
                val trackModifier = Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                    drawContent()
                    val session = sleepSession
                    if (stop != null) {
                        val from = size.width * stop.from
                        val to = size.width * stop.to
                        val right = minOf(to, size.width)
                        if (right > from) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .85f)), startX = from, endX = to),
                            topLeft = Offset(from, 0f), size = Size(right - from, size.height), blendMode = BlendMode.DstOut)
                        // The far side starts as faded as the stop and returns to full opacity over the next minute of listening.
                        val recover = size.width * stop.recoverTo
                        if (stop.stopVisible && recover > to) drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .85f), Color.Transparent), startX = to, endX = recover),
                            topLeft = Offset(to, 0f), size = Size(minOf(recover, size.width) - to, size.height), blendMode = BlendMode.DstOut)
                        if (stop.stopVisible) drawCircle(dotColor, radius = 2.5.dp.toPx(), center = Offset(to.coerceAtMost(size.width - 4.dp.toPx()), size.height / 2))
                    } else if (session != null && viewStart != null && session.endMs > session.startMs) {
                        val start = ((session.startMs - viewStart).toFloat() / total) * size.width
                        val end = ((session.endMs - viewStart).toFloat() / total) * size.width
                        val left = start.coerceAtLeast(0f)
                        val right = minOf(end, size.width * shown / total, size.width)
                        if (right > left) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .85f)), startX = start, endX = end),
                            topLeft = Offset(left, 0f), size = Size(right - left, size.height), blendMode = BlendMode.DstOut)
                    }
                }
                // An active stop mark draws its own terminal dot; Material's standard one would sit beside it.
                if (stop != null) SliderDefaults.Track(slider, modifier = trackModifier, drawStopIndicator = null)
                else SliderDefaults.Track(slider, modifier = trackModifier)
            },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = if (scope != null) "Chapter progress" else "Playback position"
                stateDescription = "${clock(shownMs)} of ${clock(known)}"
            })
    }
}

/** One-tap chapter picker; long titles remain readable in the full chapter list. */
@Composable private fun ChapterHeader(title: String, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = title.ifBlank { "Chapters" }
    Surface(onClick = onOpen, Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Chapters, $label" },
        shape = RoundedCornerShape(14.dp), color = colors.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.List, null, tint = colors.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
        }
    }
}

@Composable internal fun ChapterSheet(rows: List<ChapterRow>, current: Int?, multiFile: Boolean, onDismiss: () -> Unit, onSelect: (Int) -> Unit) =
    ChapterSheet(rows, current, multiFile, onDismiss, ChapterNumbering(), null, onSelect)

@Composable internal fun ChapterSheet(rows: List<ChapterRow>, current: Int?, multiFile: Boolean, onDismiss: () -> Unit, numbering: ChapterNumbering, onNumberingChange: ((ChapterNumbering) -> Unit)?, onSelect: (Int) -> Unit) {
    var numberingOpen by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val initialRow = rows.indexOfFirst { it.index == current }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initialRow)
    val sheetHeight = LocalConfiguration.current.screenHeightDp.dp * .8f
    SheetSystemBars()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        dragHandle = {
            Column(Modifier.fillMaxWidth().testTag("chapter-sheet-header")) {
                Box(Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
                    Surface(Modifier.size(32.dp, 4.dp), shape = RoundedCornerShape(2.dp), color = colors.onSurfaceVariant.copy(alpha = .4f)) {}
                }
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ui_chapters_983137), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = onDismiss, modifier = Modifier.semantics { contentDescription = "Close chapters" }) {
                        Icon(Icons.Rounded.Close, null)
                    }
                }
                HorizontalDivider()
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = sheetHeight)) {
            if (onNumberingChange != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { numberingOpen = !numberingOpen }
                        .semantics { stateDescription = if (numberingOpen) "Expanded" else "Collapsed" },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Chapter numbering", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        Icon(if (numberingOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    }
                    if (numberingOpen) {
                        Text("Number Chapter 1 after these entries. Zero keeps source numbering and named chapters.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Intro chapters", Modifier.weight(1f))
                            IconButton({ onNumberingChange(numbering.copy(introCount = numbering.introCount - 1)) },
                                enabled = numbering.introCount > 0, modifier = Modifier.size(48.dp).semantics { contentDescription = "Fewer intro chapters" }) { Icon(Icons.Rounded.Remove, null) }
                            Text("${numbering.introCount}", Modifier.widthIn(min = 24.dp), textAlign = TextAlign.Center)
                            IconButton({ onNumberingChange(numbering.copy(introCount = numbering.introCount + 1)) },
                                enabled = numbering.introCount < rows.size - 1, modifier = Modifier.size(48.dp).semantics { contentDescription = "More intro chapters" }) { Icon(Icons.Rounded.Add, null) }
                        }
                    }
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("chapter-sheet-list"), list,
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                itemsIndexed(rows, key = { _, r -> r.index }) { _, r ->
                    val isCurrent = r.index == current
                    val start = r.bookStartMs?.let { clock(it) } ?: joinMeta(if (multiFile) "File ${r.trackIndex + 1}" else null, clock(r.startMs))
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onSelect(r.index) }
                        .semantics(mergeDescendants = true) { selected = isCurrent; if (isCurrent) stateDescription = "Current chapter" }
                        .padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(numbering.gutter(r.index), Modifier.width(36.dp), color = if (isCurrent) colors.primary else colors.onSurfaceVariant, fontSize = 14.sp)
                        Column(Modifier.weight(1f)) {
                            Text(r.title, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (isCurrent) colors.primary else colors.onSurface, fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal)
                            Text(joinMeta("Starts $start", r.durationMs?.let { clock(it) }), color = colors.onSurfaceVariant, fontSize = 12.sp)
                        }
                        if (isCurrent) Icon(Icons.Rounded.GraphicEq, null, tint = colors.primary)
                    }
                }
            }
        }
    }
}

@Composable private fun ToolTab(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, description: String, open: Boolean, modifier: Modifier, active: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (active) colors.primary else colors.onSurfaceVariant
    val iconScale by animateFloatAsState(if (open) 1.12f else 1f, tween(180), label = "Player tool")
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = "$description, $label"; stateDescription = "${if (active) "Active" else "Inactive"}, ${if (open) "Expanded" else "Collapsed"}" },
        shape = RoundedCornerShape(12.dp), color = Color.Transparent) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp).graphicsLayer { scaleX = iconScale; scaleY = iconScale })
            Text(label, color = colors.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun IntervalButton(seconds: Int, back: Boolean, onClick: () -> Unit) {
    val (rotation, animateSeek) = rememberSeekRotation(back)
    IconButton(onClick = { onClick(); animateSeek() }, Modifier.size(56.dp).semantics { contentDescription = "${if (back) "Back" else "Forward"} $seconds seconds" }) {
        val tint = MaterialTheme.colorScheme.onSurface
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = rotation.value; scaleX = if (back) 1f else -1f }) {
                val stroke = size.width * .075f
                drawArc(tint, 225f, 295f, false, topLeft = Offset(size.width * .12f, size.height * .12f), size = androidx.compose.ui.geometry.Size(size.width * .76f, size.height * .76f), style = Stroke(stroke, cap = StrokeCap.Round))
                val arrow = Path().apply { moveTo(size.width * .14f, size.height * .11f); lineTo(size.width * .14f, size.height * .35f); lineTo(size.width * .37f, size.height * .29f); close() }
                drawPath(arrow, tint)
            }
            Text(seconds.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable internal fun PlayerCoverOptionsDialog(hideMetadata: Boolean, onDismiss: () -> Unit,
    onChangeCover: () -> Unit, onToggleMetadata: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Cover options") },
        text = { Column {
            TextButton(onClick = onChangeCover, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Change cover") }
            TextButton(onClick = onToggleMetadata, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (hideMetadata) "Show title and author" else "Hide title and author")
            }
            Text("Title and author visibility applies to all books.", style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
