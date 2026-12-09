package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.CookieManager
import android.widget.LinearLayout
import android.widget.Button
import android.widget.TextView
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.view.View
import android.view.Gravity
import android.content.Context
import android.content.Intent
import android.webkit.WebResourceResponse
import android.webkit.WebChromeClient
import android.os.Message
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mybooks.AudiobookApp
import app.mybooks.downloads.LibbyReference
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.libby.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keeps the official library journey in app, without exposing native account credentials to JavaScript. */
class LibbyBrowserActivity : ComponentActivity() {
    private var web: WebView? = null
    @Volatile private var currentPage: HttpUrl? = null
    @Volatile private var navigationVersion = 0L
    private var embeddedReader: LibbyEmbeddedReader? = null
    private var proofNavigation = -1L
    private val committedPage = LibbyCommittedPage()
    private var proofDocument = -1L
    private val recoveryNavigation = LibbyRecoveryNavigation()
    private var preparing = false
    private var recoveryJob: kotlinx.coroutines.Job? = null
    private var transferRequest: LibbyBrowserTransfer.Request? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (app.mybooks.DistributionChannel.isPlayDistribution) {
            intent.getStringExtra("url")?.takeIf(::isOfficialLibbyDestination)?.let { url ->
                runCatching { openLibbyApp(url, ::startActivity) { } }
            }
            finish()
            return
        }
        if (savedInstanceState?.getBoolean("libby-browser-approval-used") == true) recoveryNavigation.restoreApprovalUsed()
        val url = intent.getStringExtra("url")
        if (url == null || !allowedLibbyPage(url)) { finish(); return }
        val requestId = intent.getStringExtra("libby-transfer")
        transferRequest = requestId?.let(LibbyBrowserTransfer::request)
        if (requestId != null && transferRequest == null) { finish(); return }
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        if (transferRequest != null) {
            layout.addView(androidx.compose.ui.platform.ComposeView(this).apply {
                setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    val settings by (application as AudiobookApp).preferences.state.collectAsState()
                    AppTheme(settings.theme) { Surface {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            TextButton(onClick = { recoveryJob?.cancel(); finish() }) { Text("Cancel preparation") }
                        }
                    } }
                }
            }, LinearLayout.LayoutParams(-1, dp(56)))
        } else layout.addView(Button(this).apply { text = "Done · Return to Kvekk"; setOnClickListener { finish() } })
        val origin = TextView(this).apply { setPadding(dp(24), dp(8), dp(24), dp(8)); text = java.net.URI(url).host }
        layout.addView(origin)
        val help = TextView(this).apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
        var retryPreparation: () -> Unit = {}
        val loginInfo = TextView(this).apply { setPadding(dp(24), dp(8), dp(24), dp(8)); visibility = View.GONE }
        layout.addView(loginInfo)
        val reassurance = TextView(this).apply {
            text = "Kvekk is handling this automatically. No taps needed."
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        val preparationState = androidx.compose.runtime.mutableStateOf<LibbyRecoveryStatus>(LibbyRecoveryStatus.Preparing("Connecting to Libby…"))
        val preparationOverlay = androidx.compose.ui.platform.ComposeView(this).apply {
            setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val settings by (application as AudiobookApp).preferences.state.collectAsState()
                AppTheme(settings.theme) {
                    LibbyPreparationContent(transferRequest?.loan?.title.orEmpty(), preparationState.value) { retryPreparation() }
                }
            }
            visibility = if (transferRequest == null) View.GONE else View.VISIBLE
        }
        help.text = "Connecting to Libby…"
        var onOfficialPageReady: (() -> Unit)? = null
        val browser = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.setSupportMultipleWindows(true)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest): WebResourceResponse? {
                    request.url.toString().toHttpUrlOrNull()?.let { embeddedReader?.observe(it) }
                    return null
                }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val destination = request.url.toString()
                    val allowed = allowedLibbyNavigation(destination)
                    if (allowed && request.isForMainFrame) committedPage.navigationStarted(destination)
                    return !allowed
                }
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    val allowed = allowedLibbyNavigation(url)
                    if (allowed) committedPage.navigationStarted(url)
                    return !allowed
                }
                override fun onPageCommitVisible(view: WebView, url: String) {
                    committedPage.committed(url)
                    onOfficialPageReady?.invoke()
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (committedPage.snapshot() != null) onOfficialPageReady?.invoke()
                }
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    navigationVersion++
                    committedPage.navigationStarted(url)
                    embeddedReader?.cancel()
                    currentPage = url.toHttpUrlOrNull()?.takeIf { allowedLibbyNavigation(url) }
                    if (currentPage == null) { view.stopLoading(); return }
                    origin.text = runCatching { java.net.URI(url).host }.getOrDefault("")
                }
            }
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                // During transfer preparation a page cannot turn a popup into a
                // privileged browser-initiated navigation on the parent WebView.
                if (!isUserGesture || transferRequest != null) return false
                val popup = WebView(this@LibbyBrowserActivity)
                popup.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val destination = request.url.toString()
                        if (allowedLibbyNavigation(destination)) { committedPage.navigationStarted(destination); browser.loadUrl(destination) }
                        popup.destroy()
                        return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
        val presentation = if (transferRequest != null)
            LibbyPreparationPresentation(browser, preparationOverlay, help, loginInfo, origin, reassurance) { preparationState.value = it } else null
        presentation?.render(LibbyRecoveryStatus.Preparing("Connecting to Libby…"))
        web = browser
        val embedded = if (transferRequest != null) LibbyEmbeddedReader(browser, lifecycleScope) {
            check(proofNavigation == navigationVersion && committedPage.matches(proofDocument)) { "The official parent page changed." }
        }.also { embeddedReader = it } else null
        fun startRecovery() {
            if (!preparing) transferRequest?.let { request ->
                val committedDocument = committedPage.snapshot()
                if (committedDocument == null) {
                    help.text = "Return to the official Libby page, then try again."
                    presentation?.render(LibbyRecoveryStatus.Failure(help.text.toString()))
                    return
                }
                proofNavigation = navigationVersion
                proofDocument = committedDocument
                recoveryNavigation.begin(committedDocument)
                preparing = true
                presentation?.render(LibbyRecoveryStatus.Preparing("Checking this loan and preparing its audio…"))
                help.text = "Checking this loan and preparing its audio…"
                recoveryJob = lifecycleScope.launch {
                    var recoveryPhase = "loan-refresh"
                    var succeeded = false
                    try {
                        val app = application as AudiobookApp
                        val fresh = app.libby.loans().firstOrNull { it.cardId == request.loan.cardId && it.id == request.loan.id }
                            ?: error("This loan is no longer available on the connected card.")
                        recoveryPhase = "browser-session"
                        val trustedDocument = { committedPage.matches(committedDocument) }
                        LibbyWebRecovery(browser, trustedDocument).open(fresh, authorize = { code ->
                            check(trustedDocument()) { "The official Libby page changed." }
                            if (!recoveryNavigation.claimApproval()) throw java.io.IOException("Sign in to Libby to continue this preparation.")
                            app.libby.authorizeBrowserSession(fresh, code, trustedDocument)
                        }) { state ->
                            recoveryNavigation.status(state)
                            presentation?.render(state)
                        }
                        recoveryPhase = "loan-confirmation"
                        val confirmed = app.libby.loans().firstOrNull { it.cardId == fresh.cardId && it.id == fresh.id }
                            ?: error("This loan is no longer available.")
                        check(confirmed.libraryKey == fresh.libraryKey && confirmed.reserveId == fresh.reserveId &&
                            (confirmed.dueAtEpochMs == null || confirmed.dueAtEpochMs > System.currentTimeMillis()))
                        proofNavigation = navigationVersion
                        val reader = requireNotNull(embedded)
                        recoveryPhase = "reader-snapshot"
                        val snapshot = reader.snapshot()
                        val framePage = snapshot.getJSONObject("snapshot").getString("page").toHttpUrlOrNull() ?: error("The reader changed.")
                        recoveryPhase = "reader-collection"
                        val (player, resolved) = reader.collect(snapshot, fresh, verify = { part, index, manifestBytes ->
                            val cookie = if (part.url.host == framePage.host) CookieManager.getInstance().getCookie(part.url.toString()).orEmpty() else ""
                            app.libby.verifyBrowserPart(framePage, part, cookie, index, manifestBytes)
                        }) { completed, total -> presentation?.render(LibbyRecoveryStatus.Preparing("$completed of $total audio parts prepared", completed, total)) }
                        recoveryPhase = "queue-handoff"
                        val job = app.transfers.jobs.value.firstOrNull { it.id == request.jobId && it.kind == TransferKind.LIBBY && it.source == LibbyReference.encode(fresh.cardId, fresh.id) }
                            ?: error("This download is no longer available.")
                        check(job.state in setOf(TransferStates.WAITING_LIBBY, TransferStates.FAILED, TransferStates.PAUSED))
                        check(proofNavigation == navigationVersion)
                        val cookieManager = CookieManager.getInstance()
                        val rootOriginUrl = player.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
                        val rootCookie = cookieManager.getCookie(rootOriginUrl).orEmpty()
                        val cookies = buildMap {
                            if (rootCookie.isNotBlank()) put(rootOriginUrl, rootCookie)
                            resolved.parts.filter { it.url.host == player.host }.forEach { part ->
                                put(part.url.toString(), cookieManager.getCookie(part.url.toString()).orEmpty())
                            }
                        }
                        LibbyBrowserTransfer.stage(request.copy(loan = fresh), player, resolved, cookies)
                        check(app.transfers.resumePreparedLibby(request.jobId)) { "This download is no longer ready to continue." }
                        help.text = "Audio prepared. Kvekk is downloading this loan."
                        succeeded = true
                        finish()
                    } catch (failure: TimeoutCancellationException) { recoveryDiagnostic(recoveryPhase, failure); help.text = "The official player took too long to prepare this loan. Try again." }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { recoveryDiagnostic(recoveryPhase, failure); help.text = "Libby could not prepare this loan. Check the connection, then try again." }
                    finally { embedded?.cancel(); preparing = false
                        if (!succeeded && !isFinishing && !isDestroyed) {
                            when (recoveryNavigation.afterAttempt(committedPage.snapshot())) {
                                LibbyRecoveryNavigation.AfterAttempt.FAIL -> presentation?.render(LibbyRecoveryStatus.Failure(help.text.toString()))
                                LibbyRecoveryNavigation.AfterAttempt.WAIT_FOR_SIGN_IN -> presentation?.render(LibbyRecoveryStatus.SignIn(
                                    "Finish signing in to your library. Kvekk will continue when you return to Libby."))
                                LibbyRecoveryNavigation.AfterAttempt.RESTART -> onOfficialPageReady?.invoke()
                            }
                        }
                    }
                }
            }
        }
        retryPreparation = { startRecovery() }
        val content = FrameLayout(this).apply {
            addView(browser, FrameLayout.LayoutParams(-1, -1))
            addView(preparationOverlay, FrameLayout.LayoutParams(-1, -1))
        }
        layout.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        onOfficialPageReady = {
            if (transferRequest != null && !preparing && recoveryNavigation.shouldStart(committedPage.snapshot())) startRecovery()
        }
        committedPage.navigationStarted(url)
        if (savedInstanceState == null || transferRequest != null) browser.loadUrl(url) else browser.restoreState(savedInstanceState)
        // Back (button or gesture) walks the page history first, then returns to Kvekk.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                recoveryJob?.cancel()
                if (transferRequest != null) { finish(); return }
                if (web?.canGoBack() == true) web?.goBack() else finish()
            }
        })
    }
    private fun recoveryDiagnostic(phase: String, failure: Exception) {
        if (app.mybooks.BuildConfig.DEBUG) {
            val tag = safeRecoveryErrorTag(failure)
            val readerCode = embeddedReader?.lastDiagnosticCode ?: "none"
            android.util.Log.d("LibbyRecovery", "phase=$phase failure=${failure.javaClass.simpleName} tag=$tag readerCode=$readerCode")
        }
    }
    private fun safeRecoveryErrorTag(failure: Exception): String {
        if (failure is TimeoutCancellationException) return "timeout"
        if (failure is CancellationException) return "cancelled"
        val msg = failure.message.orEmpty()
        return when {
            "no longer available" in msg -> "loan-unavailable"
            "browser loan changed" in msg -> "loan-mismatch"
            "setup code" in msg -> "setup-code"
            "parent page changed" in msg || "official Libby page changed" in msg -> "parent-changed"
            "Listen in Libby" in msg || "official player first" in msg -> "reader-missing"
            "origin changed" in msg || "document changed" in msg || "reader changed" in msg -> "reader-changed"
            "edition" in msg -> "edition-mismatch"
            "another loan" in msg || "different audiobook" in msg -> "title-mismatch"
            "ordered file list" in msg || "duplicate audio" in msg || "repeated an audio part" in msg -> "manifest-invalid"
            "verified audio files" in msg -> "verification-mismatch"
            "could not prepare this loan" in msg -> "reader-prepare-failed"
            "no longer ready to continue" in msg -> "queue-unavailable"
            "Update Android System WebView" in msg -> "webview-unsupported"
            failure is java.io.IOException -> "io-error"
            failure is IllegalStateException -> "illegal-state"
            failure is IllegalArgumentException -> "illegal-argument"
            else -> "unknown"
        }
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onSaveInstanceState(outState: Bundle) { outState.putBoolean("libby-browser-approval-used", recoveryNavigation.approvalUsed); if (transferRequest == null) web?.saveState(outState); super.onSaveInstanceState(outState) }
    override fun onDestroy() { recoveryJob?.cancel(); if (!app.mybooks.DistributionChannel.isPlayDistribution && !isChangingConfigurations) intent.getStringExtra("libby-transfer")?.let(LibbyBrowserTransfer::close); embeddedReader?.cancel(); committedPage.invalidate(); currentPage = null; web?.destroy(); web = null; super.onDestroy() }

    companion object {
        fun openForLoan(context: Context, loan: LibbyLoan, jobId: String) {
            val url = libbyDownloadRecoveryUrl(LibbyReference.encode(loan.cardId, loan.id), emptyList(), loan.libraryKey)
                ?: error("This loan has no verified library page. Refresh your Libby loans first.")
            if (app.mybooks.DistributionChannel.isPlayDistribution) {
                openLibbyApp(url, context::startActivity) { }
                return
            }
            val id = LibbyBrowserTransfer.begin(loan, jobId)
            context.startActivity(Intent(context, LibbyBrowserActivity::class.java).putExtra("url", url).putExtra("libby-transfer", id))
        }

    }
}

