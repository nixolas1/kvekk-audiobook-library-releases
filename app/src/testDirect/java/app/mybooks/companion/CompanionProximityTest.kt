package app.mybooks.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionProximityTest {
    @Test fun ordersOwnThenDistanceAndExcludesDecoration() {
        val book = EpubAnalyzer.analyze(tempEpub())
        val images = CompanionProximity.nearby(book, 2)
        assertEquals(listOf(2, 2, 1, 3, 0), images.map { it.docIndex })
        assertTrue(images.none { it.kind == IllustrationKind.DECORATION })
        assertEquals(listOf(0, 1), images.take(2).map { it.orderInDoc })
    }
}
