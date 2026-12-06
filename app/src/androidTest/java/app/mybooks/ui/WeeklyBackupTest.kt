package app.mybooks.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.app.job.JobScheduler
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.R
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WeeklyBackupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val fixture = Uri.parse("content://app.mybooks.coverqa.test.weeklybackup")
    private fun control(method: String) = requireNotNull(app.contentResolver.call(fixture, method, null, null))
    private fun bytes() = requireNotNull(control("read").getByteArray("bytes"))
    private fun click(text: String) {
        val node = compose.onNode(hasText(text) and hasClickAction())
        if (runCatching { node.assertIsDisplayed() }.isFailure) node.performScrollTo()
        node.performClick()
    }

    @Test fun sameDocumentTruncatesRetriesAndDisablesWithActualBackupScreen() = runBlocking {
        check(app.packageName == "app.mybooks.coverqa")
        check(app.library.dao.allBooks().isEmpty())
        val original = app.preferences.state.value
        val manager = app.weeklyBackup
        val scheduler = app.getSystemService(JobScheduler::class.java)
        val document = Uri.parse(control("create").getString("uri"))
        val book = Book(id = "weekly-fixture", title = "Sample · The Long Voyage " + "chapter ".repeat(120), author = "Sample Author")
        var connection: PlaybackConnection? = null
        try {
            app.preferences.update(original.copy(theme = ThemeMode.DARK))
            app.library.dao.save(book)
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); connection = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(connection))
            DesignCapture.openProfileSection(compose, "Backup & restore")
            val title = app.getString(R.string.weekly_backup_title)
            DesignCapture.awaitDisplayed(compose, hasText(title))
            compose.onNodeWithText(app.getString(R.string.backup_save)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.backup_open)).assertIsDisplayed()
            DesignCapture.capture(compose, "weekly-backup-off-dark", hasText(title), "Actual Backup & restore; one fixture book; weekly backup off", ThemeMode.DARK, "weekly-backup")
            compose.onNode(isToggleable()).performScrollTo().performClick()
            DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.weekly_backup_choose)))
            compose.onNodeWithText(app.getString(R.string.weekly_backup_create)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.weekly_backup_existing)).assertIsDisplayed()
            DesignCapture.pressBack()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val picker = instrumentation.addMonitor(IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*") },
                Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(document)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)), true)
            try {
                compose.onNode(isToggleable()).performScrollTo().performClick()
                click(app.getString(R.string.weekly_backup_existing))
                DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.weekly_backup_overwrite_title)))
                DesignCapture.capture(compose, "weekly-backup-confirm-dark", hasText(app.getString(R.string.weekly_backup_replace)), "Actual backup existing-file replacement confirmation; only system picker result substituted", ThemeMode.DARK, "weekly-backup")
                click(app.getString(R.string.backup_cancel))
                assertFalse(manager.state.value.enabled)
                compose.onNode(isToggleable()).performScrollTo().performClick()
                click(app.getString(R.string.weekly_backup_existing))
                click(app.getString(R.string.weekly_backup_replace))
                compose.waitUntil(10_000) { manager.state.value.enabled }
            } finally { instrumentation.removeMonitor(picker) }
            assertTrue(manager.state.value.enabled)
            assertNotNull(manager.state.value.lastSuccessAt)
            assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == document && it.isReadPermission && it.isWritePermission })
            val first = bytes()
            assertEquals(book.title, BackupCodec.decode(first.toString(Charsets.UTF_8)).books.single().title)
            val job = requireNotNull(scheduler.getPendingJob(WeeklyBackupManager.JOB_ID))
            assertTrue(job.isPersisted)
            assertTrue(job.isPeriodic)
            assertEquals(WeeklyBackupManager.WEEK_MS, job.intervalMillis)
            app.library.dao.removeBook(book)
            manager.runNow()
            val shorter = bytes()
            assertTrue("Second snapshot must exercise truncation", shorter.size < first.size)
            assertTrue(BackupCodec.decode(shorter.toString(Charsets.UTF_8)).books.isEmpty())
            assertEquals(document.toString(), app.getSharedPreferences("weekly-backup", 0).getString("uri", null))
            DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.weekly_backup_now)))
            DesignCapture.capture(compose, "weekly-backup-enabled-dark", hasText("weekly-backup-fixture.json"), "Actual Backup & restore; persisted provider document; verified second shorter snapshot", ThemeMode.DARK, "weekly-backup")
            assertTrue(WeeklyBackupManager(app).state.value.enabled)
            app.getSharedPreferences("weekly-backup", 0).edit().putLong("success", 1).commit()
            manager.runScheduled()
            assertTrue(requireNotNull(manager.state.value.lastSuccessAt) > 1L)
            assertTrue(requireNotNull(scheduler.getPendingJob(WeeklyBackupManager.JOB_ID)).isPeriodic)
            val lastSuccess = manager.state.value.lastSuccessAt
            val beforeFailure = bytes()
            control("fail")
            assertTrue(runCatching { manager.runNow() }.isFailure)
            assertEquals(lastSuccess, manager.state.value.lastSuccessAt)
            assertNotNull(manager.state.value.lastError)
            assertFalse(manager.state.value.running)
            assertArrayEquals(beforeFailure, bytes())
            DesignCapture.awaitDisplayed(compose, hasText(app.getString(R.string.weekly_backup_recovery)))
            DesignCapture.capture(compose, "weekly-backup-failure-dark", hasText(app.getString(R.string.weekly_backup_recovery)), "Actual Backup & restore; fixture provider unavailable; prior file preserved", ThemeMode.DARK, "weekly-backup")
            control("recover")
            manager.runNow()
            assertNull(manager.state.value.lastError)
            click(app.getString(R.string.weekly_backup_now))
            compose.waitUntil(10_000) { !manager.state.value.running }
            compose.onNode(isToggleable()).performScrollTo().performClick()
            compose.waitUntil(10_000) { !manager.state.value.enabled }
            assertNull(scheduler.getPendingJob(WeeklyBackupManager.JOB_ID))
            val disabled = bytes()
            manager.runNow()
            assertArrayEquals(disabled, bytes())
            assertFalse(WeeklyBackupManager(app).state.value.enabled)
        } finally {
            control("recover")
            manager.disable()
            app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) }
            app.preferences.update(original)
            connection?.let { compose.runOnUiThread { it.stop(); it.release() } }
            control("cleanup")
        }
    }
}
