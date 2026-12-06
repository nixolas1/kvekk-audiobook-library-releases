package app.mybooks.sources.kobo

import android.content.Context
import app.mybooks.data.*
import app.mybooks.downloads.*
import app.mybooks.downloads.kobo.KoboBackup
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Durable locators contain only target and owned-edition IDs. Delivery URLs stay in memory. */
class KoboLibraryRepository(context: Context, private val library: LibraryRepository,
    private val account: KoboAccount = KoboAccount.get(context),
    private val preferences: Preferences,
    private val coordinator: () -> DownloadCoordinator) {
    private val metadata = KoboMetadataStore(context, library)
    val libraryBooks get() = library.books
    val downloadJobs get() = coordinator().jobs
    private val ownedMutex = Mutex()
    private val enqueueMutex = Mutex()
    private var cachedOwned: List<KoboBackupBook> = emptyList()
    private var cachedAt = 0L
    suspend fun ownedBooks(refresh: Boolean = false): List<KoboBackupBook> = withContext(Dispatchers.IO) { ownedMutex.withLock {
        if (!account.isSignedIn()) { cachedOwned = emptyList(); cachedAt = 0L; return@withLock emptyList() }
        if (refresh || System.currentTimeMillis() - cachedAt > 120_000L) {
            cachedOwned = account.library()
            bestEffortKoboMetadata { metadata.sync(cachedOwned, account) }
            cachedAt = System.currentTimeMillis()
        }
        cachedOwned
    } }

    suspend fun isSignedIn() = withContext(Dispatchers.IO) { account.isSignedIn() }
    fun hasDestination() = preferences.destination != null
    suspend fun chooseDestination(uri: android.net.Uri, name: String) {
        preferences.update(preferences.state.value.copy(folder = uri.toString(), folderName = name))
    }

    suspend fun importCatalog(offer: CatalogBook): Book {
        require(offer.sourceId == KoboSource.ID)
        val id = library.add(Book(title = offer.title, author = offer.author, description = offer.description,
            coverUrl = offer.coverUrl, sourceId = KoboSource.ID, sourceBookId = offer.id,
            narrator = offer.narrator, durationMs = offer.durationMs, releaseDate = offer.releaseDate))
        return requireNotNull(library.dao.book(id))
    }

    suspend fun acquire(offer: CatalogBook, target: Book?): String {
        require(offer.sourceId == KoboSource.ID)
        val owned = ownedBooks(refresh = true).singleOrNull { it.id == offer.id }
            ?: error("Sync your Kobo library and choose an owned recording before downloading.")
        val book = target?.let { requireNotNull(library.dao.book(it.id)) } ?: importCatalog(offer.copy(coverUrl = offer.coverUrl ?: owned.coverUrl))
        bestEffortKoboMetadata { metadata.sync(listOf(owned), account) }
        return enqueueEdition(book, owned.id, coordinator())
    }

    suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String {
        require(book.sourceId == KoboSource.ID)
        val revision = requireNotNull(book.sourceBookId) { "Choose an owned Kobo recording first." }
        check(ownedBooks(refresh = true).any { it.id == revision }) { "Sync your Kobo library and choose an owned recording first." }
        return enqueueEdition(book, revision, transfers)
    }

    private suspend fun enqueueEdition(book: Book, revision: String, transfers: DownloadCoordinator): String = enqueueMutex.withLock {
        val payload = KoboDownloadReference.encode(book.id, revision)
        val locator = "kobo:$payload"
        library.transaction {
            val current = requireNotNull(library.dao.book(book.id)) { "This saved book was removed." }
            check(!current.hasAudio) { "This saved book already has audio." }
            check(transfers.jobs.value.none { job ->
                job.source.startsWith("kobo:${book.id}~") && (job.state in TransferStates.active || job.state == TransferStates.QUEUED)
            }) { "This book already has an active Kobo download." }
            library.dao.save(current.copy(acquisitionUri = locator, acquisitionKind = TransferKind.HTTP_SET.name))
        }
        transfers.enqueue(book.title, locator, TransferKind.HTTP_SET, KoboSource.ID)
    }

    suspend fun resolveFiles(payload: String): List<HttpFileInput> {
        val ref = KoboDownloadReference.decode(payload)
        val target = requireNotNull(library.dao.book(ref.first)) { "This saved book was removed." }
        check(target.acquisitionUri == "kobo:$payload") { "A newer download replaced this Kobo request." }
        val owned = ownedBooks(refresh = true).singleOrNull { it.id == ref.second }
            ?: error("Reconnect Kobo and sync your library before retrying this owned recording.")
        return KoboBackup.resolveOwnedFiles(owned, account)
    }

    suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) {
        val ref = KoboDownloadReference.decode(payload)
        val target = requireNotNull(library.dao.book(ref.first)) { "This saved book was removed." }
        library.acceptDownload(jobId, target.title, "kobo:$payload", TransferKind.HTTP_SET.name,
            assets.map { AudioTrack(it.uri, it.name, it.durationMs, managed = true, sizeBytes = it.sizeBytes) },
            KoboSource.ID, targetBookId = target.id, expectedAcquisitionUri = "kobo:$payload", requireEmptyAudio = true)
        bestEffortKoboMetadata { metadata.sync(ownedBooks(), account) }
    }
}

