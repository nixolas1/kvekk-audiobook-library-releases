package app.mybooks.sources

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Check structure iteratively before the JSON tree reader can recurse. Brackets in strings are data. */
object SourceJson {
    const val MAX_DEPTH = 64
    fun requireBounded(text: String): String {
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in text) {
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> { depth++; if (depth > MAX_DEPTH) throw SourceException.SourceChanged("Source JSON is nested too deeply.") }
                '}', ']' -> depth--
            }
        }
        return text
    }
    fun parse(text: String): JsonElement = Json.parseToJsonElement(requireBounded(text))
}
