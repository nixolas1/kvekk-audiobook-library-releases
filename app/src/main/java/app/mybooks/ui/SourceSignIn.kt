package app.mybooks.ui

import app.mybooks.R

import androidx.compose.ui.res.stringResource

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AudiobookBaySignIn(onDismiss: () -> Unit, onSignIn: suspend (String, String) -> Unit) =
    SourcePasswordSignIn("AudiobookBay", "audiobookbay.lu", onDismiss, onSignIn)

@Composable
fun SourcePasswordSignIn(sourceName: String, domains: String, onDismiss: () -> Unit, onSignIn: suspend (String, String) -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Sign in to $sourceName") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Your account at $domains. The password is used to sign in and is not saved.")
                OutlinedTextField(username, { username = it }, label = { Text(stringResource(R.string.ui_username_e3b89e)) }, singleLine = true, enabled = !busy)
                OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.ui_password_e7cf3e)) }, singleLine = true, enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = !busy && username.isNotBlank() && password.isNotEmpty(), onClick = {
            scope.launch {
                busy = true; error = null
                try { onSignIn(username.trim(), password); password = ""; onDismiss() }
                catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Sign-in failed. Try again." }
                finally { password = ""; busy = false }
            }
        }) { Text(stringResource(R.string.ui_sign_in_bfd402)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = { password = ""; onDismiss() }) { Text(stringResource(R.string.ui_cancel_19766e)) } },
    )
}

/** Only official provider pages are allowed to navigate. No JavaScript bridge or file access. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OfficialSourceSignIn(
    initialUrl: String,
    allowedHosts: Set<String>,
    isCallback: (String) -> Boolean,
    onComplete: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var completing by remember { mutableStateOf(false) }
    var currentHost by remember { mutableStateOf(Uri.parse(initialUrl).host.orEmpty()) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val callback by rememberUpdatedState(isCallback)
    val complete by rememberUpdatedState(onComplete)
    var closed by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            closed = true
            webView?.apply { stopLoading(); clearHistory(); clearCache(true); removeAllViews(); destroy() }
            CookieManager.getInstance().removeAllCookies(null)
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
    }
    fun navigate(url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host !in allowedHosts || uri.userInfo != null || uri.port !in listOf(-1, 443)) {
            error = "This sign-in tried to leave the official provider website. Close it and try again."
            return true
        }
        if (callback(url)) {
            if (!completing) {
                completing = true
                scope.launch {
                    try { complete(url); onDismiss() }
                    catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Sign-in could not finish. Close it and try again." }
                }
            }
            return true
        }
        currentHost = uri.host.orEmpty()
        return false
    }
    Dialog(onDismissRequest = { if (!completing || error != null) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.ui_audible_sign_in_41d651), Modifier.padding(12.dp))
                    TextButton(enabled = !completing || error != null, onClick = onDismiss) { Text(stringResource(R.string.ui_close_7d9eb7)) }
                }
                Text(currentHost, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.ui_enter_your_amazon_login_on_this_official_page_efe45a),
                    Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, Modifier.padding(24.dp), color = MaterialTheme.colorScheme.error) }
                if (completing && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { context ->
                    WebView(context).apply {
                        webView = this
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.setSupportMultipleWindows(false)
                        @Suppress("DEPRECATION")
                        settings.saveFormData = false
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                if (request.isForMainFrame) navigate(request.url.toString()) else false
                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                if (url != null && navigate(url)) view.stopLoading()
                            }
                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, sslError: SslError) {
                                handler.cancel()
                                error = "The sign-in page could not establish a secure connection."
                            }
                        }
                        CookieManager.getInstance().removeAllCookies {
                            if (!closed && !navigate(initialUrl)) loadUrl(initialUrl)
                        }
                    }
                })
            }
        }
        BackHandler {
            if (!completing && webView?.canGoBack() == true) webView?.goBack()
            else if (!completing || error != null) onDismiss()
        }
    }
}
