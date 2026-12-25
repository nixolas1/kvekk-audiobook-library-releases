package app.mybooks.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import app.mybooks.sources.MetadataText
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.PublicShelfBook
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.discoveryBook
import app.mybooks.playback.AudibleEncryptedPlayback
import java.util.UUID

/** File presence is independent of reading status. Ordinary removal preserves imported originals; explicit reviewed deletion is separate. */
@kotlinx.serialization.Serializable
data class AudioTrack(val uri: String, val name: String, val durationMs: Long = 0, val managed: Boolean = false, val offlinePackage: Boolean = false, val sizeBytes: Long = 0, val chapters: List<app.mybooks.playback.RawChapter> = emptyList())

@Entity(tableName = "books")
@kotlinx.serialization.Serializable
data class Book(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val author: String = "Unknown author",
    val description: String = "",
    val coverUrl: String? = null,
    val sourceId: String? = null,
    val sourceBookId: String? = null,
    val series: String? = null,
    val tracks: List<AudioTrack> = emptyList(),
    val trackIndex: Int = 0,
    val positionMs: Long = 0,
    val finished: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
    val lastPlayedAt: Long = 0,
    val acquisitionId: String? = null,
    val acquisitionUri: String? = null,
    val acquisitionKind: String? = null,
    /** Source that supplied successfully attached audio, independent of refreshed catalog metadata. */
    val acquisitionSourceId: String? = null,
    /** Total running time / bytes; 0 = unknown. Kept when audio files are removed so the library still shows them. */
    @ColumnInfo(defaultValue = "0") val durationMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val sizeBytes: Long = 0,
    /** ISO yyyy-MM-dd, null = unknown. */
    val releaseDate: String? = null,
    val narrator: String? = null,
)

@Entity(tableName = "follows", primaryKeys = ["kind", "name"])
@kotlinx.serialization.Serializable
data class Follow(val kind: String, val name: String)

/** Explicit taste, independent of ownership and listening completion. Latest choice replaces the old one. */
@Entity(tableName = "discovery_feedback")
@kotlinx.serialization.Serializable
data class DiscoveryFeedback(@PrimaryKey val workKey: String, val bookJson: String, val verdict: String, val updatedAt: Long)

@Entity(tableName = "discovery_cache")
data class DiscoveryCache(@PrimaryKey val cacheKey: String, val booksJson: String, val updatedAt: Long)

class TrackConverter {
    @TypeConverter fun encode(tracks: List<AudioTrack>): String = JSONArray().apply {
        val encoder = app.mybooks.downloads.ChapterMetadata.Encoder()
        tracks.forEach { put(JSONObject().put("uri", it.uri).put("name", it.name).put("duration", it.durationMs).put("managed", it.managed).put("offline", it.offlinePackage).put("size", it.sizeBytes).put("chapters", encoder.encode(it.chapters))) }
    }.toString()
    @TypeConverter fun decode(json: String): List<AudioTrack> = runCatching {
        JSONArray(json).let { array -> (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val uri = item.optString("uri").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AudioTrack(uri, item.optString("name", "Audio file"), item.optLong("duration").coerceAtLeast(0),
                item.optBoolean("managed"), item.optBoolean("offline"), item.optLong("size").coerceAtLeast(0), app.mybooks.downloads.ChapterMetadata.decode(item.optJSONArray("chapters")))
        } }
    }.getOrDefault(emptyList())

}

@Entity(tableName = "playback_progress", foreignKeys = [ForeignKey(entity = Book::class,
    parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)])
data class PlaybackProgress(@PrimaryKey val bookId: String, val track: Int, val position: Long, val playedAt: Long)

@Entity(tableName = "bookmarks", indices = [Index("bookId")], foreignKeys = [ForeignKey(entity = Book::class,
    parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)])
@kotlinx.serialization.Serializable
data class Bookmark(@PrimaryKey val id: String = UUID.randomUUID().toString(), val bookId: String,
    val title: String, val note: String = "", val trackIndex: Int, val positionMs: Long, val createdAt: Long = System.currentTimeMillis())

