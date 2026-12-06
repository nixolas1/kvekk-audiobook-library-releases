package app.mybooks.sources.audiobookshelf

import app.mybooks.sources.*

/** Native catalog adapter; each result retains this server account's exact recording namespace. */
class AudiobookshelfSource(private val repository: () -> AudiobookshelfRepository) : CatalogSource {
    override val info = SourceInfo(AudiobookshelfRepository.SOURCE_ID, "Audiobookshelf", "Your books from a personal server", true)
    override val permissions = SourcePermissions(emptyList(), listOf("catalog.search", "acquisition.resolve"))
    override suspend fun search(query: String): List<CatalogBook> {
        val repo = repository()
        val c = repo.state.value.connection?.takeIf { it.connected && it.libraryId != null } ?: return emptyList()
        return repo.browse(query = query).items.map { item -> CatalogBook(info.id,
            listOf(c.id, c.accountId, item.libraryId, item.id).joinToString(":"), item.title, item.author,
            description = item.description, coverUrl = repo.coverReference(item, c.id), series = item.series, durationMs = (item.durationSeconds * 1000).toLong(),
            sizeBytes = item.sizeBytes, narrator = item.narrator, availabilityLabel = "In your Audiobookshelf library") }
    }
}
