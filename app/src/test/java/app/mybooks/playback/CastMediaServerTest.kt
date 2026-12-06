package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class CastMediaServerTest {
    @Test fun rangesCoverReceiverSeeksAndEdges() {
        assertEquals(ByteRange.Whole, parseByteRange(null, 1000))
        assertEquals(ByteRange.Part(0, 999), parseByteRange("bytes=0-", 1000))
        assertEquals(ByteRange.Part(500, 999), parseByteRange("bytes=500-", 1000))
        assertEquals(ByteRange.Part(100, 199), parseByteRange("bytes=100-199", 1000))
        assertEquals(ByteRange.Part(900, 999), parseByteRange("bytes=900-5000", 1000))
        assertEquals(ByteRange.Part(800, 999), parseByteRange("bytes=-200", 1000))
        assertEquals(ByteRange.Part(0, 999), parseByteRange("bytes=-5000", 1000))
        assertEquals(ByteRange.Unsatisfiable, parseByteRange("bytes=1000-", 1000))
        assertEquals(ByteRange.Unsatisfiable, parseByteRange("bytes=300-200", 1000))
        assertEquals(ByteRange.Unsatisfiable, parseByteRange("bytes=-0", 1000))
    }

    @Test fun unsupportedRangesFallBackToWholeFile() {
        assertEquals(ByteRange.Whole, parseByteRange("bytes=0-1,5-9", 1000))
        assertEquals(ByteRange.Whole, parseByteRange("items=0-1", 1000))
        assertEquals(ByteRange.Whole, parseByteRange("bytes=abc-", 1000))
        assertEquals(ByteRange.Whole, parseByteRange("bytes=0-", -1))
    }

    @Test fun mimeTypesFollowExtensionThenResolver() {
        assertEquals("audio/mpeg", castMimeType("Book/01 Chapter.MP3"))
        assertEquals("audio/mp4", castMimeType("primary:Audiobooks/Dune.m4b"))
        assertEquals("audio/flac", castMimeType("/storage/x.flac"))
        assertEquals("application/x-mpegURL", castMimeType("index.m3u8"))
        assertEquals("audio/ogg", castMimeType("msf:123") { "audio/ogg" })
        assertEquals("audio/mpeg", castMimeType("msf:123") { "application/octet-stream" })
        assertEquals("audio/mpeg", castMimeType(null))
    }
}
