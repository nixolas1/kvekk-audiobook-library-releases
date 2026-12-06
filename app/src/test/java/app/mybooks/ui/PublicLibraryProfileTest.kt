package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class PublicLibraryProfileTest {
    @Test fun `accepts only a numeric id or genuine https Goodreads profile`() {
        assertEquals("12345", goodreadsProfileId("12345"))
        assertEquals("12345", goodreadsProfileId("https://www.goodreads.com/user/show/12345-jane"))
        assertNull(goodreadsProfileId("https://evil.example/user/show/12345"))
        assertNull(goodreadsProfileId("https://goodreads.com@evil.example/user/show/12345"))
        assertNull(goodreadsProfileId("https://www.goodreads.com/book/show/12345"))
        assertNull(goodreadsProfileId("../12345"))
    }
}
