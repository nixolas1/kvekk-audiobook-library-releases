package app.mybooks.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PickBooksLayoutTest {
    @Test fun compactGridFitsThreeNormalPhoneCoversAndKeepsTwoAtNarrowOrLargeType() {
        assertEquals(3, pickGridColumns(400f, 1f))
        assertEquals(3, pickGridColumns(411f, 1.1f))
        assertEquals(2, pickGridColumns(360f, 1f))
        assertEquals(2, pickGridColumns(400f, 1.3f))
    }
}
