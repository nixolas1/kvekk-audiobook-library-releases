package app.mybooks.sources.audible

import org.junit.Assert.*
import org.junit.Test

class AudibleDownloadInfoTest {
    private fun metadata(asin: String = "B000000001", codec: String = "mp4a.40.42", bytes: String = "123456789") =
        """{"content_metadata":{"content_reference":{"asin":"$asin","codec":"$codec","content_size_in_bytes":$bytes}}}"""

    @Test fun exactRecordingAndSupportedFamilyExposeProviderBytes() {
        assertEquals(123456789L, AudibleDownloadInfo.parse(metadata(), "B000000001", true).estimatedBytes)
        assertEquals(123456789L, AudibleDownloadInfo.parse(metadata(codec = "AAX_44_128"), "B000000001", false).estimatedBytes)
    }
    @Test fun otherRecordingAndClassicFallbackCannotBorrowEnhancedSize() {
        assertNull(AudibleDownloadInfo.parse(metadata(asin = "B000000002"), "B000000001", true).estimatedBytes)
        assertNull(AudibleDownloadInfo.parse(metadata(codec = "AAX_44_128"), "B000000001", true).estimatedBytes)
        assertNull(AudibleDownloadInfo.parse(metadata(), "B000000001", false).estimatedBytes)
        assertNull(AudibleDownloadInfo.parse(metadata(codec = "ec+3"), "B000000001", true).estimatedBytes)
    }
    @Test fun equalSizesRemainTwoIndependentFormatRecords() {
        val enhanced = AudibleDownloadInfo.parse(metadata(), "B000000001", true)
        val portable = AudibleDownloadInfo.parse(metadata(codec = "AAX_44_128"), "B000000001", false)
        assertEquals(enhanced.estimatedBytes, portable.estimatedBytes)
        assertNotEquals(enhanced.codec, portable.codec)
        assertNull(AudibleDownloadInfo.parse(metadata(codec = "mp4a.40.2"), "B000000001", true).codec)
        assertEquals("mp4a.40.2", AudibleDownloadInfo.parse(metadata(codec = "mp4a.40.2"), "B000000001", false).codec)
    }
    @Test fun absentZeroAndNegativeSizeStayUnknown() {
        for (value in listOf("null", "0", "-1", "\"unknown\""))
            assertNull(AudibleDownloadInfo.parse(metadata(bytes = value), "B000000001", true).estimatedBytes)
        assertNull(AudibleDownloadInfo.parse("{}", "B000000001", true).estimatedBytes)
    }
}
