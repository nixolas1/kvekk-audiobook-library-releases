package app.mybooks.sources.libro

import android.content.Context
import app.mybooks.data.*
import app.mybooks.downloads.*
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Durable download requests bind one target record to one freshly verified owned ISBN. */
class LibroLibraryRepository(context: Context, private val library: LibraryRepository,
    private val account: LibroAccount = LibroAccount.get(context), private val preferences: Preferences,
    private val coordinator: () -> DownloadCoordinator) {
    val libraryBooks get() = library.books
    val downloadJobs get() = coordinator().jobs
    private val mutex = Mutex()
    private val ownedMutex = Mutex()
    private var ownedCache: List<CatalogBook> = emptyList()
    private var ownedAt = 0L
    private var ownedEpoch = -1L
    suspend fun ownedBooks(refresh: Boolean = false): List<CatalogBook> = ownedMutex.withLock {
        if (!account.isSignedIn()) { ownedCache = emptyList(); ownedAt = 0; return@withLock emptyList() }
        val epoch = account.sessionGeneration()
        if (refresh || epoch != ownedEpoch || System.currentTimeMillis() - ownedAt > 120_000) {
            val books = account.library()
            check(epoch == account.sessionGeneration()) { "Libro.fm account changed. Sync again." }
            ownedCache = books; ownedAt = System.currentTimeMillis(); ownedEpoch = epoch
        }
        ownedCache
    }
    fun isSignedIn() = account.isSignedIn()
    fun hasDestination() = preferences.destination != null
    suspend fun chooseDestination(uri: android.net.Uri, name: String) { preferences.update(preferences.state.value.copy(folder = uri.toString(), folderName = name)) }
    suspend fun importCatalog(offer: CatalogBook): Book {
        require(offer.sourceId == LibroSource.ID)
        val id = library.add(Book(title = offer.title, author = offer.author, description = offer.description,
            coverUrl = offer.coverUrl, sourceId = LibroSource.ID, sourceBookId = offer.id, narrator = offer.narrator,
            durationMs = offer.durationMs, releaseDate = offer.releaseDate))
        return requireNotNull(library.dao.book(id))
    }
    suspend fun supportsDownload(isbn: String, refreshOwnership: Boolean = false): Boolean {
        check(ownedBooks(refreshOwnership).any { it.id == isbn }) { "This recording is not in your Libro.fm library." }
        return account.m4bUrl(isbn) != null
    }
    suspend fun acquire(offer: CatalogBook, target: Book?): String {
        require(offer.sourceId == LibroSource.ID)
        check(supportsDownload(offer.id, refreshOwnership = true)) { "This recording has no supported M4B. Use Files in your Libro.fm library for MP3 downloads." }
        val book = target?.let { requireNotNull(library.dao.book(it.id)) } ?: importCatalog(offer)
        return enqueueEdition(book, offer.id, coordinator())
    }
    suspend fun enqueue(book: Book, transfers: DownloadCoordinator): String {
        require(book.sourceId == LibroSource.ID)
        val isbn = requireNotNull(book.sourceBookId)
        check(supportsDownload(isbn, refreshOwnership = true)) { "This recording has no supported M4B. Use Files in your Libro.fm library." }
        return enqueueEdition(book, isbn, transfers)
    }
    private suspend fun enqueueEdition(book: Book, isbn: String, transfers: DownloadCoordinator): String = mutex.withLock {
        val payload = LibroDownloadReference.encode(book.id, isbn)
        val locator = "${LibroSource.ID}:$payload"
        library.transaction {
            val current = requireNotNull(library.dao.book(book.id)) { "This saved book was removed." }
            require(current.sourceId != LibroSource.ID || current.sourceBookId == isbn) { "Choose the same Libro.fm recording as this saved book." }
            check(!current.hasAudio) { "This saved book already has audio." }
            check(transfers.jobs.value.none { it.source.startsWith("${LibroSource.ID}:${book.id}~") && (it.state in TransferStates.active || it.state == TransferStates.QUEUED) }) { "This book already has an active Libro.fm download." }
            library.dao.save(current.copy(acquisitionUri = locator, acquisitionKind = TransferKind.HTTP_SET.name))
        }
        transfers.enqueue(book.title, locator, TransferKind.HTTP_SET, LibroSource.ID)
    }
    suspend fun resolveFiles(payload: String): List<HttpFileInput> {
        val (targetId, isbn) = LibroDownloadReference.decode(payload)
        val target = requireNotNull(library.dao.book(targetId)) { "This saved book was removed." }
        check(target.acquisitionUri == "${LibroSource.ID}:$payload") { "A newer download replaced this Libro.fm request." }
        check(ownedBooks(refresh = true).any { it.id == isbn }) { "Reconnect Libro.fm and sync your owned recordings before retrying." }
        val url = account.m4bUrl(isbn) ?: error("Libro.fm has no supported M4B for this recording. Use Files in your Libro.fm library.")
        return listOf(HttpFileInput(url, "${FileNames.sanitize(target.title)}.m4b", sequence = 0, transport = LibroTransferTransport(), stableIdentity = "${LibroSource.ID}:$isbn:m4b"))
    }
    suspend fun attachDownloaded(payload: String, assets: List<DownloadedAudio>, jobId: String) {
        val (id, _) = LibroDownloadReference.decode(payload)
        val target = requireNotNull(library.dao.book(id)) { "This saved book was removed." }
        library.acceptDownload(jobId, target.title, "${LibroSource.ID}:$payload", TransferKind.HTTP_SET.name,
            assets.map { AudioTrack(it.uri, it.name, it.durationMs, managed = true, sizeBytes = it.sizeBytes) },
            LibroSource.ID, targetBookId = id, expectedAcquisitionUri = "${LibroSource.ID}:$payload", requireEmptyAudio = true)
    }
}
internal object LibroDownloadReference {
    fun encode(target: String, isbn: String, request: String = java.util.UUID.randomUUID().toString()): String {
        require(Regex("[A-Za-z0-9._-]{1,120}").matches(target) && Regex("[0-9]{13}").matches(isbn)) { "Invalid Libro.fm download identity." }
        require(runCatching { java.util.UUID.fromString(request) }.isSuccess) { "Invalid Libro.fm request identity." }
        return "$target~$isbn~$request"
    }
    fun decode(payload: String): Pair<String, String> { val pieces = payload.split('~'); require(pieces.size == 3); encode(pieces[0], pieces[1], pieces[2]); return pieces[0] to pieces[1] }
}
