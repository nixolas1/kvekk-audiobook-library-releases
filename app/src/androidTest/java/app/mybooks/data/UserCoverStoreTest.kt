package app.mybooks.data

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class UserCoverStoreTest {
    @Test fun privateCopySurvivesOriginalDeletionAndRejectsInvalidReplacement(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith("coverqa") || context.packageName == "app.mybooks.redesignqa") { "Use isolated coverqa or redesignqa package" }
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val source = File(context.cacheDir, "cover-fixture.png")
        val invalid = File(context.cacheDir, "invalid-cover.png")
        var copied: File? = null
        try {
            val dao = db.library()
            dao.save(Book(id = "target", title = "Target", coverUrl = "https://old", positionMs = 1234))
            dao.save(Book(id = "other", title = "Other", coverUrl = "https://other"))
            dao.persistProgress(PlaybackProgress("target", 0, 5678, 42))
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).let { bitmap ->
                source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
            }
            val validBytes = source.readBytes()
            UserCoverStore(context, dao).replace("target", Uri.fromFile(source))
            val cover = dao.book("target")!!.coverUrl
            copied = File(Uri.parse(cover).path!!)
            source.delete()
            assertTrue(copied!!.isFile)
            assertEquals(5678L, dao.book("target")!!.positionMs)
            assertEquals("https://other", dao.book("other")!!.coverUrl)
            // A PNG signature and IHDR can advertise dimensions without containing readable pixels.
            for (bytes in listOf("not an image".toByteArray(), validBytes.copyOf(33))) {
                invalid.writeBytes(bytes)
                try { UserCoverStore(context, dao).replace("target", Uri.fromFile(invalid)); fail("Invalid image accepted") }
                catch (_: IllegalArgumentException) { }
                catch (_: IllegalStateException) { }
                assertEquals(cover, dao.book("target")!!.coverUrl)
            }
            val freshStore = UserCoverStore(context, dao)
            freshStore.replace("target", Uri.fromFile(copied!!))
            val replacement = File(Uri.parse(dao.book("target")!!.coverUrl).path!!)
            assertNotEquals(copied, replacement)
            replacement.delete()
        } finally { copied?.delete(); source.delete(); invalid.delete(); db.close() }
    }

    @Test fun cancellationAfterCommittedUpdateKeepsAttachedImage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith("coverqa") || context.packageName == "app.mybooks.redesignqa") {
            "Use an isolated coverqa or redesignqa package"
        }
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val source = File(context.cacheDir, "cancel-cover-${java.util.UUID.randomUUID()}.png")
        var attached: File? = null
        try {
            val dao = db.library()
            dao.save(Book(id = "cancel-target", title = "Target", coverUrl = "https://old"))
            dao.persistProgress(PlaybackProgress("cancel-target", 0, 5678, 42))
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).let { bitmap ->
                source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            lateinit var savingJob: Job
            val cancelAfterCommit = object : LibraryDao by dao {
                override suspend fun updateCover(id: String, url: String): Int = withContext(Dispatchers.Default) {
                    val count = dao.updateCover(id, url)
                    // Model cancellation after SQLite commits, before its dispatched result returns.
                    savingJob.cancel()
                    count
                }
            }
            savingJob = launch(start = CoroutineStart.LAZY) {
                UserCoverStore(context, cancelAfterCommit).replace("cancel-target", Uri.fromFile(source))
            }
            savingJob.start()
            savingJob.join()
            assertTrue(savingJob.isCancelled)
            val saved = dao.book("cancel-target")!!
            assertTrue(isUserCover(saved.coverUrl))
            attached = File(Uri.parse(saved.coverUrl).path!!)
            assertTrue("Committed cover must survive saving-coroutine cancellation", attached!!.isFile)
            assertEquals(5678L, saved.positionMs)
        } finally {
            attached?.delete()
            source.delete()
            db.close()
        }
    }

}
