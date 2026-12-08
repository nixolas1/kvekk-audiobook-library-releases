package app.mybooks.sources.libby

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Trust comes from the main-frame commit callback, never WebView's pending visible URL. */
internal class LibbyCommittedPage {
    private data class State(val generation: Long, val requested: HttpUrl?, val committed: HttpUrl?)
    @Volatile private var state = State(0, null, null)

    fun navigationStarted(url: String) {
        val old = state
        state = State(old.generation + 1, canonical(url), null)
    }

    /** Called only by WebViewClient.onPageCommitVisible for the main frame. */
    fun committed(url: String) {
        val old = state
        val actual = canonical(url)
        if (actual != null && actual == old.requested) state = old.copy(committed = actual)
    }

    fun snapshot(): Long? = state.let { if (official(it.committed)) it.generation else null }
    fun matches(generation: Long): Boolean = snapshot() == generation
    fun invalidate() { state = State(state.generation + 1, null, null) }

    private fun canonical(url: String): HttpUrl? = url.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()
    private fun official(url: HttpUrl?): Boolean = url != null && url.isHttps && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.host in setOf("libbyapp.com", "share.libbyapp.com")
}

/** A sign-in journey may navigate freely, but each native recovery attempt belongs to one document. */
internal class LibbyRecoveryNavigation {
    enum class AfterAttempt { FAIL, WAIT_FOR_SIGN_IN, RESTART }
    private var document: Long? = null
    private var signingIn = false
    var approvalUsed = false
        private set
    fun restoreApprovalUsed() { approvalUsed = true }
    fun claimApproval(): Boolean {
        if (approvalUsed) return false
        approvalUsed = true
        return true
    }
    fun begin(document: Long) { this.document = document; signingIn = false }
    fun status(state: LibbyRecoveryStatus) { signingIn = state is LibbyRecoveryStatus.SignIn }
    fun shouldStart(current: Long?): Boolean = current != null && current != document
    fun afterAttempt(current: Long?): AfterAttempt = when {
        !signingIn || current == document -> AfterAttempt.FAIL
        current == null -> AfterAttempt.WAIT_FOR_SIGN_IN
        else -> AfterAttempt.RESTART
    }
}
