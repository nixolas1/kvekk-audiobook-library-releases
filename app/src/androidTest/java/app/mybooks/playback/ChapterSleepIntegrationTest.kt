package app.mybooks.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real Media3 progression and timer callbacks, using generated local tones only. */
@RunWith(AndroidJUnit4::class)
class ChapterSleepIntegrationTest {
    @Test fun staleChapterChoicePreservesRunningDurationAndCurrentChoiceSucceeds() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        withContext(Dispatchers.Main) {
            try {
                app.sleep.updateContext("chapter-choice", 1_000, listOf(60_000))
                app.sleep.start(37)
                val duration = app.sleep.state.value
                assertFalse(app.sleep.startChapterEnd("different-book", 60_000))
                assertEquals(duration, app.sleep.state.value)
                app.sleep.updateContext("chapter-choice", 2_000, emptyList())
                assertFalse(app.sleep.startChapterEnd("chapter-choice", 60_000))
                assertEquals(SleepTarget.Minutes(37), app.sleep.state.value.target)
                app.sleep.updateContext("chapter-choice", 2_000, listOf(90_000))
                assertFalse(app.sleep.startChapterEnd("chapter-choice", 60_000))
                assertEquals(SleepTarget.Minutes(37), app.sleep.state.value.target)
                assertTrue(app.sleep.startChapterEnd("chapter-choice", 90_000))
                assertEquals(SleepTarget.ChapterEnd(90_000), app.sleep.state.value.target)

                val ends = listOf(60_000L, 120_000L, 210_000L, 330_000L)
                val titles = mapOf(
                    60_000L to "Chapter 1",
                    120_000L to "Chapter 2",
                    210_000L to "Chapter 3",
                    330_000L to "Chapter 4",
                )
                app.sleep.updateContext("chapter-choice", 70_000L, ends, chapterTitles = titles)
                assertEquals(listOf(120_000L, 210_000L, 330_000L), app.sleep.state.value.upcomingChapters.map { it.endPositionMs })
                assertTrue(app.sleep.playerState.value.upcomingChapters.isEmpty())
                assertFalse(app.sleep.startChapterEnd("chapter-choice", 60_000L))
                assertFalse(app.sleep.startChapterEnd("chapter-choice", 90_000L))
                assertEquals(SleepTarget.ChapterEnd(90_000), app.sleep.state.value.target)
                assertTrue(app.sleep.startChapterEnd("chapter-choice", 210_000L))
                assertEquals(SleepTarget.ChapterEnd(210_000L), app.sleep.state.value.target)
                assertTrue(app.sleep.startChapterEnd("chapter-choice", 330_000L))
                assertEquals(SleepTarget.ChapterEnd(330_000L), app.sleep.state.value.target)
            } finally { app.sleep.cancel(); app.sleep.updateContext(null, 0, emptyList()) }
        }
    }

    @Test fun chapterTimerPausesPlaybackAndRecordsSessionAndHistory() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val files = (1..2).map { index -> File(app.cacheDir, "sleep-chapter-$index.wav").also { file ->
            instrumentation.context.assets.open("playback-check.wav").use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        } }
        val book = Book(title = "Chapter sleep fixture", tracks = files.mapIndexed { index, file -> AudioTrack(Uri.fromFile(file).toString(), "Chapter ${index + 1}.wav", 4000) })
        app.library.dao.save(book)
        var connection: PlaybackConnection? = null
        var diagnostic: Job? = null
        var observedPlayer: androidx.media3.common.Player? = null
        var observer: androidx.media3.common.Player.Listener? = null
        fun playback() = requireNotNull(connection)
        suspend fun await(label: String, condition: () -> Boolean) {
            try { withTimeout(15_000) { while (!condition()) delay(50) } }
            catch (error: TimeoutCancellationException) { throw AssertionError("$label sleep=${app.sleep.state.value} playback=${connection?.state?.value}", error) }
        }
        val originalSpeed = app.preferences.state.value.playbackSpeed
        try {
            withContext(Dispatchers.Main) {
                app.sleep.setSleepMode(false)
                app.sleep.setSpeed(1.5f)
                connection = PlaybackConnection(app).also { it.play(book) }
            }
            await("playback/chapter loaded") { playback().state.value.playing && app.sleep.state.value.chapterEndPositionMs != null }
            withContext(Dispatchers.Main) {
                val field = SleepController::class.java.getDeclaredField("player").apply { isAccessible = true }
                observedPlayer = requireNotNull(field.get(app.sleep) as? androidx.media3.common.Player)
                observer = object : androidx.media3.common.Player.Listener {
                    override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                        android.util.Log.i("ChapterSleepTest", "event=ready ready=$ready reason=$reason rawTrack=${observedPlayer?.currentMediaItemIndex} rawMs=${observedPlayer?.currentPosition}")
                    }
                    override fun onPositionDiscontinuity(old: androidx.media3.common.Player.PositionInfo, next: androidx.media3.common.Player.PositionInfo, reason: Int) {
                        android.util.Log.i("ChapterSleepTest", "event=position reason=$reason oldTrack=${old.mediaItemIndex} oldMs=${old.positionMs} nextTrack=${next.mediaItemIndex} nextMs=${next.positionMs}")
                    }
                }.also { observedPlayer?.addListener(it) }
            }
            diagnostic = launch {
                repeat(40) {
                    val future = withContext(Dispatchers.Main) {
                        val field = PlaybackConnection::class.java.getDeclaredField("controller").apply { isAccessible = true }
                        val controller = requireNotNull(field.get(playback()) as? androidx.media3.session.MediaController)
                        android.util.Log.i("ChapterSleepTest", "sample rawTrack=${observedPlayer?.currentMediaItemIndex} rawMs=${observedPlayer?.currentPosition} rawReady=${observedPlayer?.playWhenReady} controllerMs=${controller.currentPosition} controllerReady=${controller.playWhenReady}")
                        controller.sendCustomCommand(AudioReadinessCommands.command, android.os.Bundle.EMPTY)
                    }
                    val reply = withContext(Dispatchers.IO) { runCatching { future.get(2, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() }
                    reply?.extras?.let { bundle -> android.util.Log.i("ChapterSleepTest", "sample readinessEpoch=${bundle.getLong(AudioReadinessCommands.EPOCH)} readinessPending=${bundle.getBoolean(AudioReadinessCommands.PENDING)} readinessMs=${bundle.getLong(AudioReadinessCommands.POSITION)}") }
                    delay(100)
                }
            }
            val targetMs = requireNotNull(app.sleep.state.value.chapterEndPositionMs)
            assertEquals("Fixture must arm the first audio-file boundary", 4_000L, targetMs)
            withContext(Dispatchers.Main) { assertTrue("Current chapter target must be accepted", app.sleep.startChapterEnd(book.id, targetMs)) }
            await("timer expired and playback paused") { app.sleep.state.value.expired && !playback().state.value.playing }
            await("timer session recorded") { app.sleep.state.value.lastSession?.bookId == book.id }
            val session = requireNotNull(app.sleep.state.value.lastSession)
            assertTrue(session.endMs >= session.startMs)
            val serviceStoppedMs = withContext(Dispatchers.Main) {
                val field = SleepController::class.java.getDeclaredField("player").apply { isAccessible = true }
                val player = requireNotNull(field.get(app.sleep) as? androidx.media3.common.Player)
                val index = player.currentMediaItemIndex
                val window = androidx.media3.common.Timeline.Window()
                (0 until index).sumOf { player.currentTimeline.getWindow(it, window).durationMs } + player.currentPosition
            }
            android.util.Log.i("ChapterSleepTest", "targetMs=$targetMs sessionEndMs=${session.endMs} serviceStoppedMs=$serviceStoppedMs")
            assertTrue("Service playback exceeded the chapter boundary: $serviceStoppedMs", serviceStoppedMs <= targetMs + 250)
            assertTrue("Service playback stopped before the chapter boundary: $serviceStoppedMs", serviceStoppedMs >= targetMs - 50)
            val stopped = withContext(Dispatchers.Main) {
                // Read the authoritative controller clock: the UI state can still carry its earlier sampled position.
                val field = PlaybackConnection::class.java.getDeclaredField("controller").apply { isAccessible = true }
                val controller = requireNotNull(field.get(playback()) as? androidx.media3.session.MediaController)
                val window = androidx.media3.common.Timeline.Window()
                val firstDuration = controller.currentTimeline.getWindow(0, window).durationMs
                assertEquals("Media3 must confirm the fixture's four-second file", 4_000L, firstDuration)
                val index = controller.currentMediaItemIndex
                val before = (0 until index).sumOf { controller.currentTimeline.getWindow(it, window).durationMs.also { value -> assertTrue(value > 0) } }
                Triple(before + controller.currentPosition, controller.playbackParameters.speed, index)
            }
            val stoppedAbsoluteMs = stopped.first
            android.util.Log.i("ChapterSleepTest", "targetMs=$targetMs sessionEndMs=${session.endMs} stoppedAbsoluteMs=$stoppedAbsoluteMs speed=${stopped.second} track=${stopped.third}")
            assertTrue("Timer session exceeded the chapter boundary by ${session.endMs - targetMs} media ms", session.endMs <= targetMs + 250)
            assertTrue("Timer session stopped before the chapter boundary: ${session.endMs}", session.endMs >= targetMs - 50)
            assertTrue("Media3 playback exceeded the chapter boundary by ${stoppedAbsoluteMs - targetMs} media ms", stoppedAbsoluteMs <= targetMs + 250)
            assertTrue("Media3 playback stopped before the chapter boundary: $stoppedAbsoluteMs", stoppedAbsoluteMs >= targetMs - 50)
            await("timer history recorded") { ListeningHistory.get(app).events.value.any { it.bookId == book.id && it.action == "Stopped by sleep timer" } }
            withContext(Dispatchers.Main) { playback().seekTrack(1, 500) }
            await("seek clears session") { app.sleep.state.value.lastSession == null }
        } finally {
            diagnostic?.cancelAndJoin()
            withContext(Dispatchers.Main) { observer?.let { observedPlayer?.removeListener(it) }; app.sleep.setSpeed(originalSpeed); app.sleep.cancel(); connection?.let { it.stop(); it.release() } }
            app.library.dao.removeBook(book)
            files.forEach(File::delete)
        }
    }

    @Test fun nthChapterTimerCrossesFirstChapterAndPausesAtSecond() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val files = (1..2).map { index -> File(app.cacheDir, "sleep-nth-chapter-$index.wav").also { file ->
            instrumentation.context.assets.open("playback-check.wav").use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        } }
        val book = Book(title = "Nth chapter sleep fixture", tracks = files.mapIndexed { index, file -> AudioTrack(Uri.fromFile(file).toString(), "Chapter ${index + 1}.wav", 4000) })
        app.library.dao.save(book)
        var connection: PlaybackConnection? = null
        var observedPlayer: androidx.media3.common.Player? = null
        var observer: androidx.media3.common.Player.Listener? = null
        val crossedToSecondTrack = java.util.concurrent.atomic.AtomicBoolean(false)
        fun playback() = requireNotNull(connection)
        suspend fun await(label: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
            try { withTimeout(timeoutMs) { while (!condition()) delay(50) } }
            catch (error: TimeoutCancellationException) { throw AssertionError("$label sleep=${app.sleep.state.value} playback=${connection?.state?.value}", error) }
        }
        val originalSpeed = app.preferences.state.value.playbackSpeed
        try {
            withContext(Dispatchers.Main) {
                app.sleep.setSleepMode(false)
                app.sleep.setSpeed(1.5f)
                connection = PlaybackConnection(app).also { it.play(book) }
            }
            await("playback and two chapters loaded") { playback().state.value.playing && app.sleep.state.value.upcomingChapters.size == 2 }
            withContext(Dispatchers.Main) {
                val field = SleepController::class.java.getDeclaredField("player").apply { isAccessible = true }
                observedPlayer = requireNotNull(field.get(app.sleep) as? androidx.media3.common.Player)
                observer = object : androidx.media3.common.Player.Listener {
                    override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                        if (observedPlayer?.currentMediaItemIndex == 1 && observedPlayer?.playWhenReady == true && !app.sleep.state.value.expired) {
                            crossedToSecondTrack.set(true)
                        }
                    }
                    override fun onPositionDiscontinuity(old: androidx.media3.common.Player.PositionInfo, next: androidx.media3.common.Player.PositionInfo, reason: Int) {
                        if (next.mediaItemIndex == 1 && observedPlayer?.playWhenReady == true && !app.sleep.state.value.expired) {
                            crossedToSecondTrack.set(true)
                        }
                    }
                }.also { observedPlayer?.addListener(it) }
            }
            val upcoming = app.sleep.state.value.upcomingChapters
            assertEquals("Fixture must expose both audio-file boundaries", listOf(4_000L, 8_000L), upcoming.map { it.endPositionMs })
            val targetMs = upcoming[1].endPositionMs
            withContext(Dispatchers.Main) { assertTrue("Second chapter target must be accepted", app.sleep.startChapterEnd(book.id, targetMs)) }
            await("playback crossed into second chapter without stopping") {
                crossedToSecondTrack.get() || (playback().state.value.trackIndex == 1 && playback().state.value.playing && !app.sleep.state.value.expired)
            }
            assertFalse("Timer must not expire at first chapter boundary", app.sleep.state.value.expired)
            await("timer expired and playback paused at second chapter") { app.sleep.state.value.expired && !playback().state.value.playing }
            await("timer session recorded") { app.sleep.state.value.lastSession?.bookId == book.id }
            val session = requireNotNull(app.sleep.state.value.lastSession)
            assertTrue(session.endMs >= session.startMs)
            val serviceStoppedMs = withContext(Dispatchers.Main) {
                val player = requireNotNull(observedPlayer)
                val index = player.currentMediaItemIndex
                val window = androidx.media3.common.Timeline.Window()
                (0 until index).sumOf { player.currentTimeline.getWindow(it, window).durationMs } + player.currentPosition
            }
            assertTrue("Service playback exceeded second chapter boundary: $serviceStoppedMs", serviceStoppedMs <= targetMs + 250)
            assertTrue("Service playback stopped before second chapter boundary: $serviceStoppedMs", serviceStoppedMs >= targetMs - 50)
            val stopped = withContext(Dispatchers.Main) {
                val field = PlaybackConnection::class.java.getDeclaredField("controller").apply { isAccessible = true }
                val controller = requireNotNull(field.get(playback()) as? androidx.media3.session.MediaController)
                val window = androidx.media3.common.Timeline.Window()
                val firstDuration = controller.currentTimeline.getWindow(0, window).durationMs
                val secondDuration = controller.currentTimeline.getWindow(1, window).durationMs
                assertEquals("Media3 must confirm the first four-second file", 4_000L, firstDuration)
                assertEquals("Media3 must confirm the second four-second file", 4_000L, secondDuration)
                val index = controller.currentMediaItemIndex
                val before = (0 until index).sumOf { controller.currentTimeline.getWindow(it, window).durationMs.also { value -> assertTrue(value > 0) } }
                Triple(before + controller.currentPosition, controller.playbackParameters.speed, index)
            }
            val stoppedAbsoluteMs = stopped.first
            assertEquals("Playback must stop on the second chapter track", 1, stopped.third)
            assertTrue("Timer session exceeded second chapter boundary by ${session.endMs - targetMs} media ms", session.endMs <= targetMs + 250)
            assertTrue("Timer session stopped before second chapter boundary: ${session.endMs}", session.endMs >= targetMs - 50)
            assertTrue("Media3 playback exceeded second chapter boundary by ${stoppedAbsoluteMs - targetMs} media ms", stoppedAbsoluteMs <= targetMs + 250)
            assertTrue("Media3 playback stopped before second chapter boundary: $stoppedAbsoluteMs", stoppedAbsoluteMs >= targetMs - 50)
        } finally {
            withContext(Dispatchers.Main) { observer?.let { observedPlayer?.removeListener(it) }; app.sleep.setSpeed(originalSpeed); app.sleep.cancel(); connection?.let { it.stop(); it.release() } }
            app.library.dao.removeBook(book)
            files.forEach(File::delete)
        }
    }
}