internal object KoboDownloadReference {
    private val identifier = Regex("[A-Za-z0-9._-]{1,120}")
    fun encode(target: String, revision: String, request: String = java.util.UUID.randomUUID().toString()): String {
        require(identifier.matches(target) && identifier.matches(revision)) { "Invalid Kobo download reference." }
        require(runCatching { java.util.UUID.fromString(request) }.isSuccess) { "Invalid Kobo request identity." }
        return "$target~$revision~$request"
    }
    fun decode(payload: String): Pair<String, String> {
        val pieces = payload.split('~')
        require(pieces.size == 3) { "Invalid Kobo download reference." }
        encode(pieces[0], pieces[1], pieces[2])
        return pieces[0] to pieces[1]
    }
}

fun KoboBackupBook.catalogBook() = CatalogBook(KoboSource.ID, id, title, author.ifBlank { "Unknown author" },
    coverUrl = coverUrl, availabilityLabel = "In your Kobo library")

/** Public title/author matches are choices, never an automatic assertion of edition identity. */
internal fun matchingOwnedKoboEditions(offer: CatalogBook, owned: List<KoboBackupBook>): List<KoboBackupBook> {
    owned.firstOrNull { it.id == offer.id }?.let { return listOf(it) }
    val author = app.mybooks.sources.SearchRanking.normalize(offer.author)
    if (author.isBlank() || author == "unknown author") return emptyList()
    val title = app.mybooks.sources.SearchRanking.normalize(offer.title)
    return owned.filter { app.mybooks.sources.SearchRanking.normalize(it.title) == title &&
        app.mybooks.sources.SearchRanking.normalize(it.author) == author }
}

/** Only durable provider/recording identity links an owned shelf item to local audio. */
internal fun koboShelfBook(revision: String, books: List<Book>): Book? = books.filter { book ->
    book.sourceId == KoboSource.ID && book.sourceBookId == revision ||
        book.acquisitionSourceId == KoboSource.ID && book.acquisitionUri?.takeIf { it.startsWith("kobo:") }?.let {
            runCatching { KoboDownloadReference.decode(it.removePrefix("kobo:")).second == revision }.getOrDefault(false)
        } == true
}.sortedByDescending { it.hasAudio }.firstOrNull()

internal fun koboShelfJob(revision: String, jobs: List<TransferJob>): TransferJob? = jobs.filter { job ->
    job.source.startsWith("kobo:") && job.state !in setOf(TransferStates.CANCELLED, TransferStates.READY) &&
        runCatching { KoboDownloadReference.decode(job.source.removePrefix("kobo:")).second == revision }.getOrDefault(false)
}.sortedByDescending { it.state in TransferStates.active || it.state == TransferStates.QUEUED }.firstOrNull()

/** Metadata outages must not turn published audio or an authorized download into a failure. */
internal suspend fun bestEffortKoboMetadata(enrich: suspend () -> Unit) {
    try { enrich() }
    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { /* Covers and chapter labels can be repaired on the next sync. */ }
}
