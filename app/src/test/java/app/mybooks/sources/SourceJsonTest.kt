package app.mybooks.sources

import org.junit.Assert.*
import org.junit.Test

class SourceJsonTest {
    @Test fun enforcesDepthBeforeTreeParsingAndIgnoresQuotedBrackets() {
        assertThrows(SourceException.SourceChanged::class.java) { SourceJson.parse("[".repeat(65) + "0" + "]".repeat(65)) }
        assertEquals("[".repeat(100), (SourceJson.parse("\"" + "[".repeat(100) + "\"") as kotlinx.serialization.json.JsonPrimitive).content)
        assertNotNull(SourceJson.parse("{\"nested\":[{\"value\":1}]}"))
    }
}
