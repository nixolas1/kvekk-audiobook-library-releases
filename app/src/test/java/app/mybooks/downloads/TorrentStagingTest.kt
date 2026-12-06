package app.mybooks.downloads

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TorrentStagingTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun nonAudioBytesNamedMp3AreRejected() {
        val f = tmp.newFile("evil.mp3").apply { writeBytes("<html>not audio at all, definitely</html>".toByteArray()) }
        assertThrows(TransferFailure::class.java) { torrentStagedFile("data/evil.mp3", "x/evil.mp3", f, f.length()) }
    }

    @Test fun audioBytesUseSniffedType() {
        val f = File(tmp.root, "a.mp3").apply { writeBytes("ID3".toByteArray() + ByteArray(40)) }
        val s = torrentStagedFile("data/a.mp3", "dir/a.mp3", f, f.length())
        assertEquals("audio/mpeg", s.mime)
        assertEquals("a.mp3", s.name)
    }

    @Test fun mislabelledAudioGetsCorrectExtension() {
        val f = File(tmp.root, "b.m4b").apply { writeBytes("fLaC".toByteArray() + ByteArray(40)) }
        val s = torrentStagedFile("data/b.m4b", "b.m4b", f, f.length())
        assertEquals("audio/flac", s.mime)
        assertEquals("b.flac", s.name)
    }
}