@Dao
interface LibraryDao {
    @Query("SELECT EXISTS(SELECT 1 FROM library_lists)") suspend fun hasCustomList(): Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks)") suspend fun hasBookmark(): Boolean
    @Query("SELECT * FROM library_lists ORDER BY createdAt, id") fun observeLists(): Flow<List<LibraryList>>
    @Query("SELECT * FROM library_lists ORDER BY createdAt, id") suspend fun allLists(): List<LibraryList>
    @Query("SELECT * FROM library_list_memberships") fun observeListMemberships(): Flow<List<LibraryListMembership>>
    @Query("SELECT * FROM library_list_memberships") suspend fun allListMemberships(): List<LibraryListMembership>
    @Query("SELECT DISTINCT listId FROM library_list_memberships WHERE bookId IN (:bookIds)")
    suspend fun listIdsForBooks(bookIds: Set<String>): List<String>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertList(list: LibraryList)
    @Query("UPDATE library_lists SET name = :name WHERE id = :id") suspend fun renameList(id: String, name: String): Int
    @Query("DELETE FROM library_lists WHERE id = :id") suspend fun deleteList(id: String)
    @Query("DELETE FROM library_lists") suspend fun deleteAllLists()
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addListMembership(membership: LibraryListMembership)
    @Query("DELETE FROM library_list_memberships WHERE bookId = :bookId") suspend fun clearBookLists(bookId: String)

    @Query("SELECT * FROM books ORDER BY lastPlayedAt DESC, addedAt DESC") fun observeBooks(): Flow<List<Book>>
    @Query("SELECT * FROM books WHERE id = :id") suspend fun storedBook(id: String): Book?
    @Query("SELECT * FROM playback_progress WHERE bookId = :id") suspend fun savedProgress(id: String): PlaybackProgress?
    @Query("SELECT * FROM playback_progress") suspend fun allProgress(): List<PlaybackProgress>
    @Upsert suspend fun persistProgress(progress: PlaybackProgress)
    @Query("INSERT OR REPLACE INTO playback_progress (bookId, track, position, playedAt) SELECT :id, :track, :position, :now WHERE EXISTS (SELECT 1 FROM books WHERE id = :id)")
    suspend fun persistPlayback(id: String, track: Int, position: Long, now: Long)
    @Query("DELETE FROM playback_progress WHERE bookId = :id") suspend fun clearProgress(id: String)
    @Transaction suspend fun book(id: String): Book? = storedBook(id)?.normalizedMetadata()?.withProgress(savedProgress(id))
    @Query("SELECT * FROM books") suspend fun storedBooks(): List<Book>
    @Transaction suspend fun allBooks(): List<Book> {
        val progress = allProgress().associateBy { it.bookId }
        return storedBooks().map { it.normalizedMetadata().withProgress(progress[it.id]) }
    }
    @Query("UPDATE books SET series = :series WHERE id = :id")
    suspend fun persistSeries(id: String, series: String)
    suspend fun updateSeries(id: String, series: String) = persistSeries(id, MetadataText.line(series, MetadataText.MAX_SERIES))
    @Query("UPDATE books SET coverUrl = :url WHERE id = :id")
    suspend fun updateCover(id: String, url: String): Int
    @Upsert suspend fun persistBook(book: Book)
    suspend fun save(book: Book) = persistBook(book.normalizedMetadata())
    @Query("UPDATE books SET trackIndex = :track, positionMs = :position, lastPlayedAt = :now WHERE id = :id")
    suspend fun checkpoint(id: String, track: Int, position: Long, now: Long)
    @Transaction suspend fun progress(id: String, track: Int, position: Long, now: Long) {
        checkpoint(id, track, position, now)
        clearProgress(id)
    }
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY trackIndex, positionMs, createdAt") fun observeBookmarks(bookId: String): Flow<List<Bookmark>>
    @Query("SELECT * FROM bookmarks") fun observeAllBookmarks(): Flow<List<Bookmark>>
    @Query("SELECT * FROM bookmarks") suspend fun allBookmarks(): List<Bookmark>
    @Upsert suspend fun saveBookmark(bookmark: Bookmark)
    @Query("DELETE FROM bookmarks WHERE id = :id") suspend fun deleteBookmark(id: String)
    @Query("SELECT * FROM follows") suspend fun allFollows(): List<Follow>
    @Query("SELECT * FROM discovery_feedback") suspend fun allFeedback(): List<DiscoveryFeedback>
    @Query("SELECT * FROM discovery_feedback WHERE workKey = :key") suspend fun feedbackForWork(key: String): DiscoveryFeedback?
    @Query("SELECT * FROM discovery_cache WHERE cacheKey LIKE 'rating-clear:%'") suspend fun ratingClearCaches(): List<DiscoveryCache>
    @Query("DELETE FROM discovery_cache WHERE cacheKey = :key") suspend fun removeDiscoveryCache(key: String)
    @Query("SELECT * FROM discovery_feedback WHERE bookJson LIKE :pattern ESCAPE '\\'") suspend fun feedbackContaining(pattern: String): List<DiscoveryFeedback>
    @Query("UPDATE books SET finished = :finished WHERE id = :id") suspend fun finish(id: String, finished: Boolean)
    @Query("UPDATE books SET tracks = :tracks WHERE id = :id") suspend fun updateTracks(id: String, tracks: List<AudioTrack>)
    @Query("UPDATE books SET tracks = :tracks, durationMs = :durationMs, sizeBytes = :sizeBytes WHERE id = :id")
    suspend fun updateMeasured(id: String, tracks: List<AudioTrack>, durationMs: Long, sizeBytes: Long)
    @Query("SELECT * FROM books WHERE tracks LIKE '%' || :uri || '%'") suspend fun booksWithTrackUri(uri: String): List<Book>
    @Query("SELECT * FROM follows ORDER BY name") fun observeFollows(): Flow<List<Follow>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun follow(follow: Follow)
    @Delete suspend fun unfollow(follow: Follow)
    @Query("SELECT * FROM discovery_feedback ORDER BY updatedAt DESC") fun observeFeedback(): Flow<List<DiscoveryFeedback>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun feedback(value: DiscoveryFeedback)
    @Query("DELETE FROM discovery_feedback WHERE workKey = :key") suspend fun clearFeedback(key: String)
    /** Preserve the first active rating's ownership/completion baseline across verdict switches. */
    @Transaction suspend fun rateFinishedBook(book: CatalogBook, value: DiscoveryFeedback, cleared: Boolean = false,
        removableIds: Set<String> = emptySet()): FinishedRatingUndo {
        val existing = allBooks()
        val previous = feedbackForWork(value.workKey)
        val previousOrigin = ratingOrigin(previous)
        val changes = mutableListOf<RatingBookChange>()
        if (cleared) {
            previousOrigin?.records.orEmpty().forEach { origin ->
                val current = existing.firstOrNull { it.id == origin.id } ?: return@forEach
                if (current.id in removableIds && ratingAdditionIsPristine(origin, current) && savedProgress(current.id) == null && allBookmarks().none { it.bookId == current.id }) {
                    removeBook(current); changes += RatingBookChange(current, null)
                } else ratingRestoredFlag(origin, current)?.takeIf { it != current.finished }?.let { restored ->
                    finish(current.id, restored); changes += RatingBookChange(current, current.copy(finished = restored))
                }
            }
            clearFeedback(value.workKey)
            val clearedEvent = newRatingEvent(value)
            cacheDiscovery(ratingClearCache(value.workKey, RatingClearFence(ratingEvent(clearedEvent)!!, changes.mapNotNull { (it.after ?: it.before)?.id }.toSet()), value.updatedAt))
            return FinishedRatingUndo(clearedEvent, previous, SeriesReadUndo(emptyList(), emptyList()), true, changes)
        }
        val alreadyActive = previous?.verdict in setOf("liked", "disliked")
        val origin = if (alreadyActive) previousOrigin else {
            val plan = planBookRead(existing, book)
            val before = existing.filter { it.id in plan.finishedIds }
            before.forEach { old ->
                if (!old.finished) { finish(old.id, true); changes += RatingBookChange(old, old.copy(finished = true)) }
            }
            plan.additions.forEach { save(it); changes += RatingBookChange(null, it) }
            RatingOrigin(before.map { ratingRecordOrigin(it, it.copy(finished = true)) } + plan.additions.map { ratingRecordOrigin(null, it) })
        }
        removeDiscoveryCache(ratingClearKey(value.workKey))
        val stored = withRatingOrigin(newRatingEvent(value), origin)
        feedback(stored)
        return FinishedRatingUndo(stored, previous, SeriesReadUndo(changes.mapNotNull { it.before }, changes.filter { it.before == null }.mapNotNull { it.after }), false, changes)
    }

    /** Explicit library saves and completion decisions supersede a rating's contribution. */
    @Transaction suspend fun protectRatingRecord(id: String, completion: Boolean = false) {
        val current = book(id) ?: return
        val direct = feedbackForWork(catalogWorkKey(current.discoveryBook()))
        val matching = if (ratingOrigin(direct)?.records?.any { it.id == id } == true) listOf(direct!!)
            else feedbackContaining(ratingIdPattern(id))
        protectRatingValues(matching, setOf(id), completion)
        protectRatingClearFences(setOf(id), completion)
    }
    /** Bulk independent imports make one feedback pass, not one pass per imported record. */
    @Transaction suspend fun protectRatingRecords(ids: Set<String>, completion: Boolean = false) {
        if (ids.isNotEmpty()) { protectRatingValues(allFeedback(), ids, completion); protectRatingClearFences(ids, completion) }
    }
    suspend fun protectRatingValues(values: List<DiscoveryFeedback>, ids: Set<String>, completion: Boolean) {
        values.forEach { value ->
            val origin = ratingOrigin(value) ?: return@forEach
            if (origin.records.none { it.id in ids }) return@forEach
            val updated = origin.copy(records = origin.records.map { record ->
                if (record.id !in ids) record else record.copy(retainMembership = true, ownsCompletion = record.ownsCompletion && !completion)
            })
            feedback(withRatingOrigin(value, updated))
        }
    }

    suspend fun protectRatingClearFences(ids: Set<String>, completion: Boolean) {
        ratingClearCaches().forEach { cache ->
            val fence = ratingClearFence(cache) ?: return@forEach
            val affected = ids.intersect(fence.ids)
            if (affected.isEmpty()) return@forEach
            val updated = fence.copy(retained = fence.retained + affected,
                completionOverrides = fence.completionOverrides + if (completion) affected else emptySet())
            cacheDiscovery(cache.copy(booksJson = kotlinx.serialization.json.Json.encodeToString(RatingClearFence.serializer(), updated)))
        }
    }

    @Transaction suspend fun undoFinishedBookRating(undo: FinishedRatingUndo, removableIds: Set<String> = emptySet()) {
        val active = feedbackForWork(undo.after.workKey)
        if (!ratingEventMatches(active, undo.after.takeUnless { undo.cleared })) return
        val activeOrigin = ratingOrigin(active)
        val fence = if (undo.cleared) ratingClearFence(discoveryCache(ratingClearKey(undo.after.workKey))) else null
        val clearFenceMatches = !undo.cleared || fence?.event == ratingEvent(undo.after)
        val guardedChanges = if (clearFenceMatches) undo.changes else emptyList()
        guardedChanges.asReversed().forEach { change ->
            val before = change.before
            val after = change.after
            val id = (after ?: before)!!.id
            val current = book(id)
            when {
                before == null && after != null && current != null -> {
                    val origin = activeOrigin?.records?.firstOrNull { it.id == id }
                    if (origin != null && id in removableIds && ratingAdditionIsPristine(origin, current) && savedProgress(id) == null && allBookmarks().none { it.bookId == id }) removeBook(current)
                    else if (origin?.ownsCompletion != false && current.finished == after.finished && current.positionMs == after.positionMs && current.trackIndex == after.trackIndex && current.lastPlayedAt == after.lastPlayedAt) finish(id, false)
                }
                before != null && after == null && current == null -> {
                    if (id !in fence?.retained.orEmpty() && allBooks().none { catalogWorkKey(it.discoveryBook()) == undo.after.workKey }) save(before)
                }
                before != null && after != null && current != null -> {
                    if (id !in fence?.completionOverrides.orEmpty() && activeOrigin?.records?.firstOrNull { it.id == id }?.ownsCompletion != false && current.finished == after.finished && current.positionMs == after.positionMs && current.trackIndex == after.trackIndex && current.lastPlayedAt == after.lastPlayedAt) finish(id, before.finished)
                }
            }
        }
        if (undo.previous == null) clearFeedback(undo.after.workKey)
        else {
            val previousOrigin = activeOrigin ?: ratingOrigin(undo.previous)?.let { original ->
                original.copy(records = original.records.map { record -> record.copy(
                    retainMembership = record.retainMembership || record.id in fence?.retained.orEmpty(),
                    ownsCompletion = record.ownsCompletion && record.id !in fence?.completionOverrides.orEmpty()) })
            }
            feedback(if (previousOrigin != null && undo.previous.verdict in setOf("liked", "disliked")) withRatingOrigin(undo.previous, previousOrigin) else undo.previous)
        }
        removeDiscoveryCache(ratingClearKey(undo.after.workKey))
    }
    @Query("SELECT * FROM discovery_cache WHERE cacheKey = :key") suspend fun discoveryCache(key: String): DiscoveryCache?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun cacheDiscovery(value: DiscoveryCache)
    @Query("DELETE FROM discovery_cache WHERE updatedAt < :before") suspend fun pruneDiscoveryCache(before: Long)
    @Delete suspend fun removeBook(book: Book)
    @Query("DELETE FROM books") suspend fun deleteAllBooks()
    @Query("DELETE FROM follows") suspend fun deleteAllFollows()
    @Query("DELETE FROM discovery_feedback") suspend fun deleteAllFeedback()
    @Query("DELETE FROM discovery_cache") suspend fun deleteAllCache()
}

