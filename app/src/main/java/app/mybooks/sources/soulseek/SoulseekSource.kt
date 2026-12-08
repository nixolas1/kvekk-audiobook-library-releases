package app.mybooks.sources.soulseek

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.CatalogSource
import app.mybooks.sources.SourceException
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.SourcePermissions
import app.mybooks.sources.normalizeQuery
import kotlinx.coroutines.CancellationException

/**
 * Peer-to-peer audiobook file source backed by a user's Soulseek / Seeker account.
 * Returns only truthful file/peer facts; never fabricates covers, synopses, narrators, or series.
 */
class SoulseekSource(
    private val credentialsProvider: () -> SoulseekCredentials?,
    private val client: SoulseekClient,
    private val offerStore: SoulseekOfferStore,
) : CatalogSource {
    override val info = SourceInfo(
        id = ID,
        name = NAME,
        description = DESCRIPTION,
        builtIn = true,
    )

    override val permissions = SourcePermissions(
        domains = listOf(SoulseekServerConfig.DEFAULT_HOST),
        capabilities = listOf("account.sign-in", "acquisition.resolve", "catalog.download-only"),
        allowsExternalImages = false,
    )

    override suspend fun search(query: String): List<CatalogBook> {
        offerStore.awaitLoaded()
        val normalized = normalizeQuery(query)
        val credentials = credentialsProvider() ?: throw SourceException.AuthRequired(401)
        val sanitized = SoulseekGrouping.sanitizeSearchQuery(normalized).ifBlank { normalized }

        suspend fun fetch(term: String): List<SoulseekSearchResponse> = try {
            client.search(credentials, term)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SoulseekAuthException) {
            throw SourceException.AuthRequired(401)
        } catch (e: SoulseekException) {
            throw SourceException.Network(e)
        }

        val primaryResponses = fetch(sanitized)
        var offers = SoulseekGrouping.group(sanitized, primaryResponses)
        if (offers.isEmpty()) {
            val fallback = SoulseekGrouping.fallbackSearchQuery(sanitized)
            if (fallback != null) {
                val fallbackResponses = fetch(fallback)
                offers = SoulseekGrouping.group(fallback, fallbackResponses)
            }
        }
        offerStore.putAll(offers)
        return offers.filter { offerStore.get(it.id) != null }.map { it.toCatalogBook() }
    }

    companion object {
        const val ID = "soulseek"
        const val NAME = "Soulseek"
        const val DESCRIPTION =
            "Peer-to-peer audiobook search and downloads using your Soulseek or Seeker account. " +
                "Audio files only; metadata comes from your other sources."
    }
}
