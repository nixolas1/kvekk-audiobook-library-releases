package app.mybooks.sources.soulseek

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.LibraryRepository
import app.mybooks.data.hasAudio
import app.mybooks.downloads.DownloadedAudio
import app.mybooks.sources.CatalogBook
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates Soulseek account sign-in, offer pinning, non-destructive target book binding,
 * transfer enqueueing, and post-download track attachment.
 */
class SoulseekLibraryRepository(
    private val library: LibraryRepository,
    private val account: SoulseekAccount,
    private val client: SoulseekClient,
    private val offerStore: SoulseekOfferStore,
    private val enqueueTransfer: (title: String, locator: String) -> String,
) {
    private val acquireMutex = Mutex()

    val accountState: StateFlow<SoulseekAccountState> get() = account.state
    val connectionState: StateFlow<SoulseekConnectionState> get() = client.connectionState

    fun isSignedIn(): Boolean = account.isSignedIn()

    suspend fun signIn(
        username: String,
        password: String,
        host: String = SoulseekServerConfig.DEFAULT_HOST,
        port: Int = SoulseekServerConfig.DEFAULT_PORT,
    ) {
        val cleanUser = username.trim()
        val cleanHost = host.trim().ifEmpty { SoulseekServerConfig.DEFAULT_HOST }
        val usernameError = SoulseekProtocol.validateUsername(cleanUser)
        require(usernameError == null) { usernameError!! }
        require(password.isNotEmpty()) { "Enter your Soulseek password." }
        require(port in 1..65535) { "Soulseek server port must be between 1 and 65535." }
        val credentials = SoulseekCredentials(
            username = cleanUser,
            password = password,
            serverHost = cleanHost,
            serverPort = port,
        )
        client.testLogin(credentials)
        account.save(credentials)
    }

    suspend fun checkConnection() {
        val credentials = account.credentials()
            ?: throw SoulseekAuthException("Sign in to Soulseek first.")
        client.ensureConnected(credentials)
    }

    fun disconnect() {
        client.disconnect()
        account.clear()
    }

    fun offer(offerId: String): SoulseekOffer? = offerStore.get(offerId)

    suspend fun importCatalog(offer: CatalogBook): Book {
        require(offer.sourceId == SoulseekSource.ID) { "Choose a Soulseek result." }
        val id = library.add(
            Book(
                title = offer.title,
                author = offer.author.ifBlank { "Unknown author" },
                description = "",
                coverUrl = null,
                sourceId = SoulseekSource.ID,
                sourceBookId = offer.id,
                durationMs = offer.durationMs,
                sizeBytes = offer.sizeBytes,
            ),
        )
        return requireNotNull(library.dao.book(id))
    }

    suspend fun acquire(offer: CatalogBook, targetBook: Book? = null): String = acquireMutex.withLock {
        offerStore.awaitLoaded()
        require(offer.sourceId == SoulseekSource.ID) { "Choose a Soulseek result." }
        check(account.isSignedIn()) { "Sign in to Soulseek in Sources first." }
        check(offerStore.get(offer.id) != null) { "This Soulseek result expired. Search again to download." }

        val locator = locatorFor(offer.id)
        offerStore.pin(offer.id)

        val boundBook = try {
            if (targetBook != null) {
                bindTargetBook(targetBook.id, locator)
            } else {
                val createdId = library.add(
                    Book(
                        title = offer.title,
                        author = offer.author.ifBlank { "Unknown author" },
                        description = offer.description,
                        coverUrl = offer.coverUrl,
                        series = offer.series,
                        sourceId = SoulseekSource.ID,
                        sourceBookId = offer.id,
                        durationMs = offer.durationMs,
                        sizeBytes = offer.sizeBytes,
                        acquisitionUri = locator,
                        acquisitionKind = ACQUISITION_KIND,
                        acquisitionSourceId = SoulseekSource.ID,
                    ),
                )
                bindTargetBook(createdId, locator)
            }
        } catch (e: Throwable) {
            offerStore.unpin(offer.id)
            throw e
        }

        try {
            enqueueTransfer(boundBook.title, locator)
        } catch (e: Throwable) {
            offerStore.unpin(offer.id)
            throw e
        }
    }

    suspend fun enqueueBook(book: Book): String = acquireMutex.withLock {
        offerStore.awaitLoaded()
        check(account.isSignedIn()) { "Sign in to Soulseek in Sources first." }
        val offerId = offerIdFrom(book)
            ?: throw IllegalArgumentException("This book does not reference a Soulseek offer.")
        check(offerStore.get(offerId) != null) { "This Soulseek result expired. Search again to download." }

        val locator = locatorFor(offerId)
        offerStore.pin(offerId)
        val boundBook = try {
            bindTargetBook(book.id, locator)
        } catch (e: Throwable) {
            offerStore.unpin(offerId)
            throw e
        }
        try {
            enqueueTransfer(boundBook.title, locator)
        } catch (e: Throwable) {
            offerStore.unpin(offerId)
            throw e
        }
    }

    suspend fun attachDownloaded(
        offerId: String,
        assets: List<DownloadedAudio>,
        jobId: String,
    ) {
        val locator = locatorFor(offerId)
        val allBooks = library.dao.allBooks()
        val target = allBooks.firstOrNull { it.acquisitionUri == locator && !it.hasAudio }
            ?: allBooks.firstOrNull { it.acquisitionUri == locator }
            ?: allBooks.firstOrNull { it.acquisitionId == jobId }
        val tracks = assets.map { asset ->
            AudioTrack(
                uri = asset.uri,
                name = asset.name,
                durationMs = asset.durationMs,
                managed = true,
                sizeBytes = asset.sizeBytes,
            )
        }
        val title = target?.title
            ?: offerStore.get(offerId)?.let { it.inferredTitle.ifBlank { it.folderLabel } }
            ?: "Soulseek audiobook"

        library.acceptDownload(
            jobId = jobId,
            title = title,
            source = locator,
            kind = ACQUISITION_KIND,
            assets = tracks,
            sourceId = SoulseekSource.ID,
            targetBookId = target?.id,
            expectedAcquisitionUri = target?.takeIf { it.acquisitionUri == locator }?.acquisitionUri,
            requireEmptyAudio = target != null,
        )
        offerStore.unpin(offerId)
    }

    /**
     * Binds acquisition fields onto an existing library record without modifying any
     * catalog metadata (title, author, cover, description, series, narrator, releaseDate).
     */
    private suspend fun bindTargetBook(bookId: String, locator: String): Book = library.transaction {
        val current = requireNotNull(library.dao.book(bookId)) { "This saved book was removed." }
        check(!current.hasAudio) { "This saved book already has audio." }
        val updated = current.copy(
            acquisitionUri = locator,
            acquisitionKind = ACQUISITION_KIND,
            acquisitionSourceId = SoulseekSource.ID,
        )
        library.dao.save(updated)
        updated
    }

    private fun offerIdFrom(book: Book): String? {
        val fromUri = book.acquisitionUri
            ?.takeIf { it.startsWith("${SoulseekSource.ID}:") }
            ?.substringAfter(':')
            ?.takeIf { it.isNotBlank() }
        if (fromUri != null) return fromUri
        if (book.sourceId == SoulseekSource.ID) {
            return book.sourceBookId?.takeIf { it.isNotBlank() }
        }
        return null
    }

    companion object {
        const val ACQUISITION_KIND = "SOULSEEK"

        fun locatorFor(offerId: String): String = "${SoulseekSource.ID}:$offerId"
    }
}
