package app.mybooks.sources.libby

import org.junit.Assert.*
import org.junit.Test

class LibbyCommittedPageTest {
    @Test fun pendingOfficialUrlDoesNotTrustForeignCommittedDocument() {
        val page = LibbyCommittedPage()
        page.navigationStarted("https://library.example/sign-in")
        page.committed("https://library.example/sign-in")
        assertNull(page.snapshot())
        page.navigationStarted("https://libbyapp.com/open/loan/fixture")
        assertNull(page.snapshot())
        page.committed("https://library.example/sign-in")
        assertNull(page.snapshot())
        page.committed("https://libbyapp.com/open/loan/fixture")
        assertNotNull(page.snapshot())
    }

    @Test fun anyPendingNavigationInvalidatesOldDocumentProofEvenToSameOrigin() {
        val page = LibbyCommittedPage()
        page.navigationStarted("https://libbyapp.com/one")
        page.committed("https://libbyapp.com/one")
        val first = requireNotNull(page.snapshot())
        page.navigationStarted("https://libbyapp.com/two")
        assertFalse(page.matches(first))
        page.committed("https://libbyapp.com/one")
        assertNull(page.snapshot())
        page.committed("https://libbyapp.com/two")
        assertNotNull(page.snapshot())
        assertFalse(page.matches(first))
        page.invalidate()
        assertNull(page.snapshot())
    }

    @Test fun officialSignInCanNavigateExternallyAndRestartsWithFreshDocumentAuthority() {
        val page = LibbyCommittedPage()
        val recovery = LibbyRecoveryNavigation()
        page.navigationStarted("https://libbyapp.com/"); page.committed("https://libbyapp.com/")
        val original = requireNotNull(page.snapshot())
        recovery.begin(original)
        assertTrue(recovery.claimApproval())
        recovery.status(LibbyRecoveryStatus.SignIn("Sign in"))
        page.navigationStarted("https://library.example/sso")
        page.committed("https://library.example/sso")
        assertFalse(page.matches(original))
        assertEquals(LibbyRecoveryNavigation.AfterAttempt.WAIT_FOR_SIGN_IN, recovery.afterAttempt(page.snapshot()))
        assertFalse(recovery.shouldStart(page.snapshot()))
        page.navigationStarted("https://libbyapp.com/")
        assertFalse(page.matches(original))
        assertEquals(LibbyRecoveryNavigation.AfterAttempt.WAIT_FOR_SIGN_IN, recovery.afterAttempt(page.snapshot()))
        page.committed("https://libbyapp.com/")
        val returned = requireNotNull(page.snapshot())
        assertFalse(page.matches(original))
        assertEquals(LibbyRecoveryNavigation.AfterAttempt.RESTART, recovery.afterAttempt(returned))
        assertTrue(recovery.shouldStart(returned))
        recovery.begin(returned)
        assertFalse(recovery.shouldStart(returned))
        // A fresh document never revives old proof or grants a second clone approval.
        assertFalse(recovery.claimApproval())
        assertFalse(page.matches(original))
        assertTrue(page.matches(returned))
        assertEquals(LibbyRecoveryNavigation.AfterAttempt.FAIL, recovery.afterAttempt(returned))
    }

    @Test fun recreatedPreparationCannotApproveAnotherBrowserClone() {
        val recovery = LibbyRecoveryNavigation()
        recovery.restoreApprovalUsed()
        recovery.begin(1)
        assertTrue(recovery.approvalUsed)
        assertFalse(recovery.claimApproval())
    }

    @Test fun ordinaryPreparationCannotBecomeAnUnprivilegedSignInWait() {
        val recovery = LibbyRecoveryNavigation()
        recovery.begin(1)
        recovery.status(LibbyRecoveryStatus.Preparing("Preparing"))
        assertEquals(LibbyRecoveryNavigation.AfterAttempt.FAIL, recovery.afterAttempt(null))
    }

    @Test fun onlyExactSecureOfficialOriginsCanCommitTrustedProof() {
        for (url in listOf("http://libbyapp.com/", "https://libbyapp.com:8443/", "https://libbyapp.com.example/", "https://user@libbyapp.com/")) {
            val page = LibbyCommittedPage()
            page.navigationStarted(url); page.committed(url)
            assertNull(page.snapshot())
        }
        for (url in listOf("https://libbyapp.com/", "https://share.libbyapp.com/")) {
            val page = LibbyCommittedPage()
            page.navigationStarted(url); page.committed(url)
            assertNotNull(page.snapshot())
        }
    }
}
