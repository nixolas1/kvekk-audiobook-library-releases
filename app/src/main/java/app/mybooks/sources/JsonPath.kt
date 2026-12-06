package app.mybooks.sources

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Tiny declarative path language, not a script: dot-separated object keys, each optionally
 * followed by `[]` (every array element) or `[n]` (one element). `""` is the root.
 * Examples: `data.items`, `authors[].name`, `files[0].url`.
 */
class JsonPath private constructor(private val steps: List<Step>, val source: String) {
    private sealed interface Step {
        data class Key(val name: String) : Step
        data object All : Step
        data class At(val index: Int) : Step
    }

    /** All matching values, in document order. Missing keys and type mismatches yield nothing. */
    fun select(root: JsonElement): List<JsonElement> {
        var current = listOf(root)
        for (step in steps) {
            current = when (step) {
                is Step.Key -> current.mapNotNull { (it as? JsonObject)?.get(step.name) }
                Step.All -> current.flatMap { (it as? JsonArray) ?: emptyList() }
                is Step.At -> current.mapNotNull { (it as? JsonArray)?.getOrNull(step.index) }
            }
            if (current.isEmpty()) return emptyList()
        }
        return current
    }

    /** Scalar strings among matches (arrays are flattened one level), blank and null dropped. */
    fun strings(root: JsonElement): List<String> = select(root).flatMap { e ->
        if (e is JsonArray) e.mapNotNull(::scalar) else listOfNotNull(scalar(e))
    }.filter { it.isNotBlank() }

    private fun scalar(e: JsonElement): String? = when (e) {
        is JsonNull -> null
        is JsonPrimitive -> e.contentOrNull
        else -> null
    }

    companion object {
        const val MAX_LENGTH = 120
        const val MAX_STEPS = 10
        private val key = Regex("^[A-Za-z0-9_\$@-]+\$")
        private val index = Regex("^\\[(\\d{0,4})]")

        val ROOT = JsonPath(emptyList(), "")

        /** Throws [SourceException.InvalidPackage] naming [what] on malformed paths. */
        fun parse(path: String, what: String): JsonPath {
            if (path.isEmpty()) return ROOT
            if (path.length > MAX_LENGTH) bad(what, "path is too long")
            val steps = ArrayList<Step>()
            for (segment in path.split('.')) {
                var rest = segment
                val bracket = rest.indexOf('[')
                val name = if (bracket < 0) rest else rest.substring(0, bracket)
                rest = if (bracket < 0) "" else rest.substring(bracket)
                if (name.isNotEmpty()) {
                    if (!key.matches(name)) bad(what, "invalid key '$name' in path '$path'")
                    steps += Step.Key(name)
                } else if (bracket < 0) bad(what, "empty segment in path '$path'")
                while (rest.isNotEmpty()) {
                    val m = index.find(rest) ?: bad(what, "bad index syntax in path '$path'")
                    steps += if (m.groupValues[1].isEmpty()) Step.All else Step.At(m.groupValues[1].toInt())
                    rest = rest.substring(m.value.length)
                }
            }
            if (steps.size > MAX_STEPS) bad(what, "path has too many steps")
            return JsonPath(steps, path)
        }

        private fun bad(what: String, why: String): Nothing = throw SourceException.InvalidPackage("$what: $why")
    }
}
