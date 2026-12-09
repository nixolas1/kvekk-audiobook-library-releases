package app.mybooks.sources.libby

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class LibbyResolvedMedia(val url: HttpUrl, val cookie: String)

/** Uses the real player's seek operation only when native metadata lacks working media URLs. */
internal class LibbyPlayerResolver(private val context: Context) {
    suspend fun resolve(web: HttpUrl, message: String, parts: List<LibbyPart>): Map<String, LibbyResolvedMedia> = withContext(Dispatchers.Main) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
            throw IOException("This Libby loan needs a newer Android System WebView. Update it and try again.")
        val profileName = "kvekk-libby-${UUID.randomUUID()}"
        val profiles = ProfileStore.getInstance()
        val profile = profiles.getOrCreateProfile(profileName)
        val found = ConcurrentHashMap<String, HttpUrl>()
        val expected = parts.map { it.url.encodedPath }.toSet()
        val view = WebView(context)
        WebViewCompat.setProfile(view, profileName)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        val mute = "document.querySelectorAll('audio,video').forEach(a=>{a.muted=true;a.pause()});"
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString().toHttpUrlOrNull() ?: return blocked()
                if (!url.isHttps) return blocked()
                if (url.host == web.host && url.encodedPath in expected && !url.query.isNullOrBlank()) found[url.encodedPath] = url
                // The isolated player needs only its publisher's trusted web assets.
                if (!(url.host == "libbyapp.com" || url.host.endsWith(".libbyapp.com") || url.host.endsWith(".overdrive.com") || url.host.endsWith(".listen.libbyshelf.com"))) return blocked()
                return null
            }
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript("$mute new MutationObserver(()=>{$mute}).observe(document.documentElement,{childList:true,subtree:true});", null)
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val url = request.url.toString().toHttpUrlOrNull() ?: return true
                return !url.isHttps || !(url.host == web.host || url.host.endsWith(".libbyapp.com") || url.host.endsWith(".overdrive.com") || url.host.endsWith(".listen.libbyshelf.com"))
            }
        }
        try {
            withTimeout(90000) {
                view.loadUrl(web.newBuilder().encodedQuery(message).build().toString())
                var ready = false
                repeat(100) {
                    if (!ready) {
                        var answer: String? = null
                        view.evaluateJavascript("Boolean(window.BIF&&BIF.objects&&BIF.objects.compass&&BIF.objects.spool)") { answer = it }
                        delay(100)
                        ready = answer == "true"
                    }
                }
                if (!ready) throw IOException("Libby's player could not prepare this loan.")
                view.evaluateJavascript("window.__kvekkOriginalFloc=BIF.objects.spool.focus?BIF.objects.spool.focus.floc:0;$mute", null)
                parts.forEachIndexed { index, part ->
                    if (!found.containsKey(part.url.encodedPath)) {
                        view.evaluateJavascript("$mute BIF.objects.compass.at({floc:${index + 0.1}}).seek();", null)
                        repeat(40) { if (!found.containsKey(part.url.encodedPath)) delay(100) }
                    }
                }
                view.evaluateJavascript("$mute BIF.objects.compass.at({floc:window.__kvekkOriginalFloc||0}).seek();", null)
                delay(200)
                if (!expected.all { found.containsKey(it) }) throw IOException("Libby's player did not provide every audio part. Open this loan in Libby and try again.")
                found.mapValues { (_, url) -> LibbyResolvedMedia(url, profile.cookieManager.getCookie(url.toString()).orEmpty()) }
            }
        } catch (_: TimeoutCancellationException) {
            throw IOException("Libby's player took too long to prepare this loan. Try again.")
        } finally {
            withContext(NonCancellable) {
                view.evaluateJavascript("$mute if(window.BIF&&window.__kvekkOriginalFloc!==undefined)BIF.objects.compass.at({floc:window.__kvekkOriginalFloc}).seek();", null)
                delay(150)
            }
            view.stopLoading()
            view.loadUrl("about:blank")
            view.destroy()
            // Some providers defer profile release until after WebView destruction.
            try { profiles.deleteProfile(profileName) } catch (_: IllegalStateException) {
                profile.cookieManager.removeAllCookies(null)
                profile.webStorage.deleteAllData()
            }
        }
    }
    /** User initiated on the visible official player; no login code or bearer is injected. */
    suspend fun collectVisible(view: WebView, web: HttpUrl, plan: LibbyAudioPlan,
        observed: Map<String, HttpUrl>, validateDocument: () -> Unit, status: (String) -> Unit): LibbyAudioPlan = withContext(Dispatchers.Main) {
        suspend fun evaluate(script: String): String = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            try {
                validateDocument()
                view.evaluateJavascript(script) {
                    if (continuation.isActive) try { validateDocument(); continuation.resumeWith(Result.success(it)) }
                    catch (failure: Exception) { continuation.resumeWith(Result.failure(failure)) }
                }
            } catch (failure: Exception) { continuation.resumeWith(Result.failure(failure)) }
        }
        val position = evaluate("JSON.stringify({floc:window.BIF?.objects?.spool?.focus?.floc??null,muted:Array.from(document.querySelectorAll('audio,video')).map(a=>a.muted),paused:Array.from(document.querySelectorAll('audio,video')).map(a=>a.paused)})")
        val original = runCatching { JSONObject(org.json.JSONTokener(position).nextValue() as String) }.getOrNull()
            ?: throw IOException("Libby's player is not ready. Start this loan in the official player first.")
        val floc = original.optDouble("floc", Double.NaN)
        if (!floc.isFinite()) throw IOException("Libby's player did not provide its listening position.")
        try {
            evaluate("document.querySelectorAll('audio,video').forEach(a=>{a.muted=true;a.pause()});true")
            plan.parts.forEachIndexed { index, part ->
                if (!observed.containsKey(part.url.encodedPath) && part.url.query.isNullOrBlank()) {
                    status("Preparing audio file ${index + 1} of ${plan.parts.size}")
                    evaluate("window.BIF.objects.compass.at({floc:${index + 0.1}}).seek();true")
                    withTimeout(12_000) { while (!observed.containsKey(part.url.encodedPath)) delay(100) }
                }
            }
            plan.copy(parts = plan.parts.map { part ->
                val url = observed[part.url.encodedPath] ?: part.url.takeIf { !it.query.isNullOrBlank() }
                    ?: throw IOException("The official player did not supply every audio file. This loan cannot be sent to Kvekk yet.")
                check(url.host == web.host && url.isHttps) { "The player changed its audio host." }
                part.copy(url = url)
            })
        } finally {
            withContext(NonCancellable) {
                try { withTimeout(1500) {
                    evaluate("try{window.BIF.objects.compass.at({floc:$floc}).seek()}catch(e){};document.querySelectorAll('audio,video').forEach((a,i)=>{a.muted=${original.optJSONArray("muted") ?: "[]"}[i]??false;if(${original.optJSONArray("paused") ?: "[]"}[i]===false){a.play().catch(()=>{})}else a.pause()});true")
                } } catch (_: Exception) { /* A destroyed browser cannot restore; never strand a transfer coroutine. */ }
            }
        }
    }
    private fun blocked() = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
}
