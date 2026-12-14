package app.mybooks.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.nodes.DataNode
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.viewinterop.AndroidView
import app.mybooks.companion.EpubBook
import app.mybooks.companion.EpubIllustration
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

private const val COMPANION_HOST = "companion.kvekk.invalid"

internal data class CompanionScrollTarget(
    val docIndex: Int,
    val orderInDoc: Int? = null,
    val fragment: String? = null,
    val token: Int,
)

private data class LoadedPageKey(
    val archiveIdentity: Int,
    val docIndex: Int,
    val bgArgb: Int,
    val fgArgb: Int,
    val scrollToken: Int,
    val horizontalInsetDp: Int,
    val mutedHex: String,
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun CompanionEpubWebView(
    archive: CompanionZipArchive,
    epub: EpubBook,
    docIndex: Int,
    horizontalInsetDp: Int,
    scrollTarget: CompanionScrollTarget?,
    onOpenIllustration: (docIndex: Int, orderInDoc: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.isDark
    val bgArgb = scheme.background.toArgb()
    val fgArgb = scheme.onBackground.toArgb()
    val bgHex = scheme.background.toCssHex()
    val fgHex = scheme.onBackground.toCssHex()
    val mutedHex = scheme.onSurfaceVariant.toCssHex()
    val latestArchive by rememberUpdatedState(archive)
    val latestEpub by rememberUpdatedState(epub)
    val latestOnOpen by rememberUpdatedState(onOpenIllustration)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loadedKey by remember { mutableStateOf<LoadedPageKey?>(null) }
    var paintTick by remember { mutableStateOf(0) }

    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                removeJavascriptInterface("KvekkImage")
                clearHistory()
                removeAllViews()
                destroy()
            }
            webView = null
        }
    }

    val document = epub.documents.getOrNull(docIndex)
    val activeScrollOrder = scrollTarget?.takeIf { it.docIndex == docIndex }?.orderInDoc
    val pageKey = LoadedPageKey(
        archiveIdentity = System.identityHashCode(archive),
        docIndex = docIndex,
        bgArgb = bgArgb,
        fgArgb = fgArgb,
        scrollToken = scrollTarget?.takeIf { it.docIndex == docIndex }?.token ?: 0,
        horizontalInsetDp = horizontalInsetDp,
        mutedHex = mutedHex,
    )

    val preparedPage by produceState<Pair<LoadedPageKey, String>?>(null, pageKey, epub) {
        value = null
        val selected = document ?: return@produceState
        value = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            // Disposal may close the ZIP while its stream is being read. That is a
            // normal abandoned page, not an error to deliver to the next page.
            val raw = runCatching { archive.readUtf8(epub.opfDir + selected.href) }.getOrNull() ?: return@withContext null
            currentCoroutineContext().ensureActive()
            val rewritten = rewriteEpubHtml(raw, epub, docIndex, bgHex, fgHex, mutedHex,
                isDark, horizontalInsetDp, activeScrollOrder,
                scrollTarget?.takeIf { it.docIndex == docIndex }?.fragment)
            currentCoroutineContext().ensureActive()
            pageKey to rewritten
        }
    }

    AndroidView(
        modifier = modifier
            .drawBehind { if (paintTick >= 0) drawRect(Color.Transparent) }
            .semantics { stateDescription = if (loadedKey == pageKey) "Page loaded" else "Loading page" },
        factory = { context ->
            WebView(context).apply {
                webView = this
                setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                setBackgroundColor(bgArgb)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                configureCompanionWebSettings(settings, enableJs = true)
                addJavascriptInterface(
                    KvekkImageBridge { sourceDoc, order ->
                        mainHandler.post { latestOnOpen(sourceDoc, order) }
                    },
                    "KvekkImage",
                )
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = true
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                        interceptCompanionRequest(request, latestArchive, latestEpub)

                    override fun onPageFinished(view: WebView, url: String?) {
                        view.evaluateJavascript(
                            "(function(){var id=document.body&&document.body.getAttribute('data-kvekk-scroll');if(id){var el=document.getElementById(id);if(el&&el.scrollIntoView)el.scrollIntoView({behavior:'instant',block:'center'});}})();",
                            null,
                        )
                        view.post {
                            (view.tag as? LoadedPageKey)?.let { key ->
                                loadedKey = key
                                paintTick++
                            }
                            view.rootView?.invalidate()
                        }
                    }
                }
            }
        },
        update = { view ->
            view.setBackgroundColor(bgArgb)
            val prepared = preparedPage?.takeIf { it.first == pageKey }
            if (view.tag != pageKey && document != null && prepared != null) {
                view.tag = pageKey
                view.loadDataWithBaseURL(companionBaseUrl(epub.opfDir + document.href), prepared.second, "text/html", "utf-8", null)
            }
        },
    )
}

