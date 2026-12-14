package app.mybooks.companion

import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.io.IOException

class CompanionRepositoryTest {
    @Test fun unreadableEditionIsNotDownloadedAgainOnNextOpen() = runBlocking {
        val bytes = "PK invalid archive".toByteArray()
        val md5 = hash(bytes)
        val client = LibGenClient(CompanionFetcher { url, _ ->
            if (url.encodedPath == "/ads.php") "<a href='get.php?md5=$md5&amp;key=test'>GET</a>"
            else fixture("search-fiction.html").replace("72a90439b9594a05b4383c4b60325b2a", md5)
        }, listOf(mirror))
        var attempts = 0
        val downloader = object : CompanionDownloader(OkHttpClient()) {
            override suspend fun download(url: HttpUrl, referer: HttpUrl?, into: File, onProgress: (Long, Long?) -> Unit) {
                attempts++
                into.writeBytes(bytes)
            }
        }
        val dir = Files.createTempDirectory("companion-invalid").toFile()
        try {
            repeat(2) {
                val repo = CompanionRepository(client, downloader, CompanionStore(dir), candidateLimit = 1)
                try { repo.open("book", "The Books of Earthsea", "Le Guin", emptyList()); fail() }
                catch (_: Exception) { assertTrue(repo.state("book") is CompanionState.Error) }
            }
            assertEquals(1, attempts)
        } finally { dir.deleteRecursively() }
    }

    private val mirror = "https://libgen.li".toHttpUrl()
    private companion object {
        val primaryBytes = epubBytes()
        val fallbackBytes = epubBytes(ncx = true)
        fun hash(bytes: ByteArray) = java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
        val primaryMd5 = hash(primaryBytes)
        val fallbackMd5 = hash(fallbackBytes)
    }
    private class FakeDownloader(private val failFirst: Boolean = false) : CompanionDownloader(OkHttpClient()) {
        var attempts = 0
        override suspend fun download(url: HttpUrl, referer: HttpUrl?, into: File, onProgress: (Long, Long?) -> Unit) {
            attempts++
            if (failFirst && attempts == 1) throw CompanionDownloadException("not a zip")
            into.writeBytes(if (url.queryParameter("md5") == fallbackMd5) fallbackBytes else primaryBytes)
            onProgress(into.length(), into.length())
        }
    }
    private fun fetcher(): CompanionFetcher = CompanionFetcher { url, _ ->
        if (url.encodedPath == "/ads.php") "<a href='get.php?md5=${url.queryParameter("md5")}&amp;key=secret'>GET</a>"
        else fixture("search-fiction.html").replace("72a90439b9594a05b4383c4b60325b2a", primaryMd5).replace("f3535f851484bda98499d1b4670a9726", fallbackMd5)
    }

