package app.mybooks.data

import org.junit.Assert.*
import org.junit.Test

class FolderRootImportTest {
    private fun candidate(key: String, vararg paths: String) = FolderRootCandidate(key,
        Book(title = key, tracks = paths.map { AudioTrack(it, it.substringAfterLast('/')) }))

    @Test fun overlappingBookIsExcludedWholeWithoutExcludingOtherFlatRootBooks() {
        val original = Book(id = "listened", title = "Existing", tracks = listOf(AudioTrack("file:///a/1.mp3", "One")), positionMs = 900)
        val candidates = listOf(candidate("chapters", "file:///a/1.mp3", "file:///a/2.mp3"), candidate("independent", "file:///b.mp3"))
        val preview = classifyFolderRoot(candidates, listOf(original))
        assertTrue(preview[0].alreadyInLibrary)
        assertTrue(preview[1].eligible)
        val plan = planFolderRootImport(listOf(original), candidates)
        assertEquals(listOf("independent"), plan.additions.map { it.title })
        assertEquals(1, plan.alreadyPresent)
        assertEquals(900L, original.positionMs)
    }
    @Test fun confirmationRechecksNewDuplicatesAndRepeatedCandidates() {
        val a = candidate("a", "file:///a.mp3")
        val alias = candidate("again", "file:///a.mp3")
        val b = candidate("b", "file:///b.mp3")
        val preview = classifyFolderRoot(listOf(a, alias, b), emptyList())
        assertTrue(preview[0].eligible)
        assertTrue(preview[1].repeatedAudio)
        val insertedMeanwhile = a.book.copy(id = "new-library-id", positionMs = 1234)
        val plan = planFolderRootImport(listOf(insertedMeanwhile), listOf(a, alias, b))
        assertEquals(listOf("b"), plan.additions.map { it.title })
        assertEquals(2, plan.alreadyPresent)
        assertEquals(1234L, insertedMeanwhile.positionMs)
    }
}
