package app.mybooks.recommendations

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Read the pinned upstream format, retaining no covers, descriptions or recording facts. */
object LootTableImport {
    const val VERSION = "0.1.6"
    const val COMMIT = "3c2869cb79969c79160fd4c48244dd0ca38534cd"
    const val URL = "https://raw.githubusercontent.com/Feanaroo/loot-table/$COMMIT/public/data.json"
    const val SHA256 = "8afd7dc8e30410f641830398906e04f17e94df28ee66499ee17ee1ba77cf5c31"
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable private data class Work(
        val key: String, val ident: String, val title: String, val authors: List<String>,
        val firstAsin: String = "", val core: Boolean, val mentions: Int = 0,
    )
    @Serializable private data class Upstream(
        val format: Int, val builtAt: String, val works: List<Work>,
        val tags: Map<String, Map<String, List<String>>>, val books: Map<String, List<JsonArray>>,
        val lists: List<List<JsonArray>>, val quality: Map<String, Double>,
        val status: Map<String, List<String>> = emptyMap(),
    )
    fun parse(text: String): SeriesCatalog {
        val source = json.decodeFromString<Upstream>(text)
        require(source.format == 1 && source.works.isNotEmpty()) { "Unsupported Loot Table catalog" }
        val groups = source.works.groupBy { it.ident }
        val ids = source.works.associate { it.key to it.ident }
        val works = groups.toSortedMap().map { (id, editions) ->
            val representative = editions.sortedWith(compareByDescending<Work> { it.mentions }.thenBy { it.key }).first()
            val key = representative.key
            RankableSeries(id, representative.title, representative.authors,
                asins = editions.flatMap { w -> source.books[w.key].orEmpty().map { it[0].jsonPrimitive.content } + w.firstAsin }.filter { it.isNotBlank() }.toSet(),
                tags = source.tags[key].orEmpty().flatMap { (group, tags) -> tags.map { "$group:$it" } }.toSet(),
                core = representative.core, quality = source.quality[key], status = source.status[key]?.firstOrNull() ?: "unknown")
        }
        val lists = source.lists.map { entries ->
            val ranks = mutableMapOf<String, Int>()
            entries.forEach { row ->
                val id = ids[row[0].jsonPrimitive.content] ?: error("Unknown series in tier list")
                val rank = row[1].jsonPrimitive.int
                require(rank >= 0)
                ranks[id] = minOf(rank, ranks[id] ?: rank)
            }
            val positions = ranks.values.distinct().sorted().withIndex().associate { it.value to it.index }
            ranks.mapValues { (_, rank) -> positions.getValue(rank) }
        }
        return SeriesCatalog(source.builtAt, VERSION, works, lists)
    }
}
