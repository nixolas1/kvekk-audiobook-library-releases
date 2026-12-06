package app.mybooks.sources.audiobookshelf

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

class AudiobookshelfCoverCacheTest {
    private val png = byteArrayOf(-119,80,78,71,13,10,26,10,1)
    @Test fun sameItemAcrossEndpointsAccountsLibrariesHasDistinctPrivateFiles() = runBlocking {
        val dir = Files.createTempDirectory("abs-covers-").toFile()
        try {
            val cache = AudiobookshelfCoverCache(dir) { true }
            val scopes = listOf(
                AudiobookshelfCoverCache.scope("https://a/abs/", "c", "alice", "lib", "item"),
                AudiobookshelfCoverCache.scope("https://b/abs/", "c", "alice", "lib", "item"),
                AudiobookshelfCoverCache.scope("https://a/abs/", "c", "bob", "lib", "item"),
                AudiobookshelfCoverCache.scope("https://a/abs/", "c", "alice", "other", "item"))
            val files = scopes.map { cache.load(it, { true }) { png }!! }
            assertEquals(4, files.distinct().size)
            assertTrue(dir.listFiles()!!.all { Regex("[a-f0-9]{64}\\.image").matches(it.name) })
            assertEquals(files[0], cache.load(scopes[0], { true }) { error("Cached artwork refetched") })
            assertArrayEquals(png, File(java.net.URI(files[0])).readBytes())
            assertNull(cache.load(scopes[0], { false }) { error("Stale account fetched") })
            // Local imported file remains readable after remote namespace becomes inactive.
            assertTrue(File(java.net.URI(files[0])).isFile)
        } finally { dir.deleteRecursively() }
    }
    @Test fun staleOrInvalidFetchNeverCommitsArtwork() = runBlocking {
        val dir = Files.createTempDirectory("abs-covers-").toFile()
        try {
            val cache = AudiobookshelfCoverCache(dir) { it.size == png.size }
            var current = true
            assertNull(cache.load("changed", { current }) { current = false; png })
            assertNull(cache.cached("changed"))
            assertNull(cache.load("svg", { true }) { "<svg/>".toByteArray() })
            assertNull(cache.load("bounds", { true }) { png + byteArrayOf(0) })
            assertNull(cache.load("network", { true }) { throw java.io.IOException("private source failure") })
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
