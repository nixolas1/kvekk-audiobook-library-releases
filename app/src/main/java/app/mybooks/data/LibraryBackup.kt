package app.mybooks.data

import app.mybooks.downloads.DownloadNetworkPolicy
import app.mybooks.sources.normalizedMetadata
import android.content.Context
import android.net.Uri
import app.mybooks.AudiobookApp
import app.mybooks.playback.ResumeRewindPreference
import app.mybooks.playback.ResumeRewindProfile
import app.mybooks.playback.SeekIntervals
import app.mybooks.playback.SeekPreference
import app.mybooks.playback.SoundSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

@Serializable
data class ResumeRewindBackup(
    val enabled: Boolean = true,
    val maxSeconds: Int = 30,
    val maxPauseMinutes: Int = 60,
)

@Serializable
data class SeekIntervalsBackup(
    val backSeconds: Int = 20,
    val forwardSeconds: Int = 30,
)

@Serializable
data class LibraryBackup(
    val format: String = "my-audiobooks-backup", val version: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val books: List<Book>, val follows: List<Follow>, val feedback: List<DiscoveryFeedback>,
    val bookmarks: List<Bookmark> = emptyList(), val settings: ListeningSettings = ListeningSettings(),
    val lists: List<LibraryList> = emptyList(), val listMemberships: List<LibraryListMembership> = emptyList(),
    val sound: SoundSettings = SoundSettings(), val rewindSeconds: Int = 0, val unmeteredOnly: Boolean = false,
    val rewindProfile: ResumeRewindBackup? = null, val seekIntervals: SeekIntervalsBackup? = null,
)