    @Test fun checksumMismatchNeverPublishesOrCachesReady() = runBlocking {
        val dir = Files.createTempDirectory("companion-checksum").toFile()
        try {
            val store = CompanionStore(dir)
            val repo = CompanionRepository(LibGenClient(CompanionFetcher { url, _ ->
                if (url.encodedPath == "/ads.php") "<a href='get.php?md5=${url.queryParameter("md5")}&amp;key=test'>GET</a>"
                else fixture("search-fiction.html")
            }, listOf(mirror)), FakeDownloader(), store)
            try { repo.open("book", "The Books of Earthsea", "Le Guin", emptyList()); fail("checksum mismatch") }
            catch (_: Exception) { }
            assertFalse(repo.state("book") is CompanionState.Ready)
            assertNull(store.model("book"))
            assertNull(store.epubFile("book"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun readyFlowAndCacheAvoidsNetwork() = runBlocking {
        val dir = Files.createTempDirectory("companion-repo").toFile()
        try {
            val store = CompanionStore(dir)
            val downloader = FakeDownloader()
            val repo = CompanionRepository(LibGenClient(fetcher(), listOf(mirror)), downloader, store)
            val model = repo.open("book", "The Books of Earthsea", "Ursula Le Guin", listOf("Chapter 1", "Chapter 2"))
            assertTrue(repo.state("book") is CompanionState.Ready)
            assertEquals(2, model.chapters.size)
            assertNotNull(store.epubFile("book"))
            val offline = CompanionRepository(LibGenClient(CompanionFetcher { _, _ -> error("Network used for cache") }, listOf(mirror)), downloader, store)
            val rematched = offline.open("book", "ignored", "ignored", listOf("Chapter 1", "Chapter 2", "Chapter 3"))
            assertEquals(3, rematched.chapters.size)
            assertEquals(rematched, store.model("book"))
            assertTrue(offline.state("book") is CompanionState.Ready)
            assertEquals(1, downloader.attempts)
            repo.clear("book")
            assertEquals(CompanionState.Idle, repo.state("book"))
            assertNull(store.model("book"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun fallbackUsesNextCandidate() = runBlocking {
        val dir = Files.createTempDirectory("companion-fallback").toFile()
        try {
            val downloader = FakeDownloader(failFirst = true)
            val repo = CompanionRepository(LibGenClient(fetcher(), listOf(mirror)), downloader, CompanionStore(dir))
            val model = repo.open("book", "The Books of Earthsea", "Le Guin", emptyList())
            assertEquals(2, downloader.attempts)
            assertEquals(fallbackMd5, model.candidate.md5)
            assertTrue(repo.state("book") is CompanionState.Ready)
        } finally { dir.deleteRecursively() }
    }

    @Test fun emptyBothPassesIsNotFound() = runBlocking {
        val dir = Files.createTempDirectory("companion-empty").toFile()
        try {
            var count = 0
            val client = LibGenClient(CompanionFetcher { _, _ -> count++; "<table id='tablelibgen'></table>" }, listOf(mirror))
            val repo = CompanionRepository(client, FakeDownloader(), CompanionStore(dir))
            try { repo.open("book", "The Books of Earthsea", "Le Guin", emptyList()); fail() } catch (_: CompanionNotFound) { }
            assertEquals(3, count)
            assertTrue(repo.state("book") is CompanionState.NotFound)
        } finally { dir.deleteRecursively() }
    }

    @Test fun nonEpubAlternativesSurviveNotFound() = runBlocking {
        val dir = Files.createTempDirectory("companion-format").toFile()
        try {
            val html = fixture("search-fiction.html").replace(">epub<", ">pdf<")
            val repo = CompanionRepository(LibGenClient(CompanionFetcher { _, _ -> html }, listOf(mirror)), FakeDownloader(), CompanionStore(dir))
            try { repo.open("book", "The Books of Earthsea", "Le Guin", emptyList()); fail() } catch (_: CompanionNotFound) { }
            val state = repo.state("book") as CompanionState.NotFound
            assertTrue(state.alternatives.isNotEmpty())
            assertTrue(state.alternatives.none { it.extension.equals("epub", true) })
        } finally { dir.deleteRecursively() }
    }


    @Test fun clearCancelsAnActiveDownloadAndKeepsIdle() = runBlocking {
        val dir = Files.createTempDirectory("companion-clear").toFile()
        try {
            val started = CompletableDeferred<Unit>()
            val downloader = object : CompanionDownloader(OkHttpClient()) {
                override suspend fun download(url: HttpUrl, referer: HttpUrl?, into: File, onProgress: (Long, Long?) -> Unit) {
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            val store = CompanionStore(dir)
            val repo = CompanionRepository(LibGenClient(fetcher(), listOf(mirror)), downloader, store)
            val task = launch { repo.open("book", "The Books of Earthsea", "Le Guin", emptyList()) }
            withTimeout(5_000) {
                started.await()
                repo.clear("book")
                task.join()
            }
            assertTrue(task.isCancelled)
            assertEquals(CompanionState.Idle, repo.state("book"))
            assertNull(store.model("book"))
            assertNull(store.epubFile("book"))
        } finally { dir.deleteRecursively() }
    }
    @Test fun eitherSearchPassMayFailWithoutDiscardingUsableResults() = runBlocking {
        for (failIllustrated in listOf(true, false)) {
            val dir = Files.createTempDirectory("companion-pass").toFile()
            try {
                val delegate = fetcher()
                val client = LibGenClient(CompanionFetcher { url, referer ->
                    if (url.encodedPath != "/ads.php" && (url.toString().contains("illustrated") == failIllustrated)) throw IOException("pass failed")
                    delegate.get(url, referer)
                }, listOf(mirror))
                val repo = CompanionRepository(client, FakeDownloader(), CompanionStore(dir))
                repo.open("book", "The Books of Earthsea", "Le Guin", emptyList())
                assertTrue(repo.state("book") is CompanionState.Ready)
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun everyMirrorFailedIsUnreachable() = runBlocking {
        val dir = Files.createTempDirectory("companion-unreachable").toFile()
        try {
            val repo = CompanionRepository(LibGenClient(CompanionFetcher { _, _ -> throw IOException("offline") }, listOf(mirror)), FakeDownloader(), CompanionStore(dir))
            try { repo.open("book", "The Books of Earthsea", "Le Guin", emptyList()); fail() } catch (_: CompanionUnreachable) { }
            assertEquals(CompanionState.Unreachable, repo.state("book"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun requestReachesReadyWithoutACaller() = runBlocking {
        val dir = Files.createTempDirectory("companion-request").toFile()
        try {
            val repo = CompanionRepository(LibGenClient(fetcher(), listOf(mirror)), FakeDownloader(), CompanionStore(dir))
            repo.request("book", "The Books of Earthsea", "Le Guin", emptyList())
            withTimeout(5_000) { while (repo.state("book") !is CompanionState.Ready) delay(20) }
            assertNotNull(CompanionStore(dir).model("book"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun clearCancelsARequestedDownload() = runBlocking {
        val dir = Files.createTempDirectory("companion-request-cancel").toFile()
        try {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val downloader = object : CompanionDownloader(OkHttpClient()) {
                override suspend fun download(url: HttpUrl, referer: HttpUrl?, into: File, onProgress: (Long, Long?) -> Unit) {
                    try { started.complete(Unit); awaitCancellation() } finally { cancelled.complete(Unit) }
                }
            }
            val repo = CompanionRepository(LibGenClient(fetcher(), listOf(mirror)), downloader, CompanionStore(dir))
            repo.request("book", "The Books of Earthsea", "Le Guin", emptyList())
            withTimeout(5_000) { started.await() }
            assertTrue(repo.state("book") is CompanionState.Downloading)
            repo.request("book", "The Books of Earthsea", "Le Guin", emptyList())
            yield()
            repo.clear("book")
            withTimeout(5_000) { cancelled.await() }
            delay(100)
            assertEquals(CompanionState.Idle, repo.state("book"))
        } finally { dir.deleteRecursively() }
    }
}
