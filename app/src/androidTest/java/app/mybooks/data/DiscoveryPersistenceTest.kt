package app.mybooks.data

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.sources.DiscoveryTarget
import app.mybooks.sources.catalogWorkKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Uses its own throwaway database names and an in-memory Room database. It never opens `library.db`.
 * Deterministic fakes and a manual clock replace the network and wall time.
 */
@RunWith(AndroidJUnit4::class)
class DiscoveryPersistenceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val throwaway = listOf("discovery-v1-v3-test.db", "discovery-v2-v3-test.db", "discovery-roundtrip-test.db", "discovery-reopen-test.db")

    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibraryDatabase::class.java)

    private lateinit var db: LibraryDatabase
    private lateinit var dao: LibraryDao
    private var clock = 1_000_000_000L
    private val hour = 60 * 60 * 1000L
    private val target = DiscoveryTarget("author", "Ann Writer")

    @Before fun open() {
        throwaway.forEach(context::deleteDatabase)
        db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        dao = db.library()
    }

    @After fun close() {
        db.close()
        throwaway.forEach(context::deleteDatabase)
    }

    private fun book(id: String, title: String = "Title $id", author: String = "Ann Writer", source: String = "librivox", audioUrl: String? = null) =
        CatalogBook(source, id, title, author, audioUrl = audioUrl)

    private fun repository(
        search: suspend (DiscoveryTarget) -> CatalogSearchBatch = { CatalogSearchBatch(emptyList(), emptyMap(), 0) },
        metadata: suspend (DiscoveryTarget) -> List<CatalogBook> = { emptyList() },
    ) = DiscoveryRepository(dao, search, metadata) { clock }

    private fun batch(vararg books: CatalogBook, failures: Map<String, String> = emptyMap()) = CatalogSearchBatch(books.toList(), failures, 0)

    // ---- migrations -------------------------------------------------------------------------

    private val tracks = """[{"uri":"file:///a.m4b","name":"a.m4b","duration":5000,"managed":true,"offline":false}]"""

    private fun androidx.sqlite.db.SupportSQLiteDatabase.insertV1Library() {
        execSQL("INSERT INTO books (id,title,author,description,coverUrl,sourceId,sourceBookId,series,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,acquisitionId,acquisitionUri,acquisitionKind) " +
            "VALUES ('b1','Title','Author','Desc','https://c','audible','ASIN000001','Series #1','$tracks',2,1234,1,10,20,'job','src','HTTP')")
        execSQL("INSERT INTO books (id,title,author,description,coverUrl,sourceId,sourceBookId,series,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,acquisitionId,acquisitionUri,acquisitionKind) " +
            "VALUES ('b2','Unplayed','Other','',NULL,NULL,NULL,NULL,'[]',0,0,0,30,0,NULL,NULL,NULL)")
        execSQL("INSERT INTO follows (kind,name) VALUES ('author','Someone')")
        execSQL("INSERT INTO follows (kind,name) VALUES ('series','A Series')")
    }

    private suspend fun assertLibraryIntact(database: LibraryDatabase) {
        val books = database.library().allBooks().associateBy { it.id }
        assertEquals(setOf("b1", "b2"), books.keys)
        val b1 = books.getValue("b1")
        assertEquals("Title", b1.title); assertEquals("Author", b1.author); assertEquals("Series #1", b1.series)
        assertEquals("audible", b1.sourceId); assertEquals("ASIN000001", b1.sourceBookId)
        assertEquals(1, b1.tracks.size); assertEquals("file:///a.m4b", b1.tracks.single().uri)
        assertEquals(5000L, b1.tracks.single().durationMs); assertTrue(b1.tracks.single().managed)
        // Listening progress is the user's data and must be untouched.
        assertEquals(2, b1.trackIndex); assertEquals(1234L, b1.positionMs); assertTrue(b1.finished)
        assertEquals(10L, b1.addedAt); assertEquals(20L, b1.lastPlayedAt)
        assertEquals("job", b1.acquisitionId); assertEquals("HTTP", b1.acquisitionKind)
        assertEquals(0, books.getValue("b2").trackIndex); assertFalse(books.getValue("b2").finished)
        assertEquals(setOf(Follow("author", "Someone"), Follow("series", "A Series")), database.library().observeFollows().first().toSet())
        // New tables exist and start empty.
        assertTrue(database.library().observeFeedback().first().isEmpty())
        assertNull(database.library().discoveryCache("author:ann writer"))
    }

    @Test fun version1LibrarySurvivesMigrationToVersion3() = runBlocking {
        val name = throwaway[0]
        helper.createDatabase(name, 1).apply { insertV1Library(); close() }
        helper.runMigrationsAndValidate(name, 3, true, MIGRATION_1_2, MIGRATION_2_3).apply {
            query("SELECT COUNT(*) FROM discovery_feedback").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
            query("SELECT COUNT(*) FROM books").use { assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0)) }
            close()
        }
        // Opening through Room validates the final schema and decodes tracks via the real converter.
        val opened = Room.databaseBuilder(context, LibraryDatabase::class.java, name).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6).build()
        try {
            assertLibraryIntact(opened)
            // The new tables are writable after upgrade.
            opened.library().feedback(DiscoveryFeedback("work:k", "{}", "liked", 5))
            assertEquals(listOf("work:k"), opened.library().observeFeedback().first().map { it.workKey })
        } finally { opened.close() }
    }

    @Test fun version2LibrarySurvivesMigrationToVersion3() = runBlocking {
        val name = throwaway[1]
        helper.createDatabase(name, 2).apply {
            execSQL("INSERT INTO books (id,title,author,description,coverUrl,sourceId,sourceBookId,series,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,acquisitionId,acquisitionUri,acquisitionKind,durationMs,sizeBytes,releaseDate,narrator) " +
                "VALUES ('b1','Title','Author','Desc','https://c','audible','ASIN000001','Series #1','$tracks',2,1234,1,10,20,'job','src','HTTP',7000,9000,'2020-01-02','Reader')")
            execSQL("INSERT INTO books (id,title,author,description,coverUrl,sourceId,sourceBookId,series,tracks,trackIndex,positionMs,finished,addedAt,lastPlayedAt,acquisitionId,acquisitionUri,acquisitionKind,durationMs,sizeBytes,releaseDate,narrator) " +
                "VALUES ('b2','Unplayed','Other','',NULL,NULL,NULL,NULL,'[]',0,0,0,30,0,NULL,NULL,NULL,0,0,NULL,NULL)")
            execSQL("INSERT INTO follows (kind,name) VALUES ('author','Someone')")
            execSQL("INSERT INTO follows (kind,name) VALUES ('series','A Series')")
            close()
        }
        helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3).close()
        val opened = Room.databaseBuilder(context, LibraryDatabase::class.java, name).addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6).build()
        try {
            assertLibraryIntact(opened)
            // Version 2 recording facts are preserved too.
            val b1 = opened.library().book("b1")!!
            assertEquals(7000L, b1.durationMs); assertEquals(9000L, b1.sizeBytes)
            assertEquals("2020-01-02", b1.releaseDate); assertEquals("Reader", b1.narrator)
        } finally { opened.close() }
    }

    // ---- feedback ---------------------------------------------------------------------------

    @Test fun feedbackRoundTripLatestVerdictWinsAndUndoClears() = runBlocking {
        val repo = repository()
        val a = book("a", audioUrl = "https://example.invalid/private-signed.mp3")
        assertTrue(repo.feedback.first().isEmpty())

        repo.rate(a, "liked")
        val liked = repo.feedback.first().single()
        assertEquals("liked", liked.verdict); assertEquals(a.id, liked.book.id)
        // Signed/temporary audio links are never persisted with taste.
        assertNull(liked.book.audioUrl)
        assertFalse(dao.observeFeedback().first().single().bookJson.contains("private-signed"))

        clock += 1000
        // The same work from another source/offer replaces the earlier choice instead of adding a second one.
        val sameWork = a.copy(sourceId = "audible", id = "ASIN-OTHER")
        assertEquals(catalogWorkKey(a), catalogWorkKey(sameWork))
        repo.rate(sameWork, "disliked")
        assertEquals(listOf("disliked"), repo.feedback.first().map { it.verdict })

        clock += 1000
        repo.rate(a, "hidden")
        assertEquals(listOf("hidden"), repo.feedback.first().map { it.verdict })
        assertEquals(clock, dao.observeFeedback().first().single().updatedAt)

        // Undo.
        repo.rate(a, null)
        assertTrue(repo.feedback.first().isEmpty())
        // Undo of something never rated is harmless.
        repo.rate(book("never"), null)
        assertTrue(repo.feedback.first().isEmpty())
    }

    @Test fun feedbackForDifferentWorksIsIndependentAndNewestFirst() = runBlocking {
        val repo = repository()
        val a = book("a", "Alpha"); val b = book("b", "Beta")
        repo.rate(a, "liked"); clock += 10
        repo.rate(b, "hidden"); clock += 10
        assertEquals(listOf("b", "a"), repo.feedback.first().map { it.book.id })
        repo.rate(b, null)
        assertEquals(listOf("liked"), repo.feedback.first().map { it.verdict })
        assertEquals("a", repo.feedback.first().single().book.id)
    }

    @Test fun unknownVerdictIsRejectedWithoutChangingStoredFeedback() = runBlocking {
        val repo = repository()
        val a = book("a")
        repo.rate(a, "liked")
        try { repo.rate(a, "loved"); fail("expected IllegalArgumentException") } catch (_: IllegalArgumentException) {}
        assertEquals(listOf("liked"), repo.feedback.first().map { it.verdict })
    }

    // ---- cache and offline behavior ---------------------------------------------------------

    @Test fun bulkCacheReadsAllTargetsWithoutRefreshingAndRespectsScope() = runBlocking {
        val targets = listOf("Ann Writer", "Beth Writer", "Cy Writer").map { DiscoveryTarget("author", it) }
        val searches = AtomicInteger()
        var market = "us"
        val repo = DiscoveryRepository(dao,
            search = { t -> searches.incrementAndGet(); batch(book(t.name, author = t.name)) },
            metadata = { emptyList() }, cacheScope = { market }, now = { clock })
        targets.forEach { repo.load(it) }
        clock += 13 * hour
        val cached = repo.cached(targets)
        assertEquals(targets.map { it.key }.toSet(), cached.keys)
        assertEquals("Cy Writer", cached.getValue(targets.last().key).books.single().author)
        assertEquals("Even stale bulk reads must not start network calls", 3, searches.get())
        market = "uk"
        assertTrue(repo.cached(targets).isEmpty())
        assertEquals(3, searches.get())
    }

    @Test fun freshCacheSkipsSourcesUntilExpiryOrForce() = runBlocking {
        val searches = AtomicInteger()
        val repo = repository(search = { searches.incrementAndGet(); batch(book("a")) })
        val first = repo.load(target)
        assertEquals(listOf("a"), first.books.map { it.id }); assertEquals(clock, first.checkedAt); assertNull(first.warning)
        assertEquals(1, searches.get())

        clock += 11 * hour
        val cachedNotified = mutableListOf<DiscoveryResult>()
        val second = repo.load(target) { cachedNotified += it }
        assertEquals(1, searches.get()); assertEquals(first.checkedAt, second.checkedAt)
        assertEquals(1, cachedNotified.size)

        repo.load(target, force = true)
        assertEquals(2, searches.get())
        clock += 13 * hour
        repo.load(target)
        assertEquals(3, searches.get())
    }

    @Test fun emptyFirstResultRetriesSoonInsteadOfHidingSuggestionsForTwelveHours() = runBlocking {
        val calls = AtomicInteger()
        val repo = repository(search = { if (calls.incrementAndGet() == 1) batch() else batch(book("a")) })
        assertTrue(repo.load(target).books.isEmpty())
        clock += 16 * 60 * 1000L
        assertEquals(listOf("a"), repo.load(target).books.map { it.id })
        assertEquals(2, calls.get())
    }

    @Test fun cachedResultIsDeliveredBeforeSlowRefreshAndKeepsNoAudioUrl() = runBlocking {
        val repo = repository(search = { batch(book("a", audioUrl = "https://example.invalid/a.mp3")) })
        repo.load(target)
        assertFalse(dao.discoveryCache(target.key)!!.booksJson.contains("a.mp3"))

        clock += 13 * hour
        val gate = CompletableDeferred<Unit>()
        val seen = CompletableDeferred<DiscoveryResult>()
        val slow = repository(search = { gate.await(); batch(book("b")) })
        val job = async(Dispatchers.Default) { slow.load(target, onCached = { seen.complete(it) }) }
        // Stale data is shown immediately even though the refresh is still blocked.
        assertEquals(listOf("a"), withTimeout(5_000) { seen.await() }.books.map { it.id })
        assertFalse(job.isCompleted)
        gate.complete(Unit)
        assertEquals(listOf("b"), job.await().books.map { it.id })
    }

    @Test fun staleCacheIsServedWhenEverySourceFailsAndIsNotOverwritten() = runBlocking {
        repository(search = { batch(book("a"), book("b")) }).load(target)
        val stored = dao.discoveryCache(target.key)!!

        clock += 13 * hour
        val offline = repository(search = { throw IOException("offline") }, metadata = { throw IOException("offline") })
        val seen = mutableListOf<DiscoveryResult>()
        val result = offline.load(target) { seen += it }
        assertEquals(listOf("a", "b"), result.books.map { it.id })
        assertNotNull(result.warning)
        assertEquals("Stale results keep their original check time", stored.updatedAt, result.checkedAt)
        assertEquals(1, seen.size)
        assertEquals(stored, dao.discoveryCache(target.key))
    }

    @Test fun partialFailureMergesSavedResultsAndPersistsThemKeepingTheOldCheckTime() = runBlocking {
        repository(search = { batch(book("a"), book("b")) }).load(target)
        val stored = dao.discoveryCache(target.key)!!

        clock += 13 * hour
        val partial = repository(search = { batch(book("c"), failures = mapOf("librivox" to "timeout")) })
        val result = partial.load(target)
        assertEquals(setOf("a", "b", "c"), result.books.map { it.id }.toSet())
        assertNotNull(result.warning)
        assertEquals("A partial refresh is not a successful fresh check", stored.updatedAt, result.checkedAt)

        // The merged list is durable, not just returned once.
        val row = dao.discoveryCache(target.key)!!
        assertEquals(stored.updatedAt, row.updatedAt)
        val fresh = repository(search = { throw IOException("offline") }, metadata = { throw IOException("offline") })
        val reread = fresh.cached(listOf(target)).getValue(target.key)
        assertEquals(setOf("a", "b", "c"), reread.books.map { it.id }.toSet())
        assertEquals(stored.updatedAt, reread.checkedAt)
        assertNotNull(reread.warning)
    }

    @Test fun metadataFailureAloneKeepsAndPersistsMergedResultsWithTheOldCheckTime() = runBlocking {
        repository(search = { batch(book("a")) }).load(target)
        val stored = dao.discoveryCache(target.key)!!
        clock += 13 * hour
        val result = repository(search = { batch(book("a"), book("n")) }, metadata = { throw IOException("down") }).load(target)
        assertEquals(setOf("a", "n"), result.books.map { it.id }.toSet())
        assertNotNull(result.warning)
        assertEquals(stored.updatedAt, result.checkedAt)

        assertEquals(stored.updatedAt, dao.discoveryCache(target.key)!!.updatedAt)
        val reread = repository().cached(listOf(target)).getValue(target.key)
        assertEquals(setOf("a", "n"), reread.books.map { it.id }.toSet())
        assertEquals(stored.updatedAt, reread.checkedAt)
        assertNotNull(reread.warning)
    }

    @Test fun successfulEmptyRefreshKeepsPreviousResultsAndCheckTimeWithAWarning() = runBlocking {
        repository(search = { batch(book("a"), book("b")) }).load(target)
        val stored = dao.discoveryCache(target.key)!!

        clock += 13 * hour
        // Every source answers without error but finds nothing: treated as suspect, not as "the author has no books".
        val result = repository(search = { batch() }, metadata = { emptyList() }).load(target)
        assertEquals(listOf("a", "b"), result.books.map { it.id })
        assertEquals(stored.updatedAt, result.checkedAt)
        assertNotNull(result.warning)

        val reread = repository().cached(listOf(target)).getValue(target.key)
        assertEquals(listOf("a", "b"), reread.books.map { it.id })
        assertEquals(stored.updatedAt, reread.checkedAt)
    }

    @Test fun mergedPartialResultsSurviveClosingAndReopeningTheDatabase() = runBlocking {
        val name = throwaway[3]
        fun open() = Room.databaseBuilder(context, LibraryDatabase::class.java, name).build()
        val first = open()
        val savedAt: Long
        try {
            DiscoveryRepository(first.library(), { batch(book("a")) }, { emptyList() }) { clock }.load(target)
            savedAt = first.library().discoveryCache(target.key)!!.updatedAt
            clock += 13 * hour
            val partial = DiscoveryRepository(first.library(), { batch(book("c"), failures = mapOf("librivox" to "timeout")) }, { emptyList() }) { clock }
            assertEquals(setOf("a", "c"), partial.load(target).books.map { it.id }.toSet())
        } finally { first.close() }

        val reopened = open()
        try {
            val reread = DiscoveryRepository(reopened.library(), { throw IOException("offline") }, { throw IOException("offline") }) { clock }
                .cached(listOf(target)).getValue(target.key)
            assertEquals(setOf("a", "c"), reread.books.map { it.id }.toSet())
            assertEquals(savedAt, reread.checkedAt)
            assertNotNull(reread.warning)
        } finally { reopened.close() }
    }

    @Test fun firstLoadWithNoCacheAndTotalFailureReturnsEmptyWarningAndStoresNothing() = runBlocking {
        val result = repository(search = { throw IOException("offline") }, metadata = { throw IOException("offline") }).load(target)
        assertTrue(result.books.isEmpty()); assertNotNull(result.warning)
        assertNull(dao.discoveryCache(target.key))
    }

    @Test fun partialFirstLoadIsCachedWithWarningAndRetriedSoonerThanACleanOne() = runBlocking {
        val calls = AtomicInteger()
        val repo = repository(search = { calls.incrementAndGet(); batch(book("a"), failures = mapOf("x" to "boom")) })
        val first = repo.load(target)
        assertNotNull(first.warning); assertEquals(1, calls.get())
        clock += 10 * 60 * 1000L
        repo.load(target)
        assertEquals("Still inside the 15 minute retry window", 1, calls.get())
        clock += 6 * 60 * 1000L
        repo.load(target)
        assertEquals("Warning results are retried after 15 minutes, not 12 hours", 2, calls.get())
    }

    @Test fun resultsAreFilteredToTargetAndDeduplicatedAcrossSearchAndMetadata() = runBlocking {
        val repo = repository(
            search = { batch(book("a"), book("x", author = "Someone Else"), book("a")) },
            metadata = { listOf(book("a"), book("m", source = "audiobookdb")) },
        )
        val result = repo.load(target)
        assertEquals(listOf("librivox:a", "audiobookdb:m").sorted(), result.books.map { "${it.sourceId}:${it.id}" }.sorted())
        assertNull(result.warning)
    }

    // ---- cancellation -----------------------------------------------------------------------

    @Test fun cancellingLoadCancelsSourceWorkAndLeavesCacheUntouched() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val metadataStarted = CompletableDeferred<Unit>()
        val searchCancelled = CompletableDeferred<Unit>()
        val metadataCancelled = CompletableDeferred<Unit>()
        val repo = repository(
            search = { started.complete(Unit); try { CompletableDeferred<Unit>().await(); batch() } catch (e: CancellationException) { searchCancelled.complete(Unit); throw e } },
            metadata = { metadataStarted.complete(Unit); try { CompletableDeferred<Unit>().await(); emptyList() } catch (e: CancellationException) { metadataCancelled.complete(Unit); throw e } },
        )
        val job = launch(Dispatchers.Default) { repo.load(target) }
        withTimeout(5_000) { started.await(); metadataStarted.await() }
        job.cancel()
        withTimeout(5_000) { job.join(); searchCancelled.await(); metadataCancelled.await() }
        assertTrue(job.isCancelled)
        assertNull("A cancelled load must not be recorded as a source failure", dao.discoveryCache(target.key))
    }

    @Test fun cancellationFromASourceIsRethrownNotTurnedIntoAWarning() = runBlocking {
        repository(search = { batch(book("a")) }).load(target)
        clock += 13 * hour
        val stored = dao.discoveryCache(target.key)!!
        val repo = repository(search = { throw CancellationException("stop") }, metadata = { emptyList() })
        try {
            withTimeout(5_000) { repo.load(target) }
            fail("expected cancellation to propagate")
        } catch (e: CancellationException) {
            // Either the injected cancellation or the parent scope's; it must not become a stale-cache result.
        }
        assertEquals(stored, dao.discoveryCache(target.key))
    }
    @Test fun pastReadRatingAndUndoPreserveExistingRecordingAndOverlayProgress() = runBlocking {
        val candidate = book("recording")
        val original = Book(id = "local", title = candidate.title, author = candidate.author,
            sourceId = "import", sourceBookId = "original", tracks = listOf(AudioTrack("content://original", "Imported audio")),
            acquisitionId = "download-job", acquisitionUri = "source-reference", acquisitionKind = "HTTP")
        dao.save(original)
        dao.persistProgress(PlaybackProgress(original.id, 2, 12345, 789))
        val before = dao.book(original.id)!!
        val repo = repository()
        val undo = repo.rateFinished(candidate, "disliked")
        assertEquals(before.copy(finished = true), dao.book(original.id))
        assertEquals(1, dao.allBooks().size)
        repo.undoFinishedRating(undo)
        assertEquals(before, dao.book(original.id))
        assertTrue(dao.allFeedback().isEmpty())
    }

    @Test fun pastReadUndoRemovesOnlyPristineNewRowsAndPreservesReferences() = runBlocking {
        val repo = DiscoveryRepository(dao, { batch() }, { emptyList() }, canRemoveRatingRecord = { true }, now = { clock })
        val pristine = repo.rateFinished(book("pristine"), "liked")
        repo.undoFinishedRating(pristine)
        assertTrue(dao.allBooks().isEmpty())
        val bookmarked = repo.rateFinished(book("bookmarked"), "liked")
        val row = dao.allBooks().single()
        dao.saveBookmark(Bookmark(bookId = row.id, title = "Keep this note", note = "User note", trackIndex = 0, positionMs = 0))
        repo.undoFinishedRating(bookmarked)
        assertEquals(row.id, dao.allBooks().single().id)
        assertEquals("User note", dao.allBookmarks().single().note)
        val played = repo.rateFinished(book("played"), "disliked")
        val playedRow = dao.allBooks().first { it.title == "Title played" }
        dao.persistProgress(PlaybackProgress(playedRow.id, 1, 555, 444))
        repo.undoFinishedRating(played)
        assertEquals(555L, dao.book(playedRow.id)!!.positionMs)
        assertTrue(dao.book(playedRow.id)!!.finished)
    }

    @Test fun clearedRatingRestoresCompletionAndUndoRestoresVerdictWhileLaterChoiceWins() = runBlocking {
        val repo = repository()
        val candidate = book("clear")
        repo.rateFinished(candidate, "liked")
        clock++
        val clear = repo.rateFinished(candidate, null)
        assertFalse(dao.allBooks().single().finished)
        assertTrue(dao.allFeedback().isEmpty())
        repo.undoFinishedRating(clear)
        assertEquals("liked", dao.allFeedback().single().verdict)
        clock++
        val down = repo.rateFinished(candidate, "disliked")
        clock++
        repo.rateFinished(candidate, "liked")
        repo.undoFinishedRating(down)
        assertEquals("liked", dao.allFeedback().single().verdict)
    }

    private fun removableRatingRepository() = DiscoveryRepository(dao, { batch() }, { emptyList() }, canRemoveRatingRecord = { true }, now = { clock++ })

    @Test fun unheartAfterDatabaseReopenRestoresAbsentMembershipAndUndoCanRestoreRating() = runBlocking {
        db.close()
        db = Room.databaseBuilder(context, LibraryDatabase::class.java, "discovery-reopen-test.db").build()
        dao = db.library()
        val candidate = book("restart-rating")
        removableRatingRepository().rateFinished(candidate, "liked")
        val id = dao.allBooks().single().id
        db.close()
        db = Room.databaseBuilder(context, LibraryDatabase::class.java, "discovery-reopen-test.db").build()
        dao = db.library()
        val repo = removableRatingRepository()
        val clear = repo.rateFinished(candidate, null)
        assertTrue(dao.allBooks().isEmpty())
        assertTrue(dao.allFeedback().isEmpty())
        repo.undoFinishedRating(clear)
        assertEquals(id, dao.allBooks().single().id)
        assertTrue(dao.allBooks().single().finished)
        assertEquals("liked", dao.allFeedback().single().verdict)
        repo.rate(candidate, null)
        assertTrue(dao.allBooks().isEmpty())
    }

    @Test fun ratingSwitchesKeepFirstImportedCompletionBaselineAndRecordingData() = runBlocking {
        val candidate = book("imported-baseline")
        val imported = Book(id = "imported", title = candidate.title, author = candidate.author, finished = false,
            sourceId = "import", tracks = listOf(AudioTrack("content://original", "Imported original")), narrator = "Original narrator")
        dao.save(imported)
        val repo = removableRatingRepository()
        repo.rate(candidate, "liked")
        val origin = ratingOrigin(dao.allFeedback().single())
        repo.rateFinished(candidate, "disliked")
        assertEquals(origin, ratingOrigin(dao.allFeedback().single()))
        removableRatingRepository().rateFinished(candidate, null)
        assertEquals(imported, dao.book(imported.id))
        dao.finish(imported.id, true)
        repo.rateFinished(candidate, "liked")
        repo.rateFinished(candidate, null)
        assertTrue(dao.book(imported.id)!!.finished)
    }

    @Test fun clearKeepsAudioBookmarksEditsPlaybackAndExplicitIndependentSave() = runBlocking {
        val repo = removableRatingRepository()
        val audio = book("keep-audio")
        repo.rateFinished(audio, "liked")
        val audioRow = dao.allBooks().single()
        dao.updateTracks(audioRow.id, listOf(AudioTrack("content://download", "Downloaded audio", managed = true)))
        dao.saveBookmark(Bookmark(bookId = audioRow.id, title = "Note", note = "Keep me", trackIndex = 0, positionMs = 0))
        repo.rateFinished(audio, null)
        assertEquals("content://download", dao.book(audioRow.id)!!.tracks.single().uri)
        assertEquals("Keep me", dao.allBookmarks().single().note)
        val saved = book("explicit-save")
        repo.rateFinished(saved, "liked")
        val savedRow = dao.allBooks().first { it.title == saved.title }
        dao.protectRatingRecord(savedRow.id)
        repo.rateFinished(saved, null)
        assertFalse(dao.book(savedRow.id)!!.finished)
        val completed = book("explicit-completion")
        repo.rateFinished(completed, "liked")
        val completedRow = dao.allBooks().first { it.title == completed.title }
        dao.protectRatingRecord(completedRow.id, completion = true)
        repo.rateFinished(completed, null)
        assertTrue(dao.book(completedRow.id)!!.finished)
        val played = book("later-playback")
        repo.rateFinished(played, "liked")
        val playedRow = dao.allBooks().first { it.title == played.title }
        dao.persistProgress(PlaybackProgress(playedRow.id, 0, 500, 100))
        repo.rateFinished(played, null)
        assertEquals(500L, dao.book(playedRow.id)!!.positionMs)
        assertTrue(dao.book(playedRow.id)!!.finished)
    }

    @Test fun legacyAndPortableFeedbackWithoutOriginNeverInferDeletionOrCompletion() = runBlocking {
        val candidate = book("legacy")
        val existing = Book(title = candidate.title, author = candidate.author, finished = true)
        dao.save(existing)
        val plain = DiscoveryFeedback(catalogWorkKey(candidate), kotlinx.serialization.json.Json.encodeToString(app.mybooks.sources.CatalogBook.serializer(), candidate), "liked", clock)
        dao.feedback(plain)
        removableRatingRepository().rateFinished(candidate, null)
        assertEquals(existing, dao.book(existing.id))
        val restored = book("portable")
        removableRatingRepository().rateFinished(restored, "liked")
        val portable = withoutRatingOrigin(dao.allFeedback().single())
        assertNull(ratingOrigin(portable))
        dao.feedback(portable)
        val row = dao.allBooks().first { it.title == restored.title }
        removableRatingRepository().rateFinished(restored, null)
        assertEquals(row, dao.book(row.id))
    }

    @Test fun undoClearingNeverOverwritesAnIndependentCompletionDecisionEvenAtSameFlag() = runBlocking {
        val candidate = book("clear-manual-fence")
        val original = Book(title = candidate.title, author = candidate.author, finished = false)
        dao.save(original)
        val repo = removableRatingRepository()
        repo.rateFinished(candidate, "liked")
        val clear = repo.rateFinished(candidate, null)
        assertFalse(dao.book(original.id)!!.finished)
        dao.protectRatingRecord(original.id, completion = true)
        dao.finish(original.id, false)
        repo.undoFinishedRating(clear)
        assertFalse(dao.book(original.id)!!.finished)
        assertEquals("liked", dao.allFeedback().single().verdict)
        repo.rateFinished(candidate, null)
        assertFalse(dao.book(original.id)!!.finished)
    }

    @Test fun aLaterSameMillisecondRatingWinsOverAnOldUndoAcrossClear() = runBlocking {
        val candidate = book("same-clock")
        val repo = DiscoveryRepository(dao, { batch() }, { emptyList() }, canRemoveRatingRecord = { true }, now = { 42L })
        val old = repo.rateFinished(candidate, "liked")
        repo.rateFinished(candidate, null)
        repo.rateFinished(candidate, "liked")
        repo.undoFinishedRating(old)
        assertEquals("liked", dao.allFeedback().single().verdict)
        assertTrue(dao.allBooks().single().finished)
    }

    @org.junit.Test fun seriesAliasDetailsAreBoundedVerifiedAndUsableFromCache() = runBlocking {
        val series = DiscoveryTarget("series", "Saga", "Ann Writer")
        val named = book("named", "Across the River").copy(series = "Saga #1")
        val aliases = (1..4).map { book("abb-$it", "Saga", source = "audiobookbay") }
        val calls = AtomicInteger()
        val repo = DiscoveryRepository(dao, { batch(named, *aliases.toTypedArray()) }, { emptyList() },
            recordingDetail = { candidate ->
                calls.incrementAndGet()
                candidate.copy(abbEvidence = app.mybooks.sources.AbbRecordingEvidence(candidate.title, candidate.author,
                    listOf("Saga Across the River Book 1 - 01.mp3")))
            }, now = { clock })
        val result = repo.load(series)
        assertEquals(3, calls.get())
        assertEquals(4, result.books.size)
        assertTrue(result.books.filter { it.sourceId == "audiobookbay" }.all { it.series == null && it.title == "Saga" })
        val cached = DiscoveryRepository(dao, { error("must use cache") }, { error("must use cache") },
            recordingDetail = { error("must use cached proof") }, now = { clock }).load(series)
        assertEquals(result.books, cached.books)
        assertEquals(result.books, repo.cached(listOf(series)).getValue(series.key).books)
        assertTrue(cached.books.filter { it.sourceId == "audiobookbay" }.all { app.mybooks.sources.verifiedAbbReference(it, named) })
    }

    @org.junit.Test fun legacySeriesCacheCannotHideNewVerifiedAliases() = runBlocking {
        val series = DiscoveryTarget("series", "Saga", "Ann Writer")
        dao.cacheDiscovery(DiscoveryCache(series.key, "{\"books\":[],\"checkedAt\":$clock}", clock))
        val named = book("named", "Across the River").copy(series = "Saga #1")
        val calls = AtomicInteger()
        val result = DiscoveryRepository(dao, { calls.incrementAndGet(); batch(named) }, { emptyList() }, now = { clock }).load(series)
        assertEquals(1, calls.get())
        assertEquals(listOf(named), result.books)
    }

    @org.junit.Test fun legacySeriesCacheRemainsAvailableWhenRefreshIsOffline() = runBlocking {
        val series = DiscoveryTarget("series", "Saga", "Ann Writer")
        val named = book("named", "Across the River").copy(series = "Saga #1")
        val previous = DiscoveryResult(listOf(named), clock)
        dao.cacheDiscovery(DiscoveryCache(series.key,
            kotlinx.serialization.json.Json.encodeToString(DiscoveryResult.serializer(), previous), clock))
        val repo = DiscoveryRepository(dao, { throw IOException("offline") }, { throw IOException("offline") }, now = { clock })
        assertEquals(previous.books, repo.cached(listOf(series)).getValue(series.key).books)
        assertEquals(previous.books, repo.load(series).books)
    }

}
