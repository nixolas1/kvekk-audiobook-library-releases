package app.mybooks.downloads

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicInteger

class LibbyConversionTest {
    @Test fun independentPartProbesAreBoundedAndKeepOriginalOrder() = runBlocking {
        val started = Channel<Int>(Channel.UNLIMITED)
        val release = List(6) { CompletableDeferred<Unit>() }
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val result = async {
            LibbyAudioConverter.probePartsInOrder((0..5).toList()) { index ->
                val running = active.incrementAndGet()
                maximum.updateAndGet { maxOf(it, running) }
                started.send(index)
                try { release[index].await(); "part-$index" } finally { active.decrementAndGet() }
            }
        }
        repeat(3) { pair ->
            val first = started.receive()
            val second = started.receive()
            assertEquals(setOf(pair * 2, pair * 2 + 1), setOf(first, second))
            assertTrue(started.tryReceive().isFailure)
            // Finish the later input first without changing the returned part order.
            release[maxOf(first, second)].complete(Unit)
            release[minOf(first, second)].complete(Unit)
        }
        assertEquals((0..5).map { "part-$it" }, result.await())
        assertEquals(2, maximum.get())
        assertEquals(0, active.get())
    }

    @Test fun cancellingPartProbesAwaitsBothActiveWorkersAndSkipsQueuedParts() = runBlocking {
        val started = Channel<Int>(Channel.UNLIMITED)
        val finished = AtomicInteger()
        val conversion = launch {
            LibbyAudioConverter.probePartsInOrder((0..43).toList()) { index ->
                started.send(index)
                try { awaitCancellation() } finally { finished.incrementAndGet() }
            }
        }
        started.receive(); started.receive()
        conversion.cancelAndJoin()
        assertEquals(2, finished.get())
        assertTrue(started.tryReceive().isFailure)
    }

    @Test fun durableReferenceRoundTripsSeparateCardsWithoutStoringLinks() {
        val reference = LibbyReference.encode("card:/ one", "loan:two")
        assertEquals("card:/ one" to "loan:two", LibbyReference.decode(reference))
        assertNull(UrlRules.problem(reference, TransferKind.LIBBY))
        assertNotEquals(reference, LibbyReference.encode("other", "loan:two"))
        assertNull(LibbyReference.decode("https://example.com/audio.mp3"))
        assertNull(LibbyReference.decode("libby::loan"))
        assertNull(LibbyReference.decode("libby:card:%0A"))
    }

    @Test fun chapterMetadataSortsBoundsAndEscapesProviderText() {
        val metadata = LibbyAudioConverter.metadata("Title\nartist=bad", "A;B#C", listOf(
            "Later" to 2000L, "First=chapter" to 0L, "duplicate" to 0L,
            "negative" to -1L, "outside" to 5000L,
        ), 5000L)
        assertTrue(metadata.contains("title=Title artist\\=bad\n"))
        assertTrue(metadata.contains("artist=A\\;B\\#C\n"))
        assertTrue(metadata.contains("START=0\nEND=2000\ntitle=First\\=chapter"))
        assertTrue(metadata.contains("START=2000\nEND=5000\ntitle=Later"))
        assertEquals(2, Regex("\\[CHAPTER]").findAll(metadata).count())
        assertFalse(metadata.contains("duplicate"))
        assertFalse(metadata.contains("negative"))
        assertFalse(metadata.contains("outside"))
    }

    @Test fun mp3ProfileAllowsEmbeddedCoverArtAndRejectsUnknownOrExtraStreams() {
        val plain = """{"streams":[{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","channels":1,"disposition":{"attached_pic":0}}]}"""
        assertEquals(LibbyAudioConverter.Mp3Profile(44100, 1), LibbyAudioConverter.parseMp3Profile(plain))

        val withCover = """{"streams":[{"codec_type":"audio","codec_name":"mp3","sample_rate":"22050","channels":2,"disposition":{"attached_pic":0}},{"codec_type":"video","codec_name":"mjpeg","disposition":{"attached_pic":1}}]}"""
        assertEquals(LibbyAudioConverter.Mp3Profile(22050, 2), LibbyAudioConverter.parseMp3Profile(withCover))

        val withRealVideo = """{"streams":[{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","channels":1},{"codec_type":"video","codec_name":"h264","disposition":{"attached_pic":0}}]}"""
        assertNull(LibbyAudioConverter.parseMp3Profile(withRealVideo))

        val twoAudio = """{"streams":[{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","channels":1},{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","channels":1}]}"""
        assertNull(LibbyAudioConverter.parseMp3Profile(twoAudio))

        val subtitle = """{"streams":[{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","channels":1},{"codec_type":"subtitle","codec_name":"subrip"}]}"""
        assertNull(LibbyAudioConverter.parseMp3Profile(subtitle))
    }
}
