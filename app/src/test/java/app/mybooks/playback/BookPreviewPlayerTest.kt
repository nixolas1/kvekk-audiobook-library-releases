package app.mybooks.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookPreviewPlayerTest {
    private val book = CatalogBook("fixture", "sample-1", "A Sample Book", "A. Writer", coverUrl = "https://covers.example/1.jpg")
    private val otherBook = CatalogBook("fixture", "sample-2", "Second Book", "B. Author", coverUrl = "https://covers.example/2.jpg")
    private val createdPlayers = mutableListOf<BookPreviewPlayer>()

    @After fun tearDown() {
        createdPlayers.forEach(BookPreviewPlayer::release)
        createdPlayers.clear()
    }

    private fun newFixture(): Fixture {
        val engines = mutableListOf<FakePreviewEngine>()
        var pauseCalls = 0
        val player = BookPreviewPlayer(
            pauseAudiobook = { pauseCalls++ },
            createEngine = { FakePreviewEngine().also(engines::add) },
            dispatcher = Dispatchers.Unconfined,
        ).also(createdPlayers::add)
        return Fixture(player, engines) { pauseCalls }
    }

    @Test fun activeTracksOnlyLoadingPlayingAndPausedStates() {
        val key = "fixture:sample-1:https://samples.example/1.mp3"
        assertFalse(BookPreviewState().active)
        assertTrue(BookPreviewState(recordingKey = key, loading = true).active)
        assertTrue(BookPreviewState(recordingKey = key, playing = true).active)
        assertTrue(BookPreviewState(recordingKey = key, paused = true).active)
        assertFalse(BookPreviewState(recordingKey = key, error = "Unavailable").active)
        assertFalse(BookPreviewState(recordingKey = key).active)
        assertFalse(BookPreviewState(loading = true).active)
    }

    @Test fun displayMetadataIsCarriedWithTheSampleAndClearsWithStoppedState() {
        val sample = BookPreviewState(recordingKey = "fixture:sample-1", playing = true,
            title = book.title, author = book.author, coverUrl = book.coverUrl, book = book)
        assertTrue(sample.active)
        assertEquals(book.title, sample.title)
        assertEquals(book.author, sample.author)
        assertEquals(book.coverUrl, sample.coverUrl)
        assertEquals(book, sample.book)

        val stopped = BookPreviewState()
        assertFalse(stopped.active)
        assertEquals("", stopped.title)
        assertEquals("", stopped.author)
        assertNull(stopped.coverUrl)
        assertNull(stopped.book)
    }

    @Test fun samplePersistsAcrossOwnerEnterAndLeave() {
        val f = newFixture()
        val parent = Any()
        val child = Any()
        f.player.enter(parent)
        f.player.toggle(parent, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        val engine = f.engines.single()
        engine.ready(durationMs = 45_000L, positionMs = 5_000L)

        assertTrue(f.player.state.value.playing)
        assertEquals(book.title, f.player.state.value.title)

        f.player.enter(child)
        assertEquals("fixture:1", f.player.state.value.recordingKey)
        assertTrue(f.player.state.value.playing)
        assertFalse(engine.released)

        f.player.leave(parent)
        assertEquals("fixture:1", f.player.state.value.recordingKey)
        assertTrue(f.player.state.value.playing)
        assertFalse(engine.released)

        f.player.leave(child)
        assertEquals("fixture:1", f.player.state.value.recordingKey)
        assertTrue(f.player.state.value.playing)
        assertTrue(f.player.state.value.active)
        assertEquals(book, f.player.state.value.book)
        assertFalse(engine.released)
    }

    @Test fun toggleCurrentPausesResumesCallingPauseAudiobookAndCancelsLoading() {
        val f = newFixture()
        val owner = Any()
        f.player.enter(owner)
        f.player.toggle(owner, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        assertEquals(1, f.pauseCalls())
        assertTrue(f.player.state.value.loading)

        // Cancel while loading stops and releases engine.
        f.player.toggleCurrent()
        assertTrue(f.engines.single().released)
        assertEquals(BookPreviewState(), f.player.state.value)

        // Start again and finish buffering, then leave owner so playback lives only in mini-player.
        f.player.toggle(owner, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        assertEquals(2, f.pauseCalls())
        val engine = f.engines.last()
        engine.ready(durationMs = 30_000L)
        f.player.leave(owner)

        f.player.toggleCurrent()
        assertTrue(f.player.state.value.paused)
        assertFalse(f.player.state.value.playing)
        assertTrue(f.player.state.value.active)
        assertEquals(2, f.pauseCalls())
        assertEquals(book.title, f.player.state.value.title)

        f.player.toggleCurrent()
        assertTrue(f.player.state.value.playing)
        assertFalse(f.player.state.value.paused)
        assertEquals(3, f.pauseCalls())
    }

    @Test fun dismissClearsStateMetadataAndReleasesEngine() {
        val f = newFixture()
        val owner = Any()
        f.player.enter(owner)
        f.player.toggle(owner, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        val engine = f.engines.single()
        engine.ready(durationMs = 60_000L)

        f.player.dismiss()
        assertTrue(engine.released)
        assertEquals(BookPreviewState(), f.player.state.value)
        assertFalse(f.player.state.value.active)
    }

    @Test fun setForegroundFalseStopsActiveSampleAndBlocksBackgroundStart() {
        val f = newFixture()
        val owner = Any()
        f.player.enter(owner)
        f.player.toggle(owner, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        val engine = f.engines.single()
        engine.ready(durationMs = 60_000L)

        f.player.setForeground(false)
        assertTrue(engine.released)
        assertEquals(BookPreviewState(), f.player.state.value)

        f.player.toggle(owner, "fixture:2", "https://samples.example/2.mp3", otherBook.title)
        assertEquals(1, f.engines.size)
        assertNull(f.player.state.value.recordingKey)

        f.player.setForeground(true)
        assertNull(f.player.state.value.recordingKey)
    }

    @Test fun replacingActiveSampleReleasesPreviousEngineAndUpdatesMetadata() {
        val f = newFixture()
        val parent = Any()
        val child = Any()
        f.player.enter(parent)
        f.player.toggle(parent, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        val first = f.engines.single()
        first.ready(durationMs = 40_000L)

        f.player.enter(child)
        f.player.toggle(child, "fixture:2", "https://samples.example/2.mp3", otherBook.title, otherBook.author, otherBook.coverUrl, otherBook)
        assertTrue(first.released)
        assertEquals(2, f.engines.size)
        val second = f.engines.last()
        assertEquals("https://samples.example/2.mp3", second.loadedUrl)
        second.ready(durationMs = 50_000L)

        val state = f.player.state.value
        assertEquals("fixture:2", state.recordingKey)
        assertTrue(state.playing)
        assertEquals(otherBook.title, state.title)
        assertEquals(otherBook.author, state.author)
        assertEquals(otherBook.coverUrl, state.coverUrl)
        assertEquals(otherBook, state.book)
    }

    @Test fun stateEndedClearsStateAndReleasesEngine() {
        val f = newFixture()
        val owner = Any()
        f.player.enter(owner)
        f.player.toggle(owner, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        val engine = f.engines.single()
        engine.ready(durationMs = 10_000L)

        engine.finish()
        assertTrue(engine.released)
        assertEquals(BookPreviewState(), f.player.state.value)
    }

    @Test fun invalidUrlStopsPriorSampleAndReportsUnavailableError() {
        val f = newFixture()
        val owner = Any()
        f.player.enter(owner)

        f.player.toggle(owner, "bad:1", "file:///never-play.m4b")
        assertEquals(0, f.engines.size)
        assertEquals(0, f.pauseCalls())
        assertEquals("bad:1", f.player.state.value.recordingKey)
        assertEquals("This audio sample is unavailable.", f.player.state.value.error)
        assertFalse(f.player.state.value.active)

        f.player.toggle(owner, "fixture:1", "https://samples.example/1.mp3", book.title, book.author, book.coverUrl, book)
        val prior = f.engines.single()
        prior.ready(durationMs = 30_000L)
        assertEquals(1, f.pauseCalls())

        f.player.toggle(owner, "bad:2", "http://insecure.example/sample.mp3")
        assertTrue("Prior engine must stop behind an invalid sample error", prior.released)
        assertEquals(1, f.engines.size)
        assertEquals(1, f.pauseCalls())
        assertEquals("bad:2", f.player.state.value.recordingKey)
        assertEquals("This audio sample is unavailable.", f.player.state.value.error)
        assertFalse(f.player.state.value.active)
        assertEquals("", f.player.state.value.title)
        assertNull(f.player.state.value.book)
    }

    private class Fixture(
        val player: BookPreviewPlayer,
        val engines: MutableList<FakePreviewEngine>,
        val pauseCalls: () -> Int,
    )

    private class FakePreviewEngine : PreviewPlaybackEngine {
        private var listener: PreviewPlaybackEngine.Listener? = null
        override var isPlaying: Boolean = false
        override var playWhenReady: Boolean = false
        override var playbackState: Int = Player.STATE_IDLE
        override var duration: Long = C.TIME_UNSET
        override var currentPosition: Long = 0L
        var loadedUrl: String? = null
        var released: Boolean = false

        override fun setListener(listener: PreviewPlaybackEngine.Listener) {
            this.listener = listener
        }

        override fun load(url: String) {
            loadedUrl = url
            playbackState = Player.STATE_BUFFERING
        }

        override fun play() {
            playWhenReady = true
            if (playbackState == Player.STATE_READY) {
                isPlaying = true
                listener?.onIsPlayingChanged(true)
            }
        }

        override fun pause() {
            playWhenReady = false
            isPlaying = false
            listener?.onIsPlayingChanged(false)
        }

        override fun release() {
            released = true
            playWhenReady = false
            isPlaying = false
            playbackState = Player.STATE_IDLE
        }

        fun ready(durationMs: Long = 60_000L, positionMs: Long = 0L) {
            duration = durationMs
            currentPosition = positionMs
            playbackState = Player.STATE_READY
            isPlaying = playWhenReady
            listener?.onPlaybackStateChanged(Player.STATE_READY)
            if (isPlaying) listener?.onIsPlayingChanged(true)
        }

        fun finish() {
            isPlaying = false
            playbackState = Player.STATE_ENDED
            listener?.onPlaybackStateChanged(Player.STATE_ENDED)
        }
    }
}
