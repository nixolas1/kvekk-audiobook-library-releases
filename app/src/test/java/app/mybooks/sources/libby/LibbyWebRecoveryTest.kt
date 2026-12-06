package app.mybooks.sources.libby

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibbyWebRecoveryTest {
    private val loan = LibbyLoan("42", "card-1", "Fixture", "Author", null, "advantage", "17")
    private fun proof() = JSONObject().put("cardId", "card-1").put("titleId", "42")
        .put("libraryKey", "advantage").put("websiteId", "17")

    @Test fun sameTitleOnOtherCardOrLibraryIsNotExactLoan() {
        assertTrue(matchesLibbyBrowserLoan(proof(), loan))
        assertFalse(matchesLibbyBrowserLoan(proof().put("cardId", "other"), loan))
        assertFalse(matchesLibbyBrowserLoan(proof().put("libraryKey", "base-library"), loan))
        assertFalse(matchesLibbyBrowserLoan(proof().put("websiteId", "18"), loan))
        assertFalse(matchesLibbyBrowserLoan(proof().put("titleId", "43"), loan))
    }
    @Test fun missingScopeCannotAuthorizePreparation() {
        assertFalse(matchesLibbyBrowserLoan(JSONObject(), loan))
        assertFalse(matchesLibbyBrowserLoan(proof(), loan.copy(libraryKey = null)))
    }
    @Test fun consortiumBaseKeyProofMatchesLoanWithOptionalWebsiteId() {
        val consortiumLoan = loan.copy(libraryKey = "base-library", websiteId = null)
        val consortiumProof = proof().put("libraryKey", "base-library").put("websiteId", "")
        assertTrue(matchesLibbyBrowserLoan(consortiumProof, consortiumLoan))
        assertFalse(matchesLibbyBrowserLoan(consortiumProof.put("libraryKey", "other-library"), consortiumLoan))
    }
}
