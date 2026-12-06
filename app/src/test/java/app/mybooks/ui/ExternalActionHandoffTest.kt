package app.mybooks.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalActionHandoffTest {
    @Test fun deichmanShareTitleUsesOfficialLibraryRoute() {
        assertEquals(
            "https://libbyapp.com/library/deichman/everything/page-1/5821063",
            libbyLibraryUrl("no.deichman.libby", "https://share.libbyapp.com/title/5821063"),
        )
    }

    @Test fun librarySpecificTitleKeepsItsLibrary() {
        val url = "https://libbyapp.com/library/nsdc/everything/page-1/9967284"
        assertEquals(url, libbyLibraryUrl("no.deichman.libby", url))
        assertNull(libbyLibraryUrl("another-source", url))
    }

    @Test fun otherSourcesDoNotAcquireDeichmanRouting() {
        assertNull(libbyLibraryUrl("other.libby", "https://share.libbyapp.com/title/5821063"))
    }

    @Test fun unexpectedUrlsRemainUntouched() {
        listOf(
            "http://share.libbyapp.com/title/5821063",
            "https://share.libbyapp.com.evil.example/title/5821063",
            "https://share.libbyapp.com@evil.example/title/5821063",
            "https://share.libbyapp.com/title/not-a-number",
            "https://share.libbyapp.com/title/5821063/extra",
            "https://share.libbyapp.com/title/5821063?redirect=elsewhere",
            "https://share.libbyapp.com/title/5821063#fragment",
            "https://share.libbyapp.com/title/%35%38%32%31%30%36%33",
            "https://share.libbyapp.com/availability/deichman/5821063",
            "https://libbyapp.com/library/nsdc/unknown/9967284",
        ).forEach { assertNull(it, libbyLibraryUrl("no.deichman.libby", it)) }
    }
    @Test fun appHandoffAcceptsOnlyOfficialScopedDestinations() {
        org.junit.Assert.assertTrue(isOfficialLibbyDestination("https://libbyapp.com/library/deichman"))
        org.junit.Assert.assertTrue(isOfficialLibbyDestination("https://libbyapp.com/library/nsdc/everything/page-1/42"))
        listOf("https://libbyapp.com.evil.example/library/deichman", "https://libbyapp.com/library/deichman?redirect=evil", "http://libbyapp.com/library/deichman").forEach {
            org.junit.Assert.assertFalse(isOfficialLibbyDestination(it))
        }
    }
}
