package app.mybooks.sources

/** A source that can read a person's explicitly public, unauthenticated book shelf. */
interface PublicShelfSource {
    val supportsPublicLibrary: Boolean
    val publicShelves: List<String>
    suspend fun publicShelf(profileId: String, shelf: String, onPage: suspend (List<PublicShelfBook>) -> Unit): PublicShelfResult
}

data class PublicShelfBook(val book: CatalogBook, val shelves: Set<String>, val userRating: Int? = null)

/** [complete] is true only after a confirmed empty next page, never after a cap or failed request. */
data class PublicShelfResult(val books: List<PublicShelfBook>, val complete: Boolean, val message: String? = null)