object BackupCodec {
    const val MAX_BYTES = 32 * 1024 * 1024
    // UTF-8 JSON overestimates Room text payloads, leaving headroom below a 2 MiB CursorWindow.
    internal const val MAX_RECORD_BYTES = 1024 * 1024
    internal const val MAX_FIELD_CHARS = 512 * 1024
    private fun validateRecord(record: JsonElement) {
        fun validateFields(value: JsonElement) {
            when (value) {
                is JsonObject -> value.values.forEach(::validateFields)
                is JsonArray -> value.forEach(::validateFields)
                is JsonPrimitive -> require(!value.isString || value.content.length <= MAX_FIELD_CHARS) {
                    "This backup contains a text field that is too large."
                }
            }
        }
        validateFields(record)
        require(record.toString().toByteArray(Charsets.UTF_8).size <= MAX_RECORD_BYTES) {
            "This backup contains a record that is too large."
        }
    }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(backup: LibraryBackup): String = json.encodeToString(backup).also {
        require(it.toByteArray().size <= MAX_BYTES) { "This backup is larger than 32 MB." }
    }
    fun decode(text: String): LibraryBackup {
        require(text.toByteArray().size <= MAX_BYTES) { "Choose a backup smaller than 32 MB." }
        val b = try { json.decodeFromString<LibraryBackup>(app.mybooks.sources.SourceJson.requireBounded(text)) } catch (_: Exception) {
            throw IllegalArgumentException("This file is not a readable Kvekk backup.")
        }
        require(b.format == "my-audiobooks-backup" && b.version == 1) { "This backup needs a newer app version." }
        require(b.books.size <= 20_000 && b.bookmarks.size <= 100_000 && b.follows.size <= 20_000 && b.feedback.size <= 20_000) { "This backup contains too many records." }
        require(b.books.map { it.id }.distinct().size == b.books.size) { "This backup contains duplicate book IDs." }
        require(b.bookmarks.map { it.id }.distinct().size == b.bookmarks.size) { "This backup contains duplicate bookmark IDs." }
        val ids = b.books.map { it.id }.toSet()
        require(b.lists.size <= 20_000 && b.listMemberships.size <= 100_000) { "This backup contains too many list records." }
        require(b.lists.map { it.id }.distinct().size == b.lists.size) { "This backup contains duplicate list IDs." }
        val listIds = b.lists.map { it.id }.toSet()
        b.lists.forEach {
            require(it.id != "default" && it.id.matches(Regex("[a-zA-Z0-9._-]{1,200}")) && normalizedLibraryListName(it.name) == it.name) { "This backup has an invalid list." }
        }
        require(b.listMemberships.distinct().size == b.listMemberships.size && b.listMemberships.all { it.listId in listIds && it.bookId in ids }) { "This backup has invalid list membership." }
        b.books.forEach {
            require(it.id != "default" && it.id.matches(Regex("[a-zA-Z0-9._-]{1,200}")) && it.title.isNotBlank() && it.title.length <= 10_000 && it.tracks.size <= 5_000 && it.positionMs >= 0 && it.trackIndex >= 0) { "This backup has an invalid book record." }
        }
        b.bookmarks.forEach { require(it.bookId in ids && it.trackIndex >= 0 && it.positionMs >= 0 && it.title.length <= 10_000 && it.note.length <= 100_000) { "This backup has an invalid bookmark." } }
        require(b.follows.all { it.kind in setOf("author", "series") && it.name.isNotBlank() }) { "This backup has invalid follows." }
        // Validate every persisted row, including nested track strings and feedback JSON, before restore writes.
        b.books.forEach { validateRecord(json.encodeToJsonElement(it)) }
        b.follows.forEach { validateRecord(json.encodeToJsonElement(it)) }
        b.feedback.forEach { validateRecord(json.encodeToJsonElement(it)) }
        b.bookmarks.forEach { validateRecord(json.encodeToJsonElement(it)) }
        b.lists.forEach { validateRecord(json.encodeToJsonElement(it)) }
        b.listMemberships.forEach { validateRecord(json.encodeToJsonElement(it)) }
        return b.copy(books = b.books.map { it.withValidNativeBinding().normalizedMetadata() })
    }
    /** No acquisition tokens, private app paths, or deletion authority in a portable backup. */
    fun portableBook(book: Book) = book.copy(coverUrl = app.mybooks.sources.ProviderLinks.cover(book.coverUrl), acquisitionId = null, acquisitionUri = null, acquisitionKind = null, acquisitionSourceId = null,
        tracks = book.tracks.mapIndexed { i, t -> t.copy(uri = if (t.offlinePackage || t.uri.startsWith("audible-offline:") || t.uri.startsWith("missing://protected-audio/")) "missing://protected-audio/$i" else "missing://audio/$i", managed = false, offlinePackage = false) })
}

data class RestoreResult(val added: Int, val kept: Int, val reconnected: Int = 0, val audioNotice: String? = null)
data class AudioReconnectResult(val reconnected: Int = 0, val notice: String? = null)

