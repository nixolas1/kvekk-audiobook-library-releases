package app.mybooks

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.mybooks.data.Book
import app.mybooks.sources.audiobookshelf.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** No network: disconnected output events must retain their real clock/position through restart. */
@RunWith(AndroidJUnit4::class)
class AudiobookshelfStatsPersistenceTest {
    @Test fun offlineSpeedAndSeekKeepFirstObservedStartAndEventTime() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AudiobookApp>()
        check(app.packageName == "app.mybooks.redesignqa") { "Requires isolated QA package" }
        val store = AudiobookshelfStore(app)
        val original = store.read()
        val book = Book(title = "Offline statistics fixture")
        app.library.dao.save(book)
        val connection = AudiobookshelfConnection(endpoint = "https://fixture.invalid/abs/", accountId = "stats-user", username = "Fixture", connected = false)
        store.write(AudiobookshelfState(connection = connection, mappings = listOf(AudiobookshelfMapping(connection.id,
            connection.accountId, "library", "item", book.id, "revision", listOf(600_000, 600_000)))))
        try {
            val repository = AudiobookshelfRepository(app, app.library)
            repository.recordProgress(book.id, 0, 122_000, listenedMs = 1000, eventAt = 51_000,
                startTrack = 0, startPosition = 120_000, startedAt = 50_000)
            repository.recordProgress(book.id, 1, 300_000, intent = "seek", eventAt = 52_000)
            repository.recordProgress(book.id, 1, 303_000, listenedMs = 1000, eventAt = 53_000,
                startTrack = 1, startPosition = 300_000, startedAt = 52_000)
            val restarted = AudiobookshelfRepository(app, app.library)
            val pending = restarted.state.value.pending.single()
            assertEquals(2_000L, pending.listenedMs)
            assertEquals(120_000L, pending.startPositionMs)
            assertEquals(50_000L, pending.startedAt)
            assertEquals(53_000L, pending.updatedAt)
            assertEquals(903_000L, pending.position.positionMs)
            assertEquals(repository.deviceId, restarted.deviceId)
            assertEquals(repository.deviceId, AudiobookshelfStore(app).deviceId())
            // A delayed older journal write must not move the latest event backwards.
            restarted.recordProgress(book.id, 0, 123_000, intent = "seek", eventAt = 51_500)
            assertEquals(903_000L, restarted.state.value.pending.single().position.positionMs)
            assertEquals(53_000L, restarted.state.value.pending.single().updatedAt)
        } finally {
            app.library.dao.removeBook(book)
            store.write(original)
        }
    }
}
