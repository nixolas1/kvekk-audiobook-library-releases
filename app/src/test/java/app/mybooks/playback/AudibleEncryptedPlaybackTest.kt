package app.mybooks.playback

import androidx.media3.datasource.DataSourceException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AudibleEncryptedPlaybackTest {
    @get:Rule val tmp = TemporaryFolder()
    private val keyHex = "00112233445566778899aabbccddeeff"
    private val ivHex = "ffeeddccbbaa99887766554433221100"
    private val key = hex(keyHex)
    private val iv = hex(ivHex)

    @Test fun decryptsSamplesRewritesEntryAndServesExactRandomRanges() {
        val fixture = fixture()
        val source = requireNotNull(AudibleEncryptedPlayback.inspect(fixture.file, keyHex, ivHex))
        assertEquals("aaxc", source.layout.sampleEntryType)
        val reader = AaxcDecryptingReader(source)
        val full = ByteArray(reader.open(0, -1).toInt())
        var at = 0
        while (at < full.size) {
            val count = reader.read(full, at, minOf(11, full.size - at))
            assertTrue(count > 0)
            at += count
        }
        assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, reader.read(ByteArray(1), 0, 1))
        val expected = fixture.expected.copyOf().also {
            "mp4a".toByteArray().copyInto(it, source.layout.sampleEntryTypeOffset.toInt())
        }
        assertArrayEquals(expected, full)
        reader.close()

        for ((position, length) in listOf(0L to 19, 23L to 37, fixture.sampleOffsets[0] + 17 to 23,
            fixture.sampleOffsets[1] + 31 to 14, (fixture.clear.size - 9).toLong() to 9)) {
            val seek = AaxcDecryptingReader(source)
            seek.open(position, length.toLong())
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) read += seek.read(bytes, read, length - read)
            assertArrayEquals(expected.copyOfRange(position.toInt(), position.toInt() + length), bytes)
            seek.close()
        }
    }

    @Test fun parsesRealRepoFixtureAndLeavesTextTrackUntouched() {
        val assetDir = listOf(
            File("src/androidTest/assets/audible-fixture"),
            File("app/src/androidTest/assets/audible-fixture"),
        ).firstOrNull { File(it, "fixture.aaxc").isFile }
        assertNotNull("Expected audible-fixture/fixture.aaxc in repo", assetDir)
        val aaxcFile = File(assetDir!!, "fixture.aaxc")
        val meta = JSONObject(File(assetDir, "fixture.json").readText())
        val fixtureKeyHex = meta.getString("key")
        val fixtureIvHex = meta.getString("iv")
        val source = requireNotNull(AudibleEncryptedPlayback.inspect(aaxcFile, fixtureKeyHex, fixtureIvHex))
        assertEquals("mp4a", source.layout.sampleEntryType)
        assertEquals(meta.getInt("packets"), source.layout.sampleCount)
        assertTrue("Expected ~6s duration, got ${source.layout.durationMs}", source.layout.durationMs in 5_500L..6_500L)
        assertTrue("Expected Nero chpl chapters", source.layout.chapters.isNotEmpty())

        val raw = aaxcFile.readBytes()
        val full = ByteArray(raw.size)
        AaxcDecryptingReader(source).use { reader ->
            assertEquals(raw.size.toLong(), reader.open(0, -1))
            var at = 0
            while (at < full.size) {
                val n = reader.read(full, at, minOf(1024, full.size - at))
                assertTrue(n > 0)
                at += n
            }
        }
        // Verify non-audio bytes (container headers + text chapter samples outside soun sample ranges) are untouched,
        // while every soun sample's aligned 16-byte prefix matches independent AES-128-CBC decryption.
        val fixtureKey = hex(fixtureKeyHex)
        val fixtureIv = hex(fixtureIvHex)
        val audioMask = BooleanArray(raw.size)
        for (i in 0 until source.layout.sampleCount) {
            val start = source.layout.sampleOffsets[i].toInt()
            val size = source.layout.sampleSizes[i]
            val aligned = (size / 16) * 16
            for (b in start until start + size) audioMask[b] = true
            if (aligned > 0) {
                val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(fixtureKey, "AES"), IvParameterSpec(fixtureIv))
                val expectedPlain = cipher.doFinal(raw, start, aligned)
                assertArrayEquals(expectedPlain, full.copyOfRange(start, start + aligned))
            }
            if (aligned < size) {
                assertArrayEquals(raw.copyOfRange(start + aligned, start + size), full.copyOfRange(start + aligned, start + size))
            }
        }
        for (i in raw.indices) {
            if (!audioMask[i]) assertEquals("Non-audio byte at $i was modified", raw[i], full[i])
        }
    }

    @Test fun multiTrackAavdRewritesEntryAndPreservesChapterAndCoverSamples() {
        val audio1 = ByteArray(35) { (it * 5 + 3).toByte() }
        val chapterText = "Chapter 1: Opening".toByteArray()
        val audio2 = ByteArray(49) { (it * 11 + 7).toByte() }
        val coverBytes = ByteArray(40) { (0xA0 + it).toByte() }
        // Compatible brand includes "aaxc" even when major brand is "M4A ".
        val ftyp = box("ftyp", "M4A ".toByteArray(), ByteArray(4), "isom".toByteArray(), "aaxc".toByteArray())
        fun moov(audioChunk1: Int, textChunk: Int, audioChunk2: Int, coverChunk: Int) = box("moov",
            box("trak", box("mdia",
                box("hdlr", ByteArray(8), "soun".toByteArray()),
                box("minf", box("stbl",
                    box("stsd", ByteArray(4), int(1), box("aavd", ByteArray(8))),
                    box("stsz", ByteArray(4), int(0), int(2), int(audio1.size), int(audio2.size)),
                    box("stsc", ByteArray(4), int(1), int(1), int(1), int(1)),
                    box("stco", ByteArray(4), int(2), int(audioChunk1), int(audioChunk2)),
                )),
            )),
            box("trak", box("mdia",
                box("hdlr", ByteArray(8), "text".toByteArray()),
                box("minf", box("stbl",
                    box("stsd", ByteArray(4), int(1), box("tx3g", ByteArray(8))),
                    box("stsz", ByteArray(4), int(chapterText.size), int(1)),
                    box("stsc", ByteArray(4), int(1), int(1), int(1), int(1)),
                    box("stco", ByteArray(4), int(1), int(textChunk)),
                )),
            )),
            box("trak", box("mdia",
                box("hdlr", ByteArray(8), "vide".toByteArray()),
                box("minf", box("stbl",
                    box("stsd", ByteArray(4), int(1), box("jpeg", ByteArray(8))),
                    box("stsz", ByteArray(4), int(coverBytes.size), int(1)),
                    box("stsc", ByteArray(4), int(1), int(1), int(1), int(1)),
                    box("stco", ByteArray(4), int(1), int(coverChunk)),
                )),
            )),
        )
        val initial = moov(0, 0, 0, 0)
        val mdatStart = ftyp.size + initial.size + 8
        val offAudio1 = mdatStart
        val offText = offAudio1 + audio1.size
        val offAudio2 = offText + chapterText.size
        val offCover = offAudio2 + audio2.size
        val enc1 = encryptSample(audio1)
        val enc2 = encryptSample(audio2)
        val encryptedBytes = ftyp + moov(offAudio1, offText, offAudio2, offCover) + box("mdat", enc1, chapterText, enc2, coverBytes)
        val expectedBytes = ftyp + moov(offAudio1, offText, offAudio2, offCover) + box("mdat", audio1, chapterText, audio2, coverBytes)
        val file = File(tmp.root, "multitrack-aavd.aaxc").apply { writeBytes(encryptedBytes) }

        val source = requireNotNull(AudibleEncryptedPlayback.inspect(file, keyHex, ivHex))
        assertEquals("aavd", source.layout.sampleEntryType)
        assertEquals(2, source.layout.sampleCount)
        assertArrayEquals(longArrayOf(offAudio1.toLong(), offAudio2.toLong()), source.layout.sampleOffsets)
        val expectedPatched = expectedBytes.copyOf().also {
            "mp4a".toByteArray().copyInto(it, source.layout.sampleEntryTypeOffset.toInt())
        }
        val actual = ByteArray(expectedPatched.size)
        AaxcDecryptingReader(source).use { reader ->
            reader.open(0, -1)
            var at = 0
            while (at < actual.size) at += reader.read(actual, at, minOf(19, actual.size - at))
        }
        assertArrayEquals(expectedPatched, actual)
        // Explicitly verify non-audio chapter text and cover samples are byte-for-byte identical.
        assertArrayEquals(chapterText, actual.copyOfRange(offText, offText + chapterText.size))
        assertArrayEquals(coverBytes, actual.copyOfRange(offCover, offCover + coverBytes.size))
    }

    @Test fun rejectsNonAaxcFtypAndMultipleAudioTracksAndCraftedStsz() {
        // Non-aaxc ftyp (plain M4A) must be rejected.
        val plainM4a = fixture(ftypBrand = "M4A ")
        assertThrows(IOException::class.java) { AaxcMp4.parse(plainM4a.file) }
        assertNull(AudibleEncryptedPlayback.inspect(plainM4a.file, keyHex, ivHex))

        // Two soun tracks must be rejected.
        val ftyp = box("ftyp", "aaxc".toByteArray(), ByteArray(4))
        fun sounTrak(offset: Int) = box("trak", box("mdia",
            box("hdlr", ByteArray(8), "soun".toByteArray()),
            box("minf", box("stbl",
                box("stsd", ByteArray(4), int(1), box("aavd", ByteArray(8))),
                box("stsz", ByteArray(4), int(16), int(1)),
                box("stsc", ByteArray(4), int(1), int(1), int(1), int(1)),
                box("stco", ByteArray(4), int(1), int(offset)),
            )),
        ))
        val twoAudio = File(tmp.root, "two-audio.aaxc").apply {
            val initMoov = box("moov", sounTrak(0), sounTrak(0))
            val dataAt = ftyp.size + initMoov.size + 8
            writeBytes(ftyp + box("moov", sounTrak(dataAt), sounTrak(dataAt + 16)) + box("mdat", ByteArray(32)))
        }
        assertThrows(IOException::class.java) { AaxcMp4.parse(twoAudio) }

        // Crafted fixed-size stsz claiming 15M samples in a tiny file must be rejected before allocating.
        val crafted = File(tmp.root, "crafted-stsz.aaxc").apply {
            val moov = box("moov", box("trak", box("mdia",
                box("hdlr", ByteArray(8), "soun".toByteArray()),
                box("minf", box("stbl",
                    box("stsd", ByteArray(4), int(1), box("aaxc", ByteArray(8))),
                    box("stsz", ByteArray(4), int(16), int(15_000_000)),
                    box("stsc", ByteArray(4), int(1), int(1), int(1), int(1)),
                    box("stco", ByteArray(4), int(1), int(0)),
                )),
            )))
            writeBytes(ftyp + moov + box("mdat", ByteArray(16)))
        }
        assertThrows(IOException::class.java) { AaxcMp4.parse(crafted) }
    }

    @Test fun seekingIntoUnencryptedTailAndShortSampleDoesNotCorruptBuffer() {
        // Sample 0: 35 bytes (aligned = 32, 3-byte unencrypted tail).
        // Sample 1: 9 bytes (< 16 bytes, completely unencrypted).
        val sample0 = ByteArray(35) { (it * 3 + 1).toByte() }
        val sample1 = ByteArray(9) { (0x50 + it).toByte() }
        val f = fixture(samples = listOf(sample0, sample1))
        val source = requireNotNull(AudibleEncryptedPlayback.inspect(f.file, keyHex, ivHex))
        val expected = f.expected.copyOf().also {
            "mp4a".toByteArray().copyInto(it, source.layout.sampleEntryTypeOffset.toInt())
        }

        // Seek directly into sample0Offset + aligned + 1 (mid-tail: offset + 33) with a non-zero output offset
        // and sentinel bytes around the target slice to prove zero buffer corruption.
        val tailPos = f.sampleOffsets[0] + 32 + 1
        val out = ByteArray(10) { 0x7E.toByte() }
        AaxcDecryptingReader(source).use { reader ->
            assertEquals(2L, reader.open(tailPos, 2L))
            assertEquals(2, reader.read(out, 4, 2))
        }
        assertEquals(0x7E.toByte(), out[3])
        assertArrayEquals(expected.copyOfRange(tailPos.toInt(), tailPos.toInt() + 2), out.copyOfRange(4, 6))
        assertEquals(0x7E.toByte(), out[6])

        // Seek across tail into the < 16-byte sample, and directly into the middle of the < 16-byte sample.
        for ((pos, len) in listOf(
            f.sampleOffsets[0] + 32 to 3,
            f.sampleOffsets[0] + 33 to 6,
            f.sampleOffsets[1] to 9,
            f.sampleOffsets[1] + 3 to 5,
        )) {
            val buf = ByteArray(len + 4) { 0x5A.toByte() }
            AaxcDecryptingReader(source).use { reader ->
                assertEquals(len.toLong(), reader.open(pos, len.toLong()))
                var read = 0
                while (read < len) read += reader.read(buf, 2 + read, len - read)
            }
            assertEquals(0x5A.toByte(), buf[1])
            assertArrayEquals(expected.copyOfRange(pos.toInt(), pos.toInt() + len), buf.copyOfRange(2, 2 + len))
            assertEquals(0x5A.toByte(), buf[2 + len])
        }
    }

    @Test fun rejectsMissingOrMalformedKeys() {
        val fixture = fixture()
        assertNull(AudibleEncryptedPlayback.inspect(fixture.file, "bad", ivHex))
        assertNull(AudibleEncryptedPlayback.inspect(fixture.file, keyHex, "00"))
    }

    @Test fun encryptedUriIsBlockedFromCasting() {
        val jobId = "12345678-1234-1234-1234-123456789abc"
        val uri = AudibleEncryptedPlayback.uri(jobId)
        assertTrue(AudibleEncryptedPlayback.owns(uri))
        assertFalse(AudibleEncryptedPlayback.canCastUri(uri))
        assertFalse(canCastAudioUri(uri))
        assertTrue(AudibleEncryptedPlayback.canCastUri("https://example.test/book.m4b"))
    }

    @Test fun stagingCleanupWaitsForTheActiveEncryptedReaderAndEvictsOnClose() = runBlocking {
        val jobId = UUID.randomUUID().toString()
        AudibleEncryptedPlayback.readerOpened(jobId)
        assertTrue(AudibleEncryptedPlayback.hasReaderTracking(jobId))
        val cleanup = async { AudibleEncryptedPlayback.awaitReadersClosed(jobId) }
        yield()
        assertFalse(cleanup.isCompleted)
        AudibleEncryptedPlayback.readerClosed(jobId)
        assertTrue(cleanup.await())
        assertFalse(AudibleEncryptedPlayback.hasReaderTracking(jobId))
    }

    @Test fun revokeBlocksNewOpensEvictsLayoutAndBoundedTimeoutDefersCleanup() = runBlocking {
        val jobId = UUID.randomUUID().toString()
        val f = fixture()
        val source = requireNotNull(AudibleEncryptedPlayback.inspect(f.file, keyHex, ivHex, jobId = jobId))
        assertTrue(AudibleEncryptedPlayback.hasCachedLayout(f.file))

        val ds = AudibleEncryptedDataSource { id -> if (id == jobId) source else null }
        val uri = AudibleEncryptedPlayback.uri(jobId)
        assertEquals(f.file.length(), ds.openUri(uri))

        // Revoking evicts cached layout and blocks new opens while existing reader remains open.
        AudibleEncryptedPlayback.revoke(jobId)
        assertFalse(AudibleEncryptedPlayback.hasCachedLayout(f.file))
        val blocked = AudibleEncryptedDataSource { source }
        assertThrows(DataSourceException::class.java) { blocked.openUri(uri) }

        // Bounded wait times out cleanly instead of deadlocking; cleanup is deferred until close().
        assertFalse(AudibleEncryptedPlayback.awaitReadersClosed(jobId, timeoutMs = 40))
        var deferredRan = false
        assertFalse(AudibleEncryptedPlayback.runWhenReadersClosed(jobId) { deferredRan = true })
        assertFalse(deferredRan)

        ds.close()
        assertTrue(deferredRan)
        assertFalse(AudibleEncryptedPlayback.hasReaderTracking(jobId))
    }

    private data class Fixture(val file: File, val jobId: String, val clear: ByteArray, val expected: ByteArray, val sampleOffsets: LongArray)

    private fun encryptSample(sample: ByteArray): ByteArray {
        val aligned = sample.size / 16 * 16
        if (aligned == 0) return sample.copyOf()
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(sample.copyOfRange(0, aligned)) + sample.copyOfRange(aligned, sample.size)
    }

    private fun fixture(
        ftypBrand: String = "aaxc",
        samples: List<ByteArray> = listOf(ByteArray(35) { (it * 3 + 1).toByte() }, ByteArray(49) { (it * 7 + 9).toByte() }),
    ): Fixture {
        val jobId = "12345678-1234-1234-1234-123456789abc"
        val sizes = samples.map { it.size }
        val ftyp = box("ftyp", ftypBrand.toByteArray() + ByteArray(4))
        fun moov(chunkOffset: Long) = box("moov", box("trak", box("mdia",
            box("hdlr", ByteArray(8) + "soun".toByteArray()),
            box("minf", box("stbl",
                box("stsd", ByteArray(4) + int(1) + box("aaxc", ByteArray(8))),
                box("stsz", ByteArray(4) + int(0) + int(sizes.size) + sizes.flatMap { int(it).asIterable() }.toByteArray()),
                box("stsc", ByteArray(4) + int(1) + int(1) + int(sizes.size) + int(1)),
                box("stco", ByteArray(4) + int(1) + int(chunkOffset.toInt())),
            )),
        )))
        val initial = moov(0)
        val dataStart = ftyp.size + initial.size + 8
        val encrypted = samples.map(::encryptSample)
        val payload = encrypted.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
        val encryptedFile = ftyp + moov(dataStart.toLong()) + box("mdat", payload)
        val expected = ftyp + moov(dataStart.toLong()) + box("mdat", samples.fold(ByteArray(0)) { acc, bytes -> acc + bytes })
        var cursor = dataStart.toLong()
        val offsets = LongArray(sizes.size) { i -> cursor.also { cursor += sizes[i] } }
        val file = File(tmp.root, "fixture-${UUID.randomUUID()}.aaxc").apply { writeBytes(encryptedFile) }
        return Fixture(file, jobId, expected, expected, offsets)
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val payload = parts.fold(ByteArray(0)) { acc, part -> acc + part }
        return int(payload.size + 8) + type.toByteArray() + payload
    }
    private fun int(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
    private fun hex(value: String) = ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