@Composable
internal fun CompanionSvgWebView(
    archive: CompanionZipArchive,
    epub: EpubBook,
    illustration: EpubIllustration,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val bgArgb = scheme.background.toArgb()
    val bgHex = scheme.background.toCssHex()
    val fgHex = scheme.onBackground.toCssHex()
    val latestArchive by rememberUpdatedState(archive)
    val latestEpub by rememberUpdatedState(epub)
    var webView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                clearHistory()
                removeAllViews()
                destroy()
            }
            webView = null
        }
    }

    val entryPath = epub.opfDir + illustration.href
    val fileName = entryPath.substringAfterLast('/')
    val key = "${System.identityHashCode(archive)}:${illustration.href}:$bgArgb"

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                webView = this
                setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                setBackgroundColor(bgArgb)
                configureCompanionWebSettings(settings, enableJs = false)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = true
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                        interceptCompanionRequest(request, latestArchive, latestEpub)
                }
            }
        },
        update = { view ->
            view.setBackgroundColor(bgArgb)
            if (view.tag != key) {
                view.tag = key
                val escapedSrc = org.jsoup.nodes.Entities.escape(fileName)
                val html = """
                    <!doctype html>
                    <html>
                    <head>
                    <meta name="viewport" content="width=device-width, initial-scale=1">
                    <style>
                    html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: $bgHex; color: $fgHex; display: flex; align-items: center; justify-content: center; }
                    img { max-width: 100%; max-height: 100%; width: auto; height: auto; object-fit: contain; }
                    </style>
                    </head>
                    <body><img src="$escapedSrc" alt=""></body>
                    </html>
                """.trimIndent()
                view.loadDataWithBaseURL(companionBaseUrl(entryPath), html, "text/html", "utf-8", null)
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun configureCompanionWebSettings(settings: WebSettings, enableJs: Boolean) {
    settings.javaScriptEnabled = enableJs
    settings.builtInZoomControls = true
    settings.displayZoomControls = false
    settings.loadWithOverviewMode = true
    settings.useWideViewPort = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.setSupportMultipleWindows(false)
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.domStorageEnabled = false
}

private class KvekkImageBridge(private val onOpen: (Int, Int) -> Unit) {
    @JavascriptInterface
    fun open(docIndex: Int, orderInDoc: Int) {
        onOpen(docIndex, orderInDoc)
    }
}

internal fun companionBaseUrl(entryPath: String): String {
    val clean = entryPath.trimStart('/')
    val dir = clean.substringBeforeLast('/', "")
    val encodedDir = if (dir.isEmpty()) "" else dir.split('/').filter { it.isNotEmpty() }.joinToString("/", postfix = "/") { segment ->
        java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }
    return "https://$COMPANION_HOST/$encodedDir"
}

internal val SCRIPT_URL_ATTRIBUTES = setOf("href", "xlink:href", "src", "action", "formaction", "poster")
private val SCRIPT_URL_SCHEMES = listOf("javascript:", "vbscript:", "livescript:")

/** Browsers ignore whitespace and control characters when resolving a URL scheme. */
internal fun isScriptSchemeUrl(value: String): Boolean {
    val compact = value.filterNot { it <= ' ' || it == '\u007F' }.lowercase(Locale.ROOT)
    return SCRIPT_URL_SCHEMES.any { compact.startsWith(it) }
}

private fun newCspNonce(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })

internal fun rewriteEpubHtml(
    rawHtml: String,
    epub: EpubBook,
    docIndex: Int,
    backgroundHex: String,
    foregroundHex: String,
    mutedHex: String,
    isDark: Boolean,
    horizontalInsetDp: Int,
    scrollOrderInDoc: Int?,
    scrollFragment: String? = null,
): String {
    val doc = Jsoup.parse(rawHtml)
    val document = epub.documents[docIndex]
    val orders = document.illustrations.withIndex().groupBy({ it.value }, { it.index })
        .mapValues { (_, indices) -> ArrayDeque(indices) }
    // Match the analyzer's DOM order before stripping unsupported publisher markup.
    doc.select("[data-kvekk-order]").removeAttr("data-kvekk-order")
    doc.allElements.filter { (it.tagName() == "img" && it.hasAttr("src")) || it.tagName() == "image" }.forEach { img ->
        val src = if (img.tagName() == "img") img.attr("src") else img.attr("xlink:href").ifEmpty { img.attr("href") }
        val canonical = epub.resolve(document.href, src) ?: return@forEach
        val order = orders[canonical]?.removeFirstOrNull() ?: return@forEach
        img.attr("id", "kvekk-img-$order")
        img.attr("data-kvekk-order", order.toString())
    }

    doc.select("script, base, iframe, frame, frameset, object, embed, portal, fencedframe, noscript").remove()
    doc.select("meta[http-equiv]").remove()
    doc.select("meta[name=viewport]").remove()

    doc.allElements.forEach { el ->
        val handlers = el.attributes().asList().map { it.key }.filter { it.startsWith("on", ignoreCase = true) }
        handlers.forEach(el::removeAttr)
        SCRIPT_URL_ATTRIBUTES.forEach { attr ->
            if (el.hasAttr(attr) && isScriptSchemeUrl(el.attr(attr))) el.removeAttr(attr)
        }
    }

    doc.select("img").forEach { img ->
        img.removeAttr("srcset")
        img.removeAttr("sizes")
        img.removeAttr("width")
        img.removeAttr("height")
    }

    fun stripSizingStyle(el: Element) {
        val raw = el.attr("style")
        if (raw.isBlank()) return
        val kept = raw.split(';')
            .map { it.trim() }
            .filter { decl ->
                val prop = decl.substringBefore(':').trim().lowercase(Locale.ROOT)
                prop.isNotEmpty() && prop !in setOf("width", "height", "max-width", "max-height", "min-width", "min-height")
            }
        if (kept.isEmpty()) el.removeAttr("style") else el.attr("style", kept.joinToString("; "))
    }

    doc.select("img, svg, image").forEach { media ->
        stripSizingStyle(media)
        media.parents().filter { it.tagName() in setOf("div", "figure") }.forEach(::stripSizingStyle)
    }

    val head = doc.head()
    // Publisher markup may smuggle script past the deny-list above (parser
    // differentials, missed attributes); only the app's own nonce'd script runs.
    // Prepend so the policy is enforced before any publisher head content loads.
    val scriptNonce = newCspNonce()
    head.prependElement("meta")
        .attr("http-equiv", "Content-Security-Policy")
        .attr("content", "default-src 'none'; script-src 'nonce-$scriptNonce'; " +
            "style-src 'unsafe-inline' https://$COMPANION_HOST; img-src https://$COMPANION_HOST; " +
            "font-src https://$COMPANION_HOST; base-uri 'none'; form-action 'none'")
    head.appendElement("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1")
    head.appendElement("style").appendText(
        """
        :root { color-scheme: ${if (isDark) "dark" else "light"}; }
        html, body {
            background-color: $backgroundHex !important;
            color: $foregroundHex !important;
            margin: 0 !important;
            font-family: Georgia, "Noto Serif", serif;
            font-size: 17px;
            line-height: 1.55;
            overflow-wrap: break-word;
        }
        body {
            padding: 16px ${horizontalInsetDp}px 28px ${horizontalInsetDp}px !important;
        }
        p, div, span, section, article, aside, header, footer, h1, h2, h3, h4, h5, h6, blockquote, li, dt, dd, td, th {
            color: inherit !important;
            background-color: transparent !important;
        }
        h1 { font-size: 1.3em; font-weight: 600; line-height: 1.3; margin: 0.15em 0 0.55em 0; }
        h2 { font-size: 1.15em; font-weight: 600; line-height: 1.3; margin: 0.35em 0 0.45em 0; }
        h3 { font-size: 1.05em; font-weight: 600; line-height: 1.3; }
        figure { margin: 16px 0; text-align: center; }
        figcaption { color: $mutedHex !important; font-size: 0.88em; margin-top: 6px; }
        img, svg, image { max-width: 100% !important; height: auto !important; }
        img[data-kvekk-order], image[data-kvekk-order] { cursor: pointer !important; pointer-events: auto !important; }
        a, a:link, a:visited, a:hover, a:active {
            color: inherit !important;
            text-decoration: none !important;
            pointer-events: none !important;
            cursor: default !important;
        }
        """.trimIndent(),
    )

    val body = doc.body()
    if (scrollOrderInDoc != null) {
        body.attr("data-kvekk-scroll", "kvekk-img-$scrollOrderInDoc")
    } else if (scrollFragment != null) {
        body.attr("data-kvekk-scroll", scrollFragment)
    } else {
        body.removeAttr("data-kvekk-scroll")
    }
    body.appendElement("script").attr("nonce", scriptNonce).appendChild(DataNode(
        """
        (function() {
            document.addEventListener('click', function(e) {
                var node = e.target;
                while (node && node !== document.body) {
                    var order = node.getAttribute && node.getAttribute('data-kvekk-order');
                    if (order != null && window.KvekkImage && window.KvekkImage.open) {
                        e.preventDefault();
                        window.KvekkImage.open($docIndex, Number(order));
                        return;
                    }
                    node = node.parentNode;
                }
            }, true);
            function scrollTarget() {
                var id = document.body && document.body.getAttribute('data-kvekk-scroll');
                if (id) {
                    var target = document.getElementById(id);
                    if (target && target.scrollIntoView) {
                        target.scrollIntoView({ behavior: 'instant', block: 'center' });
                    }
                }
            }
            if (document.readyState === 'complete') scrollTarget();
            else window.addEventListener('load', scrollTarget);
        })();
        """.trimIndent(),
    ))
    return doc.outerHtml()
}

internal fun interceptCompanionRequest(
    request: WebResourceRequest,
    archive: CompanionZipArchive,
    epub: EpubBook,
): WebResourceResponse {
    val url = request.url ?: return emptyWebResponse()
    if (!url.scheme.equals("https", ignoreCase = true) || !url.host.equals(COMPANION_HOST, ignoreCase = true)) {
        return emptyWebResponse()
    }
    val rawPath = url.encodedPath ?: return emptyWebResponse()
    val decoded = try {
        URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        return emptyWebResponse()
    }
    val normalized = normalizeZipPath(decoded) ?: return emptyWebResponse()
    val entryName = archive.resolveEntryName(normalized) ?: return emptyWebResponse()
    val mimeType = resolveMimeType(entryName, epub).lowercase(Locale.ROOT)
    // Only passive reader resources can be fetched from the archive. Documents are
    // prepared separately; never serve publisher markup into a browsing context.
    if (request.isForMainFrame || mimeType !in PASSIVE_COMPANION_MIME_TYPES) return emptyWebResponse()
    val stream = archive.openStream(entryName) ?: return emptyWebResponse()
    val encoding = if (mimeType.startsWith("text/") || mimeType.contains("xml") || mimeType.contains("json")) "utf-8" else null
    return WebResourceResponse(mimeType, encoding, 200, "OK", mapOf(
        "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline' https://$COMPANION_HOST; img-src https://$COMPANION_HOST; font-src https://$COMPANION_HOST; sandbox",
        "X-Content-Type-Options" to "nosniff",
    ), stream)
}

private fun normalizeZipPath(path: String): String? {
    val parts = mutableListOf<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> parts += segment
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString("/")
}

private fun resolveMimeType(entryName: String, epub: EpubBook): String {
    val relative = if (epub.opfDir.isNotEmpty() && entryName.startsWith(epub.opfDir, ignoreCase = true)) {
        entryName.substring(epub.opfDir.length)
    } else {
        entryName
    }
    epub.mediaTypes[relative]?.takeIf { it.isNotBlank() }?.let { return it }
    epub.mediaTypes.entries.firstOrNull { entryName.endsWith(it.key, ignoreCase = true) }?.value
        ?.takeIf { it.isNotBlank() }?.let { return it }
    return when (entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "css" -> "text/css"
        "xhtml", "html", "htm" -> "text/html"
        "xml" -> "application/xml"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        else -> "application/octet-stream"
    }
}

internal val PASSIVE_COMPANION_MIME_TYPES = setOf(
    "image/png", "image/jpeg", "image/gif", "image/webp", "image/svg+xml", "image/avif",
    "text/css", "font/woff", "font/woff2", "font/ttf", "font/otf",
    "application/font-woff", "application/vnd.ms-fontobject",
)

private fun emptyWebResponse(): WebResourceResponse =
    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

private fun Color.toCssHex(): String {
    val argb = toArgb()
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
}