@Database(entities = [Book::class, Follow::class, DiscoveryFeedback::class, DiscoveryCache::class, PlaybackProgress::class, Bookmark::class, LibraryList::class, LibraryListMembership::class], version = 6, exportSchema = true)
@TypeConverters(TrackConverter::class)
abstract class LibraryDatabase : RoomDatabase() { abstract fun library(): LibraryDao }

/** Purely additive: every existing row keeps all of its data; new columns start unknown (0 / NULL). */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE books ADD COLUMN sizeBytes INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE books ADD COLUMN releaseDate TEXT")
        db.execSQL("ALTER TABLE books ADD COLUMN narrator TEXT")
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS discovery_feedback (workKey TEXT NOT NULL PRIMARY KEY, bookJson TEXT NOT NULL, verdict TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS discovery_cache (cacheKey TEXT NOT NULL PRIMARY KEY, booksJson TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS playback_progress (bookId TEXT NOT NULL PRIMARY KEY, track INTEGER NOT NULL, position INTEGER NOT NULL, playedAt INTEGER NOT NULL, FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (id TEXT NOT NULL PRIMARY KEY, bookId TEXT NOT NULL, title TEXT NOT NULL, note TEXT NOT NULL, trackIndex INTEGER NOT NULL, positionMs INTEGER NOT NULL, createdAt INTEGER NOT NULL, FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_bookId ON bookmarks(bookId)")
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE books ADD COLUMN acquisitionSourceId TEXT")
    }
}

fun Book.withProgress(progress: PlaybackProgress?): Book = if (progress == null) this else
    copy(trackIndex = progress.track, positionMs = progress.position, lastPlayedAt = progress.playedAt)

data class FolderScanResult(val added: Int, val visited: Int, val skipped: Int) {
    val summary: String get() = "Added $added audiobooks." + if (skipped > 0) " Skipped $skipped folders. Select those folders separately to continue." else ""
}

data class PublicShelfImportSummary(val added: Int, val alreadyPresent: Int)

internal data class PublicShelfImportPlan(val additions: List<Book>, val alreadyPresent: Int)

/** Plan against one library snapshot so a shelf cannot duplicate a source record or an existing work. */
internal fun planPublicShelfImport(existing: List<Book>, items: List<PublicShelfBook>): PublicShelfImportPlan {
    val identities = existing.mapNotNull { book ->
        val source = book.sourceId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val sourceBook = book.sourceBookId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        source to sourceBook
    }.toMutableSet()
    val works = existing.mapTo(mutableSetOf()) { book ->
        catalogWorkKey(CatalogBook(book.sourceId.orEmpty(), book.sourceBookId ?: book.id, book.title, book.author))
    }
    val additions = mutableListOf<Book>()
    var alreadyPresent = 0
    items.forEach { item ->
        val candidate = item.book
        require(candidate.sourceId.isNotBlank() && candidate.id.isNotBlank() && candidate.title.isNotBlank()) {
            "Public shelf books need a source, book ID and title."
        }
        val identity = candidate.sourceId to candidate.id
        val work = catalogWorkKey(candidate)
        if (identity in identities || work in works) {
            alreadyPresent++
        } else {
            additions += Book(title = candidate.title, author = candidate.author,
                description = candidate.description, coverUrl = candidate.coverUrl,
                sourceId = candidate.sourceId, sourceBookId = candidate.id, series = candidate.series,
                finished = item.shelves.any { it.equals("read", ignoreCase = true) })
            identities += identity
            works += work
        }
    }
    return PublicShelfImportPlan(additions, alreadyPresent)
}

/** Portable backups retain chapter hints without pretending their audio is available on this phone. */
val Book.hasAudio: Boolean get() = tracks.isNotEmpty() && tracks.all { !it.uri.startsWith("missing:") }

/** Complete audio that can play without fetching a remote track. Offline packages retain remote URIs. */
val Book.isOnDevice: Boolean get() = hasAudio && tracks.all { track ->
    track.offlinePackage || track.uri.substringBefore(':').lowercase() in setOf("file", "content", "audible-offline")
}

/** At least one playable track needs the network; saved catalog records alone do not prove access. */
val Book.isInCloud: Boolean get() = hasAudio && tracks.any { track ->
    !track.offlinePackage && track.uri.substringBefore(':').lowercase() in setOf("http", "https", "abs")
}

/** Total of known per-track values; 0 when no track has one. */
fun List<AudioTrack>.knownDurationMs(): Long = sumOf { it.durationMs.coerceAtLeast(0) }
fun List<AudioTrack>.knownSizeBytes(): Long = sumOf { it.sizeBytes.coerceAtLeast(0) }

/**
 * Row saved when download [jobId] hands over [tracks]. Identity, listening position, completion, dates and bookmarks
 * stay; the first audio on a saved book is an acquisition like any purchase and leads "Newest added". The same shape
 * serves the temporary encrypted track and its converted replacement, so the swap moves nothing else.
 */
internal fun Book.withDownloadedTracks(jobId: String, source: String, kind: String, tracks: List<AudioTrack>, sourceId: String?, now: Long): Book {
    val saved = asLibraryAddition(now)
    val addedAt = if (hasAudio) saved.addedAt else maxOf(saved.addedAt, now)
    return saved.copy(addedAt = addedAt, tracks = tracks, acquisitionId = jobId, acquisitionUri = source, acquisitionKind = kind, acquisitionSourceId = sourceId,
        durationMs = tracks.knownDurationMs().takeIf { it > 0 } ?: durationMs,
        sizeBytes = tracks.knownSizeBytes().takeIf { it > 0 } ?: sizeBytes)
}

/**
 * Refreshed source metadata applied to the local record. Keeps id, tracks, history and acquisition data;
 * values the source omits (0 / null) never erase known ones, and measured sizes/durations of local audio win
 * over a source's estimate.
 */
fun mergeBookMetadata(local: Book, remote: Book): Book {
    val measuredDuration = local.tracks.knownDurationMs()
    val measuredSize = local.tracks.knownSizeBytes()
    return local.copy(title = remote.title, author = remote.author, description = remote.description,
        coverUrl = if (isUserCover(local.coverUrl)) local.coverUrl else remote.coverUrl, series = remote.series?.takeIf(String::isNotBlank) ?: local.series, sourceId = remote.sourceId,
        durationMs = if (measuredDuration > 0) local.durationMs.takeIf { it > 0 } ?: measuredDuration else remote.durationMs.takeIf { it > 0 } ?: local.durationMs,
        sizeBytes = if (measuredSize > 0) local.sizeBytes.takeIf { it > 0 } ?: measuredSize else remote.sizeBytes.takeIf { it > 0 } ?: local.sizeBytes,
        releaseDate = remote.releaseDate ?: local.releaseDate,
        narrator = remote.narrator ?: local.narrator)
}

/** One row of a refreshed provider library: an owned entitlement plus the provider's purchase instant, null when unknown. */
data class SourceLibraryBook(val book: Book, val purchasedAt: Long? = null)

private const val DAY_MS = 86_400_000L

/** A bookmark that just became owned is observed now; a provider instant only wins when it is a real, strictly newer one. */
private fun acquiredAt(previous: Long, purchasedAt: Long?, now: Long): Long =
    if (purchasedAt == null || purchasedAt <= previous || purchasedAt % DAY_MS == 0L) now else purchasedAt

/**
 * Applies a refreshed provider library, newest first, to one snapshot and returns the rows to save.
 * An already-owned row keeps its addition date unless the provider reports a strictly newer purchase.
 * A saved-for-later or read-status bookmark that just became owned is promoted in place, so the purchase rises
 * to the top of "Newest added" instead of leaving a stale duplicate behind; read-status bookmarks match by work
 * because they never hold a recording. New rows without a purchase instant keep the provider's order through
 * distinct descending timestamps instead of tying and falling back to the alphabet.
 */
internal fun planSourceMerge(existing: List<Book>, incoming: List<SourceLibraryBook>, relatedSourceIds: Set<String>,
                             now: Long = System.currentTimeMillis()): List<Book> {
    val owned = existing.filter { it.sourceId in relatedSourceIds }.associateBy { it.sourceBookId }.toMutableMap()
    val bookmarks = existing.filter { it.isReadStatusOnly }.groupBy { catalogWorkKey(it.discoveryBook()) }
        .mapValues { it.value.toMutableList() }.toMutableMap()
    var newest = now
    return incoming.map { remote ->
        val row = remote.book
        require(row.sourceId in relatedSourceIds && row.sourceBookId != null)
        val key = requireNotNull(row.sourceBookId)
        val purchasedAt = remote.purchasedAt?.takeIf { it in 1..now }
        val local = owned[key] ?: bookmarks[catalogWorkKey(row.discoveryBook())]?.removeFirstOrNull()
        val merged = when {
            local == null -> row.copy(addedAt = minOf(purchasedAt ?: newest, newest)).also { newest = it.addedAt - 1 }
            local.sourceId == row.sourceId && !local.isReadStatusOnly ->
                mergeBookMetadata(local, row).copy(addedAt = purchasedAt?.takeIf { it > local.addedAt } ?: local.addedAt)
            else -> mergeBookMetadata(local, row).copy(sourceBookId = key, addedAt = acquiredAt(local.addedAt, purchasedAt, now))
        }
        owned[key] = merged
        merged.asLibraryAddition(now)
    }
}

class LibraryRepository(private val context: Context) {
    private val database = Room.databaseBuilder(context, LibraryDatabase::class.java, "library.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
        // Keep corrupt files in place; the recovery UI can export them. Never silently delete a library.
        .openHelperFactory { config -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(config.context).name(config.name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(config.callback.version) {
                    override fun onConfigure(db: SupportSQLiteDatabase) = config.callback.onConfigure(db)
                    override fun onCreate(db: SupportSQLiteDatabase) = config.callback.onCreate(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = config.callback.onUpgrade(db, oldVersion, newVersion)
                    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = config.callback.onDowngrade(db, oldVersion, newVersion)
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        config.callback.onOpen(db)
                        installLibraryRowGuards(db)
                    }
                    override fun onCorruption(db: SupportSQLiteDatabase) { /* Preserve files for recovery. */ }
                }).build()) }.build()
    val dao = database.library()
    internal val readRecovery = LibraryReadRecovery()
    val readFailure = readRecovery.failure
    private var startupChecked = false

    /** SQL returns only a scalar, never an oversized field or a second materialized library.
     * A 1.75 MiB payload ceiling leaves ample space below Android's CursorWindow row limit.
     * Check once per repository lifetime; live readers handle subsequent query/converter failures.
     */
    suspend fun checkReadable(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!startupChecked || force) {
            database.withTransaction {
                checkLibraryRowSizes(database.openHelper.writableDatabase)
            }
            startupChecked = true
        }
        readRecovery.checked()
    }
    private val sharingScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    init {
        // The transfer queue reports revoked encrypted staging here; rows drop the dangling track, nothing else.
        AudibleEncryptedPlayback.addListener { event ->
            if (event is AudibleEncryptedPlayback.Event.Revoked && event.clearLibraryTracks) {
                runCatching { forgetEncryptedAudio(event.jobId) }
            }
        }
    }
    /**
     * One shared query for every collector (App, sheets, Explore, PickBooks). The upstream runs only while someone
     * collects (plus a 5s grace for config changes); the replay cache is dropped when it stops so a later
     * `first()` never returns a stale snapshot.
     */
    private val storedBooks = readRecovery.protect(dao.observeBooks())
        .shareIn(sharingScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), replay = 1)
    val books = readRecovery.protect(storedBooks.map { books ->
        val progress = dao.allProgress().associateBy { it.bookId }
        libraryIdentityPresentation(resolveLibrarySeries(books.map { it.normalizedMetadata() }).map { it.withProgress(progress[it.id]) })
    }.flowOn(Dispatchers.Default))
        .shareIn(sharingScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), replay = 1)
    val follows = readRecovery.protect(dao.observeFollows())
    val lists = readRecovery.protect(dao.observeLists())
    val listMemberships = readRecovery.protect(combine(storedBooks, dao.observeListMemberships()) { stored, memberships ->
        expandLibraryListMemberships(stored, memberships)
    }.flowOn(Dispatchers.Default))

    suspend fun createList(name: String): LibraryList {
        val list = LibraryList(name = normalizedLibraryListName(name))
        dao.insertList(list)
        FrogRewards(context).earn(FrogReward.FIRST_LIST)
        return list
    }

    /**
     * One transaction saves the list and its first members, so a removed book or a failed insert leaves no empty
     * list behind. Memberships elsewhere are untouched; choosing a list is an explicit save, exactly as in [setBookLists].
     */
    suspend fun createSuggestedList(name: String, bookIds: Set<String>): LibraryList {
        val listName = normalizedLibraryListName(name)
        require(bookIds.isNotEmpty()) { "Choose at least one book for this list." }
        return database.withTransaction {
            val books = dao.allBooks()
            check(books.map { it.id }.toSet().containsAll(bookIds)) { "A selected book was removed. Try again." }
            val members = libraryIdentityMemberIds(books, bookIds)
            val list = LibraryList(name = listName)
            dao.insertList(list)
            members.forEach { id ->
                dao.protectRatingRecord(id)
                dao.book(id)?.takeIf { it.isReadStatusOnly }?.let { dao.save(it.asLibraryAddition()) }
                dao.addListMembership(LibraryListMembership(list.id, id))
            }
            list
        }.also { FrogRewards(context).earn(FrogReward.FIRST_LIST) }
    }

    suspend fun renameList(id: String, name: String) {
        check(dao.renameList(id, normalizedLibraryListName(name)) == 1) { "This list was removed." }
    }

    suspend fun deleteList(id: String) = dao.deleteList(id)

    /** Replace the complete selection atomically; deleting a list never removes its books. */
    suspend fun setBookLists(bookId: String, listIds: Set<String>) = database.withTransaction {
        replaceBookLists(bookListMembers(bookId), listIds)
    }

    /** A drag changes only its source and destination. Read current memberships inside the write transaction. */
    suspend fun moveBookBetweenLists(bookId: String, from: String, to: String) = database.withTransaction {
        val members = bookListMembers(bookId)
        val current = dao.listIdsForBooks(members).toSet()
        check(if (from == "default") current.isEmpty() else from in current) {
            "This book is no longer in the original list."
        }
        if (from == to) return@withTransaction
        val remaining = current - from
        if (to == "default") {
            check(remaining.isEmpty()) { "Remove this book from its other lists before moving it to Default." }
            replaceBookLists(members, emptySet())
        } else {
            replaceBookLists(members, remaining + to)
        }
    }

    private suspend fun bookListMembers(bookId: String): Set<String> {
        val books = dao.allBooks()
        check(books.any { it.id == bookId }) { "This book was removed." }
        return libraryIdentityMemberIds(books, setOf(bookId))
    }

    private suspend fun replaceBookLists(members: Set<String>, listIds: Set<String>) {
        check(dao.allLists().map { it.id }.toSet().containsAll(listIds)) { "A selected list was removed. Try again." }
        members.forEach { id ->
            if (listIds.isNotEmpty()) {
                // Choosing a list is an explicit save, independent of a past-read rating.
                dao.protectRatingRecord(id)
                dao.book(id)?.takeIf { it.isReadStatusOnly }?.let { dao.save(it.asLibraryAddition()) }
            }
            dao.clearBookLists(id)
            listIds.forEach { dao.addListMembership(LibraryListMembership(it, id)) }
        }
    }


    /** Manual completion is dated only when the flag actually changes. Imports/sync do not call this. */
    suspend fun setFinished(id: String, finished: Boolean) {
        val changed = database.withTransaction {
            val before = dao.book(id) ?: return@withTransaction null
            val members = libraryIdentityMemberIds(dao.allBooks(), setOf(id))
            members.forEach { member ->
                dao.protectRatingRecord(member, completion = true)
                val row = dao.book(member)
                if (!finished && row?.isReadStatusOnly == true) dao.save(row.asLibraryAddition())
                dao.finish(member, finished)
            }
            before.takeIf { finished && !it.finished }
        }
        changed?.let { ListeningActivityRepository.get(context).recordCompletion(it, automatic = false) }
    }

    suspend fun markBookRead(book: CatalogBook) { setBookReadWithUndo(book, true) }

    /** Independent work-level read action; undo restores flags, never whole playback rows. */
    internal suspend fun setBookReadWithUndo(book: CatalogBook, finished: Boolean): SeriesReadUndo {
        val undo = database.withTransaction {
            val existing = dao.allBooks()
            val plan = planBookRead(existing, book)
            dao.protectRatingRecords(plan.finishedIds, completion = true)
            val removals = if (finished) emptyList() else existing.filter { it.id in plan.finishedIds && it.isReadStatusOnly &&
                it.tracks.isEmpty() && it.lastPlayedAt == 0L && it.positionMs == 0L && it.trackIndex == 0 &&
                dao.savedProgress(it.id) == null && dao.allBookmarks().none { mark -> mark.bookId == it.id } }
            removals.forEach { dao.removeBook(it) }
            plan.finishedIds.filterNot { id -> removals.any { it.id == id } }.forEach { id ->
                if (!finished) existing.firstOrNull { it.id == id && it.isReadStatusOnly }?.let { dao.save(it.asLibraryAddition()) }
                dao.finish(id, finished)
            }
            val additions = if (finished) plan.additions else emptyList()
            additions.forEach { dao.save(it) }
            SeriesReadUndo(existing.filter { it.id in plan.finishedIds && it !in removals }, additions, finishedAfter = finished, removed = removals)
        }
        if (!finished) return undo
        val ledger = ListeningActivityRepository.get(context)
        return undo.copy(completionIds = (undo.before.filterNot { it.finished } + undo.added).associate { it.id to ledger.recordCompletion(it, automatic = false) })
    }

    internal suspend fun markSeriesRead(seed: CatalogBook, checked: List<CatalogBook>): SeriesReadUndo {
        val undo = database.withTransaction {
            val existing = dao.allBooks()
            val plan = planSeriesRead(existing, seed, checked)
            dao.protectRatingRecords(plan.finishedIds, completion = true)
            plan.finishedIds.forEach { dao.finish(it, true) }
            plan.additions.forEach { dao.save(it) }
            SeriesReadUndo(existing.filter { it.id in plan.finishedIds }, plan.additions)
        }
        val ledger = ListeningActivityRepository.get(context)
        return undo.copy(completionIds = (undo.before.filterNot { it.finished } + undo.added).associate { it.id to ledger.recordCompletion(it, automatic = false) })
    }

    internal suspend fun undoSeriesRead(undo: SeriesReadUndo) {
        val reverted = database.withTransaction {
            val current = dao.allBooks()
            undo.removed.forEach { removed ->
                if (current.none { it.id == removed.id || catalogWorkKey(it.discoveryBook()) == catalogWorkKey(removed.discoveryBook()) }) dao.save(removed)
            }
            val flags = seriesReadUndoFlags(undo, current)
            val removals = seriesReadUndoRemovals(undo, current)
            val removed = mutableSetOf<String>()
            current.filter { it.id in removals }.forEach { row ->
                if (dao.savedProgress(row.id) == null && dao.allBookmarks().none { it.bookId == row.id }) {
                    dao.removeBook(row)
                    removed += row.id
                }
            }
            flags.filterKeys { it !in removed }.forEach { (id, finished) -> dao.finish(id, finished) }
            flags.filterValues { !it }.keys + removed
        }
        ListeningActivityRepository.get(context).undoManualCompletions(undo.completionIds.filterKeys { it in reverted }.values.toSet())
    }

    suspend fun add(book: Book, relatedSourceIds: Set<String> = setOfNotNull(book.sourceId)): String = database.withTransaction {
        val books = dao.allBooks()
        val exact = books.firstOrNull { it.sourceId != null && it.sourceId in relatedSourceIds && it.sourceBookId == book.sourceBookId }
        val existing = exact ?: matchingSavedDownloadBook(books, book)
        if (existing != null) { dao.protectRatingRecord(existing.id); dao.save(existing.asLibraryAddition()); return@withTransaction existing.id }
        dao.save(book.asLibraryAddition())
        book.id
    }

    fun identityBookmarks(id: String): Flow<List<Bookmark>> = readRecovery.protect(combine(storedBooks, dao.observeAllBookmarks()) { stored, marks ->
        val members = libraryIdentityMemberIds(stored, setOf(id))
        marks.filter { it.bookId in members }.sortedWith(compareBy<Bookmark> { it.trackIndex }.thenBy { it.positionMs }.thenBy { it.createdAt })
    })

    suspend fun identityMemberIds(ids: Set<String>): Set<String> = libraryIdentityMemberIds(dao.allBooks(), ids)

    /** Import public shelf titles only. Existing books are left byte-for-byte unchanged. */
    suspend fun importPublicShelf(items: List<PublicShelfBook>): PublicShelfImportSummary = database.withTransaction {
        val existing = dao.allBooks()
        val importedKeys = items.map { catalogWorkKey(it.book) }.toSet()
        dao.protectRatingRecords(existing.filter { catalogWorkKey(it.discoveryBook()) in importedKeys }.map { it.id }.toSet())
        existing.filter { it.isReadStatusOnly && catalogWorkKey(it.discoveryBook()) in importedKeys }.forEach { dao.save(it.asLibraryAddition()) }
        val plan = planPublicShelfImport(existing, items)
        plan.additions.forEach { dao.save(it) }
        PublicShelfImportSummary(plan.additions.size, plan.alreadyPresent)
    }

    /** Refresh source metadata while keeping the same local record, audio and listening history. */
    suspend fun mergeSourceBooks(incoming: List<SourceLibraryBook>, relatedSourceIds: Set<String>) = database.withTransaction {
        val saves = planSourceMerge(dao.allBooks(), incoming, relatedSourceIds)
        dao.protectRatingRecords(saves.map { it.id }.toSet())
        saves.forEach { dao.save(it) }
    }

    suspend fun importFiles(uris: List<Uri>, groupTitle: String? = null, managed: Boolean = false,
                            acquisitionUri: String? = null, acquisitionKind: String? = null, knownUris: Set<String>? = null): Int = withContext(Dispatchers.IO) {
        val known = knownUris ?: dao.allBooks().flatMap { it.tracks }.map { it.uri }.toSet()
        val fresh = uris.distinct().filter { it.toString() !in known }
        if (fresh.isEmpty()) return@withContext 0
        if (groupTitle != null) {
            val tracks = fresh.map { readTrack(it, managed) }.sortedWith(compareBy(naturalOrder) { it.name })
            val first = metadata(fresh.first())
            dao.save(Book(title = MetadataText.line(groupTitle), author = first.second, tracks = tracks,
                durationMs = tracks.knownDurationMs(), sizeBytes = tracks.knownSizeBytes(),
                acquisitionUri = acquisitionUri, acquisitionKind = acquisitionKind))
            1
        } else {
            fresh.forEach { uri ->
                val track = readTrack(uri, managed)
                val (title, author) = metadata(uri)
                dao.save(Book(title = title.ifBlank { MetadataText.line(track.name.substringBeforeLast('.')) }, author = author,
                    tracks = listOf(track), durationMs = track.durationMs, sizeBytes = track.sizeBytes, acquisitionUri = acquisitionUri, acquisitionKind = acquisitionKind))
            }
            fresh.size
        }
    }

    suspend fun acceptDownload(jobId: String, title: String, source: String, kind: String, assets: List<AudioTrack>, sourceId: String? = null, targetBookId: String? = null, expectedAcquisitionUri: String? = null, requireEmptyAudio: Boolean = false) {
        val tracks = withContext(Dispatchers.IO) { assets.map(::measured) }
        // A finished encrypted download is handed over first as an app-private, playable-in-place track; the converted
        // file then takes its place in the same transaction shape, so nothing else about the row moves.
        val temporary = tracks.filter { AudibleEncryptedPlayback.owns(it.uri) }
        require(temporary.isEmpty() || temporary.size == tracks.size && temporary.all { AudibleEncryptedPlayback.jobId(it.uri) == jobId }) {
            "Encrypted audio can only be attached to its own download."
        }
        val replaced = database.withTransaction {
        val book = if (targetBookId != null) requireNotNull(dao.book(targetBookId)) { "This saved book was removed." }
            else matchingDownloadBook(dao.allBooks(), jobId, title, source, kind) ?: Book(title = title)
        check(expectedAcquisitionUri == null || book.acquisitionUri == expectedAcquisitionUri) { "A newer download replaced this request. Its files were not attached." }
        if (requireEmptyAudio && book.hasAudio) {
            // A crash can occur after this commit and before the queue records completion.
            val committedReplay = book.acquisitionId == jobId && book.acquisitionUri == source &&
                book.acquisitionKind == kind && book.acquisitionSourceId == sourceId &&
                book.tracks.map { it.uri } == tracks.map { it.uri }
            if (committedReplay) return@withTransaction if (temporary.isEmpty()) book.id to listOf(AudibleEncryptedPlayback.uri(jobId)) else null
            val replacingOwnTemporary = book.acquisitionId == jobId &&
                book.tracks.any { AudibleEncryptedPlayback.jobId(it.uri) == jobId } && temporary.isEmpty()
            check(replacingOwnTemporary) { "This saved book already has audio. Its existing files were kept." }
        }
        // Resume hands the same encrypted track over again: the row, its position and "Newest added" stay untouched.
        if (temporary.isNotEmpty() && book.acquisitionId == jobId && book.tracks.map { it.uri } == tracks.map { it.uri }) return@withTransaction null
        dao.save(book.withDownloadedTracks(jobId, source, kind, tracks, sourceId, System.currentTimeMillis()))
        book.tracks.map { it.uri }.filter(AudibleEncryptedPlayback::owns).takeIf { it.isNotEmpty() }?.let { book.id to it }
        }
        // Only after the commit does the player swap the track it may still be playing.
        replaced?.let { (bookId, uris) -> uris.forEach { uri ->
            AudibleEncryptedPlayback.jobId(uri)?.let { AudibleEncryptedPlayback.publishAndAwait(AudibleEncryptedPlayback.Event.Converted(it, bookId)) }
        } }
    }

    /** A cancelled or dismissed download takes its encrypted staging away; no row may keep pointing at it. */
    internal suspend fun forgetEncryptedAudio(jobId: String) = database.withTransaction {
        dao.booksWithTrackUri(AudibleEncryptedPlayback.uri(jobId)).forEach { book ->
            dao.updateTracks(book.id, book.tracks.filterNot { AudibleEncryptedPlayback.jobId(it.uri) == jobId })
        }
    }

    /**
     * Fills in duration and size for tracks stored before those were recorded. Runs off the main thread and
     * only writes if the book's tracks are unchanged meanwhile; unreadable files are skipped.
     */
    suspend fun enrichMissingMetadata() = withContext(Dispatchers.IO) {
        dao.allBooks().filter { b -> b.tracks.any { !it.offlinePackage && (it.durationMs <= 0 || it.sizeBytes <= 0) } }.forEach { book ->
            val tracks = book.tracks.map(::measured)
            if (tracks == book.tracks) return@forEach
            database.withTransaction {
                val current = dao.book(book.id) ?: return@withTransaction
                if (current.tracks != book.tracks) return@withTransaction
                dao.updateMeasured(book.id, tracks, tracks.knownDurationMs().takeIf { it > 0 } ?: current.durationMs,
                    tracks.knownSizeBytes().takeIf { it > 0 } ?: current.sizeBytes)
            }
        }
    }

    /** Reads whatever the track is missing; offline packages (app-private stream cache) are not probed. */
    private fun measured(track: AudioTrack): AudioTrack {
        if (track.offlinePackage || (track.durationMs > 0 && track.sizeBytes > 0)) return track
        val uri = Uri.parse(track.uri)
        val probe = if (track.durationMs > 0) track else readTrack(uri, track.managed)
        return track.copy(durationMs = track.durationMs.takeIf { it > 0 } ?: probe.durationMs,
            sizeBytes = track.sizeBytes.takeIf { it > 0 } ?: probe.sizeBytes.takeIf { it > 0 } ?: sizeOf(uri))
    }

    private fun sizeOf(uri: Uri): Long = try {
        when (uri.scheme) {
            "file" -> uri.path?.let { java.io.File(it).length() } ?: 0L
            "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0) } ?: 0L
            else -> 0L
        }
    } catch (_: Exception) { 0L }

    /** Read only this book folder. Originals stay in place under the persisted tree grant. */
    suspend fun previewBookFolder(uri: Uri): FolderImportPreview = withContext(Dispatchers.IO) {
        val folder = DocumentFile.fromTreeUri(context, uri) ?: error("This folder cannot be opened.")
        check(folder.canRead()) { "Folder access was lost. Choose the folder again." }
        previewBookFolder(folder)
    }

    private fun previewBookFolder(folder: DocumentFile, inferParentAuthor: Boolean = true): FolderImportPreview {
        val children = folder.listFiles().filter { it.isFile }
        val audio = children.filter { isAudioFile(it.name.orEmpty()) }
            .sortedWith(compareBy(naturalOrder) { it.name.orEmpty() })
        check(audio.isNotEmpty()) { "No supported audio files in this folder. Choose the book folder containing the audio." }
        val tracks = audio.map { readTrack(it.uri, false) }
        val tags = audio.map { metadata(it.uri, albumOnly = audio.size > 1) }
        val folderName = folder.name?.takeIf(String::isNotBlank) ?: "Audiobook"
        // A shared album is a book title. Per-track titles are only useful for single-file books.
        val title = tags.map { it.first }.filter(String::isNotBlank).distinct().singleOrNull() ?: folderName
        val parent = if (inferParentAuthor) runCatching {
            folderParentAuthor(folder.uri.authority, DocumentsContract.getDocumentId(folder.uri))
        }.getOrNull() else null
        val author = tags.map { it.second }.filter { it.isNotBlank() && it != "Unknown author" }.distinct().singleOrNull()
            ?: parent ?: "Unknown author"
        val coverName = folderCoverName(children.mapNotNull { it.name }, folderName, tracks.map { it.name })
        val cover = children.firstOrNull { it.name == coverName }?.uri?.toString()
        return FolderImportPreview(Book(title = MetadataText.line(title), author = MetadataText.line(author, MetadataText.MAX_AUTHOR), coverUrl = cover, tracks = tracks,
            durationMs = tracks.knownDurationMs(), sizeBytes = tracks.knownSizeBytes()), folder.uri.toString())
    }

    /** A repeated/overlapping selection never replaces a book or its listening progress. */
    suspend fun importBookFolder(preview: FolderImportPreview, title: String, author: String): Int = database.withTransaction {
        require(title.isNotBlank()) { "Enter a book title." }
        val known = dao.allBooks().flatMap { it.tracks }.mapTo(mutableSetOf()) { importedAudioIdentity(it.uri) }
        if (preview.book.tracks.any { importedAudioIdentity(it.uri) in known }) return@withTransaction 0
        dao.save(preview.book.copy(title = title.trim(), author = author.trim().ifBlank { "Unknown author" }))
        1
    }

    /** Read-only recursive scan. A folder containing chapters is one candidate; loose root files are separate books. */
    suspend fun previewFolderRoot(uri: Uri): FolderRootPreview = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, uri) ?: error("This folder cannot be opened.")
        previewFolderRoot(root)
    }

    internal suspend fun previewFolderRoot(root: DocumentFile): FolderRootPreview = withContext(Dispatchers.IO) {
        check(root.canRead()) { "Folder access was lost. Choose the folder again." }
        var visited = 0
        var skipped = 0
        val candidates = mutableListOf<FolderRootCandidate>()
        val seenFolders = mutableSetOf<String>()
        suspend fun walk(folder: DocumentFile, depth: Int) {
            coroutineContext.ensureActive()
            if (depth > 10 || visited >= 2000 || !folder.canRead() ||
                !seenFolders.add(importedAudioIdentity(folder.uri.toString()))) { skipped++; return }
            visited++
            val children = try { folder.listFiles() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { skipped++; return }
            val audio = children.filter { it.isFile && isAudioFile(it.name.orEmpty()) }
                .sortedWith(compareBy(naturalOrder) { it.name.orEmpty() })
            if (audio.isNotEmpty()) try {
                if (depth == 0) audio.forEach { file ->
                    coroutineContext.ensureActive()
                    val track = readTrack(file.uri, false)
                    val tags = metadata(file.uri)
                    val book = Book(title = tags.first.ifBlank { MetadataText.line(track.name.substringBeforeLast('.')) }, author = tags.second,
                        tracks = listOf(track), durationMs = track.durationMs, sizeBytes = track.sizeBytes)
                    candidates += FolderRootCandidate(file.uri.toString(), book)
                } else {
                    val preview = previewBookFolder(folder, inferParentAuthor = depth > 1)
                    candidates += FolderRootCandidate(preview.folderUri, preview.book)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { skipped++ }
            children.filter { it.isDirectory }.sortedWith(compareBy(naturalOrder) { it.name.orEmpty() })
                .forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        FolderRootPreview(root.uri.toString(), classifyFolderRoot(candidates, dao.allBooks()), visited, skipped)
    }

    /** The only bulk-folder write boundary. Recheck duplicates atomically against the current library. */
    suspend fun confirmFolderRoot(preview: FolderRootPreview, selectedKeys: Set<String>): FolderRootImportResult = withContext(Dispatchers.IO) {
        val selected = preview.books.filter { it.eligible && it.key in selectedKeys }
        // Validate access before starting a transaction. Cancellation or lost access adds nothing.
        selected.flatMap { it.book.tracks }.forEach { track ->
            coroutineContext.ensureActive()
            val uri = Uri.parse(track.uri)
            val readable = if (uri.scheme == "file") uri.path?.let { java.io.File(it).isFile && java.io.File(it).canRead() } == true
                else runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true }.getOrDefault(false)
            check(readable) { "Some audio can no longer be read. Scan the folder again before adding books." }
        }
        database.withTransaction {
            val plan = planFolderRootImport(dao.allBooks(), selected)
            plan.additions.forEach { dao.save(it.copy(id = UUID.randomUUID().toString())) }
            FolderRootImportResult(plan.additions.size, plan.alreadyPresent)
        }
    }

    suspend fun relink(bookId: String, uris: List<Uri>) = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty())
        val tracks = uris.distinct().map { readTrack(it, false) }.sortedWith(compareBy(naturalOrder) { it.name })
        database.withTransaction {
            val current = dao.book(bookId) ?: error("This book is no longer in your library.")
            check(current.tracks.isEmpty() || tracks.size == current.tracks.size) { "Select all ${current.tracks.size} audio files in this book to preserve chapter positions." }
            val ordered = if (current.tracks.size > 1) {
                val byName = tracks.groupBy { it.name }
                check(current.tracks.all { byName[it.name]?.size == 1 }) { "Select the original chapter filenames so their listening order can be preserved." }
                current.tracks.map { byName.getValue(it.name).single() }
            } else tracks
            val next = current.copy(tracks = ordered, trackIndex = current.trackIndex.coerceIn(tracks.indices),
                durationMs = tracks.knownDurationMs().takeIf { it > 0 } ?: current.durationMs,
                sizeBytes = tracks.knownSizeBytes().takeIf { it > 0 } ?: current.sizeBytes)
            dao.save(next.asLibraryAddition())
        }
    }

    suspend fun clearLibrary() = database.withTransaction {
        dao.deleteAllBooks(); dao.deleteAllLists(); dao.deleteAllFollows(); dao.deleteAllFeedback(); dao.deleteAllCache()
    }

    suspend fun <T> transaction(block: suspend () -> T): T = database.withTransaction { block() }

    suspend fun removeAudio(book: Book) = withContext(Dispatchers.IO) {
        // Preserve imported files. Remove only exact assets this application created.
        val survivors = mutableListOf<AudioTrack>()
        var failure = false
        book.tracks.forEach { track ->
            if (!track.managed) survivors += track
            else {
                val uri = Uri.parse(track.uri)
                val document = if (uri.scheme == "content") DocumentFile.fromSingleUri(context, uri) else null
                val deleted = try {
                    if (document != null) {
                        val grant = context.contentResolver.persistedUriPermissions.any { permission ->
                            permission.isWritePermission && permission.uri.authority == uri.authority && runCatching {
                                val root = DocumentsContract.getTreeDocumentId(permission.uri)
                                val path = DocumentsContract.getDocumentId(uri)
                                path == root || path.startsWith(root + "/")
                            }.getOrDefault(permission.uri == uri)
                        }
                        grant && (!document.exists() || document.delete())
                    }
                    else if (uri.scheme == "file") {
                        val file = java.io.File(requireNotNull(uri.path))
                        val allowed = file.canonicalPath.startsWith(context.filesDir.canonicalPath + "/")
                        allowed && (!file.exists() || file.delete())
                    } else false
                } catch (_: Exception) { false }
                if (!deleted) { survivors += track; failure = true }
            }
        }
        dao.updateTracks(book.id, survivors)
        check(!failure) { "Some files could not be removed. Restore folder access and try again." }
    }

    suspend fun forgetImportedLinks(book: Book) { dao.updateTracks(book.id, book.tracks.filter { it.managed }) }

    private fun readTrack(uri: Uri, managed: Boolean): AudioTrack {
        val name = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment ?: "Audiobook"
        val retriever = MediaMetadataRetriever()
        val duration = try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { retriever.release() }
        return AudioTrack(uri.toString(), name, duration, managed, sizeBytes = sizeOf(uri))
    }

    private fun metadata(uri: Uri, albumOnly: Boolean = false): Pair<String, String> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val raw = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }
                ?: if (albumOnly) "" else retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty()) to
                (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)?.takeIf { it.isNotBlank() }
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Unknown author")
            MetadataText.line(raw.first) to MetadataText.line(raw.second, MetadataText.MAX_AUTHOR).ifEmpty { "Unknown author" }
        } catch (_: Exception) { "" to "Unknown author" } finally { retriever.release() }
    }
}

fun isAudioFile(name: String) = name.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4b", "m4a", "aac", "ogg", "opus", "flac", "wav")

/** Natural ordering keeps chapter 2 before chapter 10 without integer overflow. */
val naturalOrder: Comparator<String> = Comparator { a, b ->
    val pattern = Regex("[0-9]+|[^0-9]+")
    val x = pattern.findAll(a.lowercase()).map { it.value }.toList()
    val y = pattern.findAll(b.lowercase()).map { it.value }.toList()
    var result = 0
    for (i in 0 until minOf(x.size, y.size)) {
        val l = x[i]; val r = y[i]
        result = if (l.first().isDigit() && r.first().isDigit()) {
            val ln = l.trimStart('0').ifEmpty { "0" }; val rn = r.trimStart('0').ifEmpty { "0" }
            ln.length.compareTo(rn.length).takeIf { it != 0 } ?: ln.compareTo(rn)
        } else l.compareTo(r)
        if (result != 0) break
    }
    if (result == 0) x.size.compareTo(y.size) else result
}
