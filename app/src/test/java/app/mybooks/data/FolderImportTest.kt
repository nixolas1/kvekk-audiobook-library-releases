package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class FolderImportTest {
    @Test fun matchingCoverIgnoresPlaybackSidecar() {
        assertEquals("Unintended Cultivator.jpg", folderCoverName(listOf("position.sabp.dat", "Unintended Cultivator.m4a", "Unintended Cultivator.jpg"), "Volume 9 Unintended Cultivator", listOf("Unintended Cultivator.m4a")))
        assertFalse(isAudioFile("position.sabp.dat"))
    }
    @Test fun conventionalCoverWinsAndAmbiguousImagesStayUnknown() {
        assertEquals("cover.png", folderCoverName(listOf("back.jpg", "cover.png"), "Book", emptyList()))
        assertNull(folderCoverName(listOf("front1.jpg", "back.jpg"), "Book", emptyList()))
    }
    @Test fun parentAuthorRequiresAnExposedPath() {
        assertEquals("Author", folderParentAuthor("com.android.externalstorage.documents", "primary:Audiobooks/Author/Book"))
        assertNull(folderParentAuthor("example.provider", "Author/Book"))
        assertNull(folderParentAuthor("com.android.externalstorage.documents", "primary:Audiobooks/Book"))
    }
    @Test fun chaptersSortNumericallyWithoutOverflow() {
        assertEquals(listOf("Part 2.m4a", "Part 10.m4a", "Part 99999999999999999999.m4a"), listOf("Part 10.m4a", "Part 99999999999999999999.m4a", "Part 2.m4a").sortedWith(naturalOrder))
    }
}
