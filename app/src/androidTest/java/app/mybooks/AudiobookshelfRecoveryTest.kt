package app.mybooks

import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.mybooks.data.Book
import app.mybooks.sources.audiobookshelf.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AudiobookshelfRecoveryTest {
    @Test fun malformedProviderStateIsQuarantinedBeforeFreshWritesAndLocalBooksSurvive() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AudiobookApp>()
        check(app.packageName == "app.mybooks.redesignqa")
        val dir = File(app.cacheDir, "abs-recovery-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getNoBackupFilesDir() = dir }
        val retained = Book(title = "Local recovery fixture", positionMs = 3210)
        app.library.dao.save(retained)
        val corrupt = "{\"connection\":truncated".toByteArray()
        File(dir, "audiobookshelf-state.json").writeBytes(corrupt)
        try {
            val repository = AudiobookshelfRepository(context, app.library)
            assertNull(repository.state.value.connection)
            assertNotNull(repository.recoveryNotice)
            assertEquals(3210L, app.library.dao.book(retained.id)!!.positionMs)
            val quarantined = dir.listFiles()!!.single { it.name.startsWith("audiobookshelf-state.json.corrupt-") }
            assertArrayEquals(corrupt, quarantined.readBytes())
            AudiobookshelfStore(context).let { it.write(it.read().copy(sequence = 7)) }
            assertEquals(7L, AudiobookshelfStore(context).read().sequence)
            assertArrayEquals(corrupt, quarantined.readBytes())
            assertNotNull(AudiobookshelfRepository(context, app.library).recoveryNotice)
        } finally { app.library.dao.removeBook(retained); dir.deleteRecursively() }
    }
    @Test fun corruptDeviceIdentityIsPreservedAndReplacementSurvivesRestart() {
        val app = ApplicationProvider.getApplicationContext<AudiobookApp>()
        check(app.packageName == "app.mybooks.redesignqa")
        val dir = File(app.cacheDir, "abs-device-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getNoBackupFilesDir() = dir }
        File(dir, "audiobookshelf-device-id").writeText("broken-device-id")
        try {
            val first = AudiobookshelfRepository(context, app.library)
            assertEquals(first.deviceId, AudiobookshelfRepository(context, app.library).deviceId)
            assertNotNull(first.recoveryNotice)
            assertEquals("broken-device-id", dir.listFiles()!!.single { it.name.startsWith("audiobookshelf-device-id.corrupt-") }.readText())
        } finally { dir.deleteRecursively() }
    }
}