class BackupRepository(private val app: AudiobookApp) {
    suspend fun create(): LibraryBackup = withContext(Dispatchers.IO) {
        app.library.transaction {
            val rewind = ResumeRewindPreference.get(app).profile
            val seek = SeekPreference.get(app).current
            LibraryBackup(books = app.library.dao.allBooks().map(BackupCodec::portableBook),
                lists = app.library.dao.allLists(), listMemberships = app.library.dao.allListMemberships(),
                follows = app.library.dao.allFollows(), feedback = app.library.dao.allFeedback().mapNotNull(::portableBackupFeedback), bookmarks = app.library.dao.allBookmarks(),
                settings = app.preferences.state.value.copy(folder = null, folderName = "No folder selected", useTorBox = false, torrentChoiceMade = false),
                sound = app.sound.globalSettings(),
                rewindSeconds = if (rewind.enabled) rewind.maxSeconds.coerceIn(0, 30) else 0,
                unmeteredOnly = DownloadNetworkPolicy.get(app).exportState() == "unmetered",
                rewindProfile = ResumeRewindBackup(rewind.enabled, rewind.maxSeconds, rewind.maxPauseMinutes),
                seekIntervals = SeekIntervalsBackup(seek.backSeconds, seek.forwardSeconds))
        }
    }
    suspend fun write(uri: Uri, backup: LibraryBackup) = withContext(Dispatchers.IO) {
        val text = BackupCodec.encode(backup)
        app.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) } ?: error("Cannot write this backup. Choose another location.")
    }
    suspend fun read(uri: Uri): LibraryBackup = withContext(Dispatchers.IO) {
        val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream(); val chunk = ByteArray(8192)
            while (out.size() <= BackupCodec.MAX_BYTES) { val n = input.read(chunk); if (n < 0) break; out.write(chunk, 0, n) }
            out.toByteArray()
        } ?: error("Cannot open this backup.")
        require(bytes.size <= BackupCodec.MAX_BYTES) { "Choose a backup smaller than 32 MB." }
        BackupCodec.decode(bytes.toString(Charsets.UTF_8))
    }
    suspend fun restore(backup: LibraryBackup, restoreSettings: Boolean): RestoreResult = withContext(Dispatchers.IO) {
        // Validate even programmatically supplied documents before any writes.
        val b = BackupCodec.decode(BackupCodec.encode(backup))
        val result = app.library.transaction {
            val existing = app.library.dao.allBooks()
            val byId = existing.associateBy { it.id }.toMutableMap()
            val bySource = existing.filter { it.sourceId != null && it.sourceBookId != null }
                .associateBy { it.sourceId to it.sourceBookId }.toMutableMap()
            val idMap = mutableMapOf<String, String>(); var added = 0
            b.books.forEach { incoming ->
                val match = byId[incoming.id] ?: if (incoming.sourceId != null && incoming.sourceBookId != null)
                    bySource[incoming.sourceId to incoming.sourceBookId] else null
                if (match != null) {
                    idMap[incoming.id] = match.id
                    backupSeriesRepair(match, incoming)?.let { series ->
                        app.library.dao.updateSeries(match.id, series)
                        val repaired = match.copy(series = series)
                        byId[match.id] = repaired
                        if (match.sourceId != null && match.sourceBookId != null)
                            bySource[match.sourceId to match.sourceBookId] = repaired
                    }
                }
                else {
                    val book = BackupCodec.portableBook(incoming)
                    app.library.dao.save(book); byId[book.id] = book
                    if (book.sourceId != null && book.sourceBookId != null) bySource[book.sourceId to book.sourceBookId] = book
                    idMap[incoming.id] = book.id; added++
                }
            }
            // Stable list IDs merge without overwriting an existing list's current name.
            val existingLists = app.library.dao.allLists().map { it.id }.toSet()
            b.lists.filter { it.id !in existingLists }.forEach { app.library.dao.insertList(it) }
            b.listMemberships.forEach { app.library.dao.addListMembership(it.copy(bookId = idMap.getValue(it.bookId))) }
            app.library.dao.protectRatingRecords(idMap.values.toSet(), completion = true)
            b.follows.forEach { app.library.dao.follow(it) }
            val feedbackKeys = app.library.dao.allFeedback().map { it.workKey }.toSet()
            b.feedback.filter { it.workKey !in feedbackKeys }.mapNotNull(::portableBackupFeedback).forEach { app.library.dao.feedback(it) }
            val marks = app.library.dao.allBookmarks().map { it.id }.toSet()
            b.bookmarks.filter { it.id !in marks }.forEach { app.library.dao.saveBookmark(it.copy(bookId = idMap.getValue(it.bookId))) }
            RestoreResult(added, b.books.size - added)
        }
        if (restoreSettings) {
            val current = app.preferences.state.value; val s = b.settings
            app.preferences.update(s.copy(folder = current.folder, folderName = current.folderName, useTorBox = current.useTorBox,
                torrentChoiceMade = current.torrentChoiceMade, sleepHour = s.sleepHour.coerceIn(18, 23), sleepMinutes = s.sleepMinutes.coerceIn(5, 180),
                sleepSpeed = s.sleepSpeed.takeIf { it.isFinite() }?.coerceIn(.65f, 1f) ?: .85f,
                playbackSpeed = s.playbackSpeed.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f,
                sleepFadeSeconds = s.sleepFadeSeconds.coerceIn(0, 300),
                sleepPitch = s.sleepPitch.takeIf { it.isFinite() }?.coerceIn(.85f, 1f) ?: .95f))
            app.sound.restore(b.sound)
            if (b.rewindProfile != null) {
                ResumeRewindPreference.get(app).profile = ResumeRewindProfile(
                    enabled = b.rewindProfile.enabled,
                    maxSeconds = b.rewindProfile.maxSeconds.coerceIn(0, 60),
                    maxPauseMinutes = b.rewindProfile.maxPauseMinutes,
                )
            } else {
                val sec = b.rewindSeconds.coerceIn(0, 60)
                app.getSharedPreferences("resume_rewind", Context.MODE_PRIVATE).edit().putInt("seconds", sec.coerceIn(0, 30)).apply()
                ResumeRewindPreference.get(app).profile = ResumeRewindProfile(
                    enabled = sec > 0,
                    maxSeconds = sec.takeIf { it > 0 } ?: 30,
                    maxPauseMinutes = 60,
                )
            }
            if (b.seekIntervals != null) {
                SeekPreference.get(app).update(SeekIntervals(b.seekIntervals.backSeconds, b.seekIntervals.forwardSeconds))
            }
            DownloadNetworkPolicy.get(app).importState(if (b.unmeteredOnly) "unmetered" else "any")
        }
        val audio = reconnectSelectedFolder()
        result.copy(reconnected = audio.reconnected, audioNotice = audio.notice)
    }

    /** A folder grant stays local. Rescan it without importing duplicates or deleting originals. */
    suspend fun reconnectSelectedFolder(): AudioReconnectResult = withContext(Dispatchers.IO) {
        val folder = app.preferences.state.value.folder ?: return@withContext AudioReconnectResult()
        reconnectFolder(Uri.parse(folder))
    }

    suspend fun reconnectFolder(folder: Uri): AudioReconnectResult = withContext(Dispatchers.IO) {
        try {
            val preview = app.library.previewFolderRoot(folder)
            val count = reconnectAudio(preview.books.map { it.book.tracks })
            AudioReconnectResult(count, if (preview.skipped > 0) "Some folders could not be checked. Choose the audio folder again or use Locate audio in book details." else null)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            AudioReconnectResult(notice = "Library restored. Choose the audio folder again to restore access, or use Locate audio in book details.")
        }
    }

    internal suspend fun reconnectAudio(groups: List<List<AudioTrack>>): Int = app.library.transaction {
        val plan = planBackupAudioReconnect(app.library.dao.allBooks(), groups)
        plan.forEach { (id, tracks) -> app.library.dao.updateTracks(id, tracks) }
        plan.size
    }
}

/** Portable taste data cannot carry URLs, acquisition locators, entitlement or availability claims. */
internal fun portableBackupFeedback(value: DiscoveryFeedback): DiscoveryFeedback? = runCatching {
    app.mybooks.sources.SourceJson.requireBounded(value.bookJson)
    require(value.bookJson.length <= BackupCodec.MAX_FIELD_CHARS)
    val book = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<app.mybooks.sources.CatalogBook>(value.bookJson)
    val safe = book.withoutFeedbackActions().normalizedMetadata()
    portableRatingFeedback(value.copy(bookJson = kotlinx.serialization.json.Json.encodeToString(safe)))
}.getOrNull()

/** Invalid restored provider bindings must not participate in source-based deduplication or actions. */
internal fun Book.withValidNativeBinding(): Book {
    val valid = when (sourceId) {
        "downpour" -> app.mybooks.sources.downpour.DownpourSource.productUrlOrNull(sourceBookId) != null
        "librofm" -> sourceBookId?.matches(Regex("[0-9]{13}")) == true
        "audible", "audible.owned" -> sourceBookId?.matches(Regex("[A-Z0-9]{10}")) == true
        else -> true
    }
    return if (valid) this else copy(sourceId = null, sourceBookId = null)
}
