package app.mybooks

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.playback.AudiobookshelfDataSource
import app.mybooks.playback.NativeDataSourceFactory
import app.mybooks.sources.audiobookshelf.*
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Real AAC fixture; isolated package and task-owned files only. No user server or account. */
@RunWith(AndroidJUnit4::class)
class AudiobookshelfFinishedArchiveTest {
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun verifiedUploadDeletesManagedAudioAndKeepsSameBookPlayable() = fixture(itemId = null) { f ->
        f.run()
        val retained = f.app.library.dao.book(f.book.id)!!
        assertFalse(f.local.exists())
        assertEquals(f.book.id, retained.id)
        assertTrue(retained.finished)
        assertEquals(f.book.positionMs, retained.positionMs)
        assertTrue(retained.tracks.single().uri.startsWith("abs://${f.book.id}/"))
        assertEquals("uploaded-item", f.repository.mapping(f.book.id).itemId)
        assertEquals(1, f.requests.count { it.method == "POST" && it.path == "/api/upload" })
        var player: ExoPlayer? = null
        try {
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(f.app).setMediaSourceFactory(DefaultMediaSourceFactory(
                    NativeDataSourceFactory(mapOf("abs" to androidx.media3.datasource.DataSource.Factory {
                        AudiobookshelfDataSource(f.repository)
                    }), DefaultDataSource.Factory(f.app)))).build().apply {
                    setMediaItem(MediaItem.fromUri(retained.tracks.single().uri)); prepare(); play()
                }
            }
            withTimeout(15_000) {
                while (withContext(Dispatchers.Main) {
                    assertNull(player!!.playerError)
                    player!!.currentPosition < 500
                }) delay(50)
            }
            assertTrue(f.requests.any { it.path == "/audio.m4a" && it.getHeader("Authorization") == "Bearer fixture-key" })
        } finally { withContext(Dispatchers.Main) { player?.release() } }
    }

    @Test fun acceptedButUnindexedUploadKeepsLocalAudioAndDoesNotResend() = fixture(itemId = null, indexed = false) { f ->
        runCatching { f.run() }
        assertTrue(f.local.exists())
        assertEquals(f.book.tracks, f.app.library.dao.book(f.book.id)!!.tracks)
        assertEquals("accepted", f.repository.uploadReceipt(f.book.id)?.status)
        runCatching { f.run() }
        assertEquals(1, f.requests.count { it.method == "POST" && it.path == "/api/upload" })
    }

    @Test fun failedUploadNeverDeletesLocalAudio() = fixture(uploadCode = 500) { f ->
        assertTrue(runCatching { f.run() }.isFailure)
        assertTrue(f.local.exists())
        assertEquals(f.book.tracks, f.app.library.dao.book(f.book.id)!!.tracks)
        assertTrue(f.repository.state.value.mappings.none { it.bookId == f.book.id })
    }

    @Test fun mismatchedRemoteBytesKeepOriginals() = fixture(corruptRemote = true) { f ->
        assertTrue(runCatching { f.run() }.isFailure)
        assertTrue(f.local.exists())
        assertArrayEquals(f.bytes, f.local.readBytes())
        assertEquals(f.book.tracks, f.app.library.dao.book(f.book.id)!!.tracks)
    }

    @Test fun explicitlyAuthorizedImportedOriginalIsDeletedAfterVerification() = fixture(imported = true) { f ->
        f.run()
        assertFalse(f.local.exists())
        assertTrue(f.app.library.dao.book(f.book.id)!!.tracks.single().uri.startsWith("abs://"))
    }

    @Test fun sharedAudioRemainsAttachedToBothBooks() = fixture { f ->
        val other = Book(title = "Other owner of the same fixture", tracks = f.book.tracks)
        f.app.library.dao.save(other)
        try {
            runCatching { f.run() }
            assertTrue(f.local.exists())
            assertEquals(f.book.tracks, f.app.library.dao.book(f.book.id)!!.tracks)
            assertEquals(other.tracks, f.app.library.dao.book(other.id)!!.tracks)
        } finally { f.app.library.dao.removeBook(other) }
    }

    @Test fun fileChangedDuringRemoteVerificationIsKept() = fixture(mutateDuringVerification = true) { f ->
        runCatching { f.run() }
        assertTrue(f.local.exists())
        assertEquals(f.book.tracks, f.app.library.dao.book(f.book.id)!!.tracks)
    }

    @Test fun partialDeletionKeepsSharedFileAndMapsOnlyRemovedFile() = fixture(twoTracks = true) { f ->
        val shared = Book(title = "Shared second chapter", tracks = listOf(f.book.tracks[1]))
        f.app.library.dao.save(shared)
        try {
            f.run()
            val tracks = f.app.library.dao.book(f.book.id)!!.tracks
            assertFalse(f.local.exists())
            assertTrue(tracks[0].uri.startsWith("abs://${f.book.id}/0"))
            assertEquals(f.book.tracks[1], tracks[1])
            assertTrue(File(java.net.URI(tracks[1].uri)).exists())
            assertEquals("partial", f.repository.uploadReceipt(f.book.id)?.cleanupStatus)
        } finally { f.app.library.dao.removeBook(shared) }
    }

    @Test fun changedLibraryTracksAreNeverDeletedByAnOldUploadJob() = fixture { f ->
        val replacement = File(f.app.filesDir, "archive-qa-replacement.m4a").apply { writeBytes(f.bytes) }
        try {
            val tracks = listOf(AudioTrack(replacement.toURI().toString(), replacement.name, managed = true, sizeBytes = replacement.length()))
            f.app.library.dao.updateTracks(f.book.id, tracks)
            runCatching { f.run() }
            assertTrue(replacement.exists())
            assertTrue(f.local.exists())
            assertEquals(tracks, f.app.library.dao.book(f.book.id)!!.tracks)
        } finally { replacement.delete() }
    }

    private class Fixture(val app: AudiobookApp, val book: Book, val local: File, val bytes: ByteArray,
        val repository: AudiobookshelfRepository, val job: AudiobookshelfUploadJob,
        val requests: List<RecordedRequest>) {
        suspend fun run() = repository.runUpload("abs-upload:${job.id}") { _, _, _ -> }
    }

    private fun fixture(itemId: String? = "uploaded-item", uploadCode: Int = 200,
        corruptRemote: Boolean = false, mutateDuringVerification: Boolean = false, indexed: Boolean = true, imported: Boolean = false, twoTracks: Boolean = false,
        body: suspend (Fixture) -> Unit) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.coverqa") { "Only isolated QA packages may run archive fixtures" }
        val bytes = instrumentation.context.assets.open("fidelity/aac-lc-44100.m4a").use { it.readBytes() }
        val local = File(app.filesDir, "archive-qa-audio.m4a").apply { writeBytes(bytes) }
        val second = if (twoTracks) File(app.filesDir, "archive-qa-second.m4a").apply { writeBytes(bytes) } else null
        val book = Book(title = "Fixture finished archive", author = "Fixture author", finished = true,
            positionMs = 500, tracks = listOfNotNull(AudioTrack(local.toURI().toString(), local.name, 10_000, managed = !imported, sizeBytes = bytes.size.toLong()),
                second?.let { AudioTrack(it.toURI().toString(), it.name, 10_000, managed = true, sizeBytes = bytes.size.toLong()) }))
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        var uploaded = false
        val remoteTracks = book.tracks.mapIndexed { index, track -> """{"index":${index + 1},"ino":"archive-track-$index","title":"${track.name}","contentUrl":"/audio.m4a","duration":10,"startOffset":${index * 10},"mimeType":"audio/mp4"}""" }.joinToString(",")
        val item = """{"id":"uploaded-item","libraryId":"fixture-library","folderId":"fixture-folder","media":{"metadata":{"title":"${book.title}","authorName":"${book.author}"},"duration":${book.tracks.size * 10},"size":${bytes.size * book.tracks.size},"tracks":[$remoteTracks]}}"""
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.path.orEmpty().substringBefore('?')
                if (path == "/audio.m4a") {
                    if (mutateDuringVerification) local.appendBytes(byteArrayOf(1))
                    val remoteBytes = if (corruptRemote) bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() } else bytes
                    val start = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                    return MockResponse().setResponseCode(if (start > 0) 206 else 200)
                        .setHeader("Content-Type", "audio/mp4").setHeader("Content-Range", "bytes $start-${remoteBytes.lastIndex}/${remoteBytes.size}")
                        .setBody(Buffer().write(remoteBytes, start, remoteBytes.size - start))
                }
                val response = when (path) {
                    "/status" -> """{"isInit":true}"""
                    "/api/me" -> """{"id":"fixture-user","username":"Fixture listener","permissions":{"download":true,"upload":true}}"""
                    "/api/libraries" -> """{"libraries":[{"id":"fixture-library","name":"Fixture shelf","mediaType":"book","folders":[{"id":"fixture-folder","fullPath":"/fixture"}]}]}"""
                    "/api/libraries/fixture-library/items" -> if (uploaded && indexed) """{"results":[$item],"total":1}""" else """{"results":[],"total":0}"""
                    "/api/libraries/fixture-library/search" -> if (uploaded && indexed) """{"book":[{"libraryItem":$item}]}""" else """{"book":[]}"""
                    "/api/upload" -> { uploaded = true; return MockResponse().setResponseCode(uploadCode).setBody(if (itemId == null) "{}" else """{"libraryItemId":"$itemId"}""") }
                    "/api/items/uploaded-item" -> item
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(response)
            }
        }
        server.start()
        val store = AudiobookshelfStore(app)
        val previous = store.read()
        store.write(AudiobookshelfState())
        var repository = AudiobookshelfRepository(app, app.library)
        try {
            app.library.dao.save(book)
            repository.connect(server.url("/").newBuilder().host("127.0.0.1").build().toString(), apiKey = "fixture-key", allowLanHttp = true)
            val connection = repository.state.value.connection!!
            val job = AudiobookshelfUploadJob(connectionId = connection.id, accountId = connection.accountId,
                libraryId = "fixture-library", libraryName = "Fixture shelf", folderId = "fixture-folder", book = book, deleteLocalAfterUpload = true)
            store.write(repository.state.value.copy(uploadJobs = listOf(job)))
            repository = AudiobookshelfRepository(app, app.library)
            body(Fixture(app, book, local, bytes, repository, job, requests))
        } finally {
            repository.disconnect(); store.write(previous)
            app.library.dao.clearProgress(book.id); app.library.dao.removeBook(book)
            local.delete(); second?.delete(); server.shutdown()
        }
    }
}