/** Actual iframe elements on the trusted official page are navigation provenance; network helper documents are not. */
internal fun selectOfficialLibbyReaderFrame(parent: HttpUrl, sources: List<String>): HttpUrl? {
    if (!parent.isHttps || parent.username.isNotEmpty() || parent.password.isNotEmpty() || parent.port != 443 ||
        parent.host !in setOf("libbyapp.com", "share.libbyapp.com")) return null
    return sources.mapNotNull { it.toHttpUrlOrNull() }.filter(LibbyBrowserTransfer::playerHost)
        .distinctBy { it.toString() }.singleOrNull()
}

internal fun allowedLibbyPage(url: String): Boolean = runCatching {
    val uri = java.net.URI(url)
    uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
        uri.host in setOf("libbyapp.com", "share.libbyapp.com")
}.getOrDefault(false)

/** Identity-provider redirects may leave Libby; the current origin stays visible above the page. */
internal fun allowedLibbyNavigation(url: String): Boolean = runCatching {
    val uri = java.net.URI(url)
    val host = uri.host?.lowercase() ?: return false
    uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
        host.matches(Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+")) &&
        host.any(Char::isLetter) &&
        listOf("localhost", "local", "lan", "internal", "home", "arpa").none { host == it || host.endsWith(".$it") }
}.getOrDefault(false)

/** Native presentation gate shared with offline QA fixtures. Provider controls unlock only for sign-in. */
internal class LibbyPreparationPresentation(
    private val browser: WebView,
    private val overlay: View,
    private val help: TextView,
    private val loginInfo: TextView,
    private val origin: TextView,
    private val reassurance: TextView,
    private val onStatus: (LibbyRecoveryStatus) -> Unit = {},
) {
    var allowsBrowserInteraction = false
        private set

    init {
        browser.setOnTouchListener { _, _ -> !allowsBrowserInteraction }
        overlay.isFocusableInTouchMode = true
    }

    fun render(status: LibbyRecoveryStatus) {
        onStatus(status)
        allowsBrowserInteraction = status is LibbyRecoveryStatus.SignIn
        reassurance.visibility = if (status is LibbyRecoveryStatus.Preparing) View.VISIBLE else View.GONE
        help.text = status.message
        loginInfo.text = status.message
        overlay.visibility = if (allowsBrowserInteraction) View.GONE else View.VISIBLE
        loginInfo.visibility = if (allowsBrowserInteraction) View.VISIBLE else View.GONE
        origin.visibility = if (allowsBrowserInteraction) View.VISIBLE else View.GONE
        browser.importantForAccessibility = if (allowsBrowserInteraction) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (allowsBrowserInteraction) browser.requestFocus() else {
            browser.clearFocus()
            overlay.requestFocus()
        }
    }
}
