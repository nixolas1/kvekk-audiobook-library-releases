package app.mybooks.sources.audible

import app.mybooks.sources.SearchRanking
import app.mybooks.sources.SourceException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Audible's category tree (`GET 1.0/catalog/categories`), flattened with each node's ancestor names, and topic matching. */
internal object AudibleCategories {
    class Node(val id: String, val name: String, val ancestors: List<String>)

    private const val MAX_NODES = 3000
    private const val MAX_DEPTH = 5

    /** Topic words people use → the category name Audible uses (both normalized). */
    private val aliases = mapOf(
        "sci fi" to "science fiction", "scifi" to "science fiction",
        "thriller" to "thriller suspense", "thrillers" to "thriller suspense", "suspense" to "thriller suspense",
        "biography" to "biographies memoirs", "biographies" to "biographies memoirs", "memoir" to "biographies memoirs", "memoirs" to "biographies memoirs",
        "mysteries" to "mystery",
    )
    /** Parents that make a same-named category the genre itself rather than a crossover (Romance > Fantasy). */
    private val genreParents = mapOf("fantasy" to "science fiction fantasy", "science fiction" to "science fiction fantasy")
    private val crossoverParents = listOf("romance", "teen", "young adult", "children", "kids")

    fun parse(body: String): List<Node> {
        val roots = try { JSONObject(body).optJSONArray("categories") } catch (e: JSONException) {
            throw SourceException.SourceChanged("not JSON", e)
        } ?: throw SourceException.SourceChanged("missing categories")
        val out = ArrayList<Node>()
        fun walk(arr: JSONArray, path: List<String>) {
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_NODES) return
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id"); val name = o.optString("name")
                if (id.isEmpty() || name.isEmpty()) continue
                out += Node(id, name, path)
                if (path.size + 1 < MAX_DEPTH) o.optJSONArray("children")?.let { walk(it, path + name) }
            }
        }
        walk(roots, emptyList())
        return out
    }

    /** The best category named like [topic], or null. Prefers the genre's home branch, avoids crossover branches, then the shallowest. */
    fun match(topic: String, nodes: List<Node>): Node? {
        val t = SearchRanking.normalize(topic).let { aliases[it] ?: it }
        if (t.isEmpty()) return null
        val candidates = nodes.filter { SearchRanking.normalize(it.name) == t }
        fun penalty(n: Node): Int {
            val parents = n.ancestors.map(SearchRanking::normalize)
            var p = n.ancestors.size
            if (genreParents[t]?.let { it in parents } == true) p -= 10
            if (t !in crossoverParents && parents.any { it in crossoverParents }) p += 10
            return p
        }
        return candidates.minByOrNull(::penalty)
    }
}
