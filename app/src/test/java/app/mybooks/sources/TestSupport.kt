package app.mybooks.sources

/** Records requested URLs and replies from a queue-like function. */
class FakeFetcher(private val reply: (String) -> FetchResult) : HttpFetcher {
    val requests = mutableListOf<String>()
    override suspend fun get(url: String, allowedHosts: Set<String>): FetchResult {
        requests += url
        return reply(url)
    }
}

fun ok(body: String) = FetchResult(200, body)

fun book(
    title: String,
    author: String = "",
    id: String = title,
    series: String? = null,
    tags: List<String> = emptyList(),
    sourceId: String = "s",
) = BookProfile(sourceId, id, title, author, series, tags)

/** Valid package JSON with overridable pieces. */
fun packageJson(
    id: String = "org.example.books",
    domains: String = "\"api.example.org\", \"cdn.example.org\"",
    baseUrl: String = "https://api.example.org/",
    searchUrl: String = "https://api.example.org/search?q={query}",
    extra: String = "",
    execution: String = "declarative-json",
    auth: String = "none",
    fields: String = "\"id\": \"id\", \"title\": \"title\", \"author\": \"authors[].name\", \"cover\": \"cover\", \"audioUrl\": \"audio\", \"description\": \"summary\", \"tags\": \"tags[]\"",
) = """
{
  "id": "$id", "name": "Example", "description": "d", "version": "1.0.0",
  "protocolVersion": 1, "execution": "$execution",
  "capabilities": ["catalog.search"],
  "domains": [$domains],
  "baseUrl": "$baseUrl",
  "authentication": {"type": "$auth"},
  "search": {"url": "$searchUrl", "resultsPath": "items", $extra "fields": {$fields}}
}
""".trimIndent()
