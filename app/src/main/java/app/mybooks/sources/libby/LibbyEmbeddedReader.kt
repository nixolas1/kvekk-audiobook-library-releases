package app.mybooks.sources.libby

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.UUID

/** Explicit, origin-scoped messages reach the actual authenticated reader iframe without navigating it. */
internal class LibbyEmbeddedReader(private val view: WebView, private val scope: CoroutineScope, private val validateParent: () -> Unit) {
    @Volatile private var nonce: String? = null
    @Volatile private var expectedOrigin: HttpUrl? = null
    private var peer: JavaScriptReplyProxy? = null
    private var pending: CompletableDeferred<JSONObject>? = null
    private var verifyPart: (suspend (LibbyPart, Int, List<Long>) -> LibbyPart?)? = null
    @Volatile private var planParts: Map<String, LibbyPart> = emptyMap()
    private var orderedParts: List<LibbyPart> = emptyList()
    private var manifestBytes: List<Long> = emptyList()
    private var selectedPath: String? = null
    private var selectingPath: String? = null
    private val verifiedParts = mutableMapOf<String, LibbyPart>()
    private val claimedUrls = mutableSetOf<String>()
    private val claimedCdnPaths = mutableSetOf<String>()
    private val candidates = mutableListOf<HttpUrl>()
    private var diagnosticActive = false
    private var observedReader = 0
    private var observedCdn = 0
    private var probesReader = 0
    private var probesCdn = 0
    private var armedParts = 0
    private var selectedOrdinal = -1
    private var lastCode = "none"
    internal val lastDiagnosticCode: String get() = lastCode
    private fun diagnostic(phase: String) {
        if (app.mybooks.BuildConfig.DEBUG && diagnosticActive) android.util.Log.d("LibbyBrowserProof",
            "phase=$phase armed=$armedParts selected=$selectedOrdinal observedReader=$observedReader observedCdn=$observedCdn probesReader=$probesReader probesCdn=$probesCdn verified=${verifiedParts.size} code=$lastCode")
    }
    private var status: ((Int, Int) -> Unit)? = null
    @Volatile private var parts: Set<String> = emptySet()
    private val supported = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    init {
        if (supported) {
            val origins = setOf("https://*.listen.libbyapp.com", "https://*.listen.overdrive.com", "https://*.listen.libbyshelf.com")
            WebViewCompat.addWebMessageListener(view, "KvekkReader", origins) { _, message, sourceOrigin, isMainFrame, reply ->
                try {
                    validateParent()
                    val actual = sourceOrigin.toString().toHttpUrlOrNull() ?: return@addWebMessageListener
                    val expected = expectedOrigin ?: return@addWebMessageListener
                    if (isMainFrame || !LibbyBrowserTransfer.playerHost(actual) || actual.host != expected.host || actual.scheme != expected.scheme) return@addWebMessageListener
                    val raw = message.data ?: return@addWebMessageListener
                    if (raw.length > 2 * 1024 * 1024) return@addWebMessageListener
                    val data = JSONObject(raw)
                    if (data.optString("nonce") != nonce) return@addWebMessageListener
                    when (data.optString("type")) {
                        "snapshot" -> { peer = reply; data.put("sourceOrigin", actual.toString()); diagnostic("origin-handshake"); pending?.complete(data) }
                        "complete" -> pending?.complete(data)
                        "candidate" -> {
                            val candidate = data.optString("url").toHttpUrlOrNull()
                            val path = data.optString("path")
                            val part = planParts[path]
                            val verifier = verifyPart
                            val requestId = data.optInt("request", -1)
                            val active = nonce
                            val directSelectingMatch = part != null && path == selectingPath &&
                                candidate != null && candidate.host == expected.host && candidate.encodedPath == part.url.encodedPath
                            val alreadyClaimed = candidate != null && (candidate.toString() in claimedUrls ||
                                (candidate.host != expected.host && candidate.encodedPath in claimedCdnPaths))
                            if (candidate != null && LibbyBrowserTransfer.mediaHost(candidate, expected) && part != null && verifier != null &&
                                (path == selectedPath || directSelectingMatch) && !alreadyClaimed) {
                                val partIndex = orderedParts.indexOfFirst { it.url.encodedPath == path }
                                val exactPath = (candidate.host == expected.host && candidate.encodedPath == part.url.encodedPath) ||
                                    LibbyBrowserTransfer.sameObservedPart(candidate, part.url, expected)
                                val expectedBytes = manifestBytes
                                if (candidate.host == expected.host) probesReader++ else probesCdn++
                                scope.launch {
                                    val verified = try { verifier(part.copy(url = candidate, exactPathMatched = exactPath), partIndex, expectedBytes) } catch (_: Exception) { null }
                                    val stillCurrent = nonce == active && (selectedPath == path ||
                                        (selectingPath == path && candidate.host == expected.host && candidate.encodedPath == part.url.encodedPath))
                                    if (stillCurrent) runCatching {
                                        validateParent()
                                        val accepted = verified != null && verified.url.toString() !in claimedUrls &&
                                            (verified.url.host == expected.host || verified.url.encodedPath !in claimedCdnPaths)
                                        if (accepted) {
                                            verifiedParts[path] = verified!!.copy(exactPathMatched = exactPath)
                                            claimedUrls += verified.url.toString()
                                            status?.invoke(verifiedParts.size, orderedParts.size)
                                            if (verified.url.host != expected.host) claimedCdnPaths += verified.url.encodedPath
                                        }
                                        reply.postMessage(JSONObject().put("type", "verified").put("nonce", active).put("request", requestId).put("ok", accepted).toString())
                                    }
                                }
                            } else reply.postMessage(JSONObject().put("type", "verified").put("nonce", active).put("request", requestId).put("ok", false).toString())
                        }
                        "selected" -> {
                            val file = data.optInt("file", -1)
                            if (file in 1..orderedParts.size && data.optInt("focus", -1) == file - 1 && selectingPath == orderedParts[file - 1].url.encodedPath) {
                                selectedPath = selectingPath; selectedOrdinal = file - 1
                                diagnostic("selected")
                                candidates.forEach { candidate ->
                                    if (candidate.toString() !in claimedUrls && (candidate.host == expected.host || candidate.encodedPath !in claimedCdnPaths)) {
                                        reply.postMessage(JSONObject().put("type", "media").put("nonce", nonce).put("path", selectedPath).put("url", candidate.toString()).toString())
                                    }
                                }
                            }
                        }
                        "diagnostic" -> {
                            val code = data.optString("code")
                            if (code in setOf("collect-start", "part-wait", "focus-mismatch", "missing-authorized-media", "cancelled", "arm-timeout", "exception")) lastCode = code
                            diagnostic("reader-status")
                        }
                        "error" -> { lastCode = data.optString("code").takeIf { it in setOf("focus-mismatch", "missing-authorized-media", "cancelled", "arm-timeout", "exception") } ?: "exception"; diagnostic("reader-error"); pending?.completeExceptionally(IOException("The official player could not prepare this loan.")) }
                        "progress" -> data.optInt("file").takeIf { it in 1..parts.size }?.let {
                            selectingPath = orderedParts[it - 1].url.encodedPath; selectedPath = null; candidates.clear(); armedParts++
                            reply.postMessage(JSONObject().put("type", "armed").put("nonce", nonce).put("file", it).toString())

                        }
                    }
                } catch (_: Exception) { pending?.completeExceptionally(IOException("The official player changed while preparing this loan.")) }
            }
            WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, origins)
        }
    }
    private suspend fun evaluate(script: String): String = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        try { validateParent(); view.evaluateJavascript(script) { answer -> if (continuation.isActive) try {
            validateParent(); continuation.resumeWith(Result.success(answer))
        } catch (failure: Exception) { continuation.resumeWith(Result.failure(failure)) } } }
        catch (failure: Exception) { continuation.resumeWith(Result.failure(failure)) }
    }
    suspend fun snapshot(): JSONObject {
        if (!supported) throw IOException("Update Android System WebView to prepare this loan in its official player.")
        cancel()
        diagnosticActive = true; observedReader = 0; observedCdn = 0; probesReader = 0; probesCdn = 0; armedParts = 0; selectedOrdinal = -1; lastCode = "none"
        validateParent()
        val result = evaluate("JSON.stringify(Array.from(document.querySelectorAll('iframe')).filter(f=>{const r=f.getBoundingClientRect(),s=getComputedStyle(f);return r.width>0&&r.height>0&&r.bottom>0&&r.right>0&&r.top<innerHeight&&r.left<innerWidth&&s.display!=='none'&&s.visibility!=='hidden'}).map(f=>new URL(f.src,location.href).origin))")
        val raw = JSONTokener(result).nextValue() as? String ?: throw IOException("Open this loan using Listen in Libby first.")
        val values = JSONArray(raw)
        val origins = (0 until values.length()).mapNotNull { values.optString(it).toHttpUrlOrNull() }.filter(LibbyBrowserTransfer::playerHost).distinctBy { it.host }
        expectedOrigin = origins.singleOrNull() ?: throw IOException("Open this loan using Listen in Libby first.")
        nonce = UUID.randomUUID().toString()
        val waiting = CompletableDeferred<JSONObject>(); pending = waiting
        val target = JSONObject.quote(expectedOrigin!!.newBuilder().encodedPath("/").query(null).build().toString().removeSuffix("/"))
        val command = JSONObject().put("type", "kvekk-reader-start").put("nonce", nonce).toString()
        evaluate("Array.from(document.querySelectorAll('iframe')).forEach(f=>{try{if(new URL(f.src,location.href).origin===$target)f.contentWindow.postMessage($command,$target)}catch(e){}});true")
        return withTimeout(15_000) { waiting.await() }.also { pending = null }
    }
    suspend fun collect(snapshot: JSONObject, loan: LibbyLoan, verify: suspend (LibbyPart, Int, List<Long>) -> LibbyPart?, progress: (Int, Int) -> Unit): Pair<HttpUrl, LibbyAudioPlan> {
        validateParent()
        val origin = snapshot.getString("sourceOrigin").toHttpUrlOrNull() ?: throw IOException("The reader origin changed.")
        val document = snapshot.getJSONObject("snapshot")
        if (app.mybooks.BuildConfig.DEBUG) android.util.Log.d("LibbyBrowserProof", "phase=metadata editionMatch=${normalizeLibbyReserveId(document.optString("reserveId")) == normalizeLibbyReserveId(loan.reserveId)} titleMatch=${document.optString("title").trim().equals(loan.title.trim(), true)}")
        val (web, plan) = LibbyBrowserTransfer.parse(document, loan, origin)
        parts = plan.parts.map { it.url.encodedPath }.toSet(); orderedParts = plan.parts; manifestBytes = plan.parts.map { it.bytes }
        verifiedParts.clear(); claimedUrls.clear(); claimedCdnPaths.clear(); candidates.clear(); selectedPath = null; selectingPath = null
        planParts = plan.parts.associateBy { it.url.encodedPath }; verifyPart = verify; status = progress
        progress(0, plan.parts.size)
        val command = JSONObject().put("type", "collect").put("nonce", nonce).put("parts", JSONArray().apply {
            plan.parts.forEach { put(JSONObject().put("path", it.url.encodedPath).put("url", it.url.toString())) }
        })
        val waiting = CompletableDeferred<JSONObject>(); pending = waiting
        peer?.postMessage(command.toString()) ?: throw IOException("The official reader is no longer available.")
        try {
            val timeoutMs = maxOf(180_000L, plan.parts.size * 20_000L).coerceAtMost(900_000L)
            val result = withTimeout(timeoutMs) { waiting.await() }
            validateParent()
            val urls = result.getJSONArray("urls").let { array -> (0 until array.length()).map { array.getString(it).toHttpUrlOrNull() ?: throw IOException("Invalid audio reference.") } }
            check(urls.size == plan.parts.size)
            check(urls.distinct().size == urls.size) { "The reader repeated an audio part." }
            val resolved = plan.copy(parts = plan.parts.mapIndexed { index, part ->
                val actual = urls[index]
                val verified = verifiedParts[part.url.encodedPath]
                check(verified != null && verified.url == actual && verified.browserVerified && LibbyBrowserTransfer.mediaHost(actual, web)) { "The reader changed its verified audio files." }
                verified.copy(browserSpineIndex = index, browserManifestDurationsMs = plan.parts.map { it.durationMs })
            })
            return web to resolved
        } finally { pending = null; status = null; verifyPart = null; planParts = emptyMap(); manifestBytes = emptyList() }
    }
    fun observe(url: HttpUrl) {
        val origin = expectedOrigin ?: return
        val active = nonce ?: return
        if (!LibbyBrowserTransfer.mediaHost(url, origin)) return
        view.post { runCatching {
            validateParent()
            if (nonce != active || selectingPath == null) return@runCatching
            if (url.toString() in claimedUrls) return@runCatching
            if (url.host != origin.host && url.encodedPath in claimedCdnPaths) return@runCatching
            if (url.host == origin.host) observedReader++ else observedCdn++
            if (url.host == origin.host && url.encodedPath != selectingPath) return@runCatching
            if (candidates.size < 32 && url !in candidates) candidates += url
            selectedPath?.let { path -> peer?.postMessage(JSONObject().put("type", "media").put("nonce", active).put("path", path).put("url", url.toString()).toString()) }
        } }
    }
    fun cancel() {
        diagnostic("summary"); diagnosticActive = false
        nonce?.let { runCatching { peer?.postMessage(JSONObject().put("type", "cancel").put("nonce", it).toString()) } }
        pending?.cancel(); pending = null; peer = null; nonce = null; expectedOrigin = null; parts = emptySet(); planParts = emptyMap(); orderedParts = emptyList(); manifestBytes = emptyList(); verifiedParts.clear(); claimedUrls.clear(); claimedCdnPaths.clear(); selectedPath = null; selectingPath = null; candidates.clear(); verifyPart = null; status = null
    }
    companion object {
        private val SCRIPT = """(()=>{
          if(!window.KvekkReader)return;
          let nonce=null,stopped=false,found=new Map(),requests=new Map(),sequence=0,arms=new Map(),checked=new Map(),usedUrls=new Set(),failureCode="exception";
          const send=(type,data={})=>KvekkReader.postMessage(JSON.stringify({type,nonce,...data}));
          const allowed=u=>u.protocol==='https:'&&(u.host===location.host||u.host==='audioclips.cdn.overdrive.com'||u.host.endsWith('.cdn.overdrive.com'));
          const same=(u,p)=>{try{return u.host===location.host?u.pathname===p.path:decodeURIComponent(u.pathname.split('/').pop())===decodeURIComponent(new URL(p.url).pathname.split('/').pop())}catch(_){return false}};
          const rank=(u,p)=>{if(u.host===location.host&&u.pathname===p.path&&u.search)return 0;if(u.host!==location.host&&same(u,p))return 1;if(u.host===location.host&&u.pathname===p.path)return 2;return 3};
          const record=(path,href)=>{if(!path||!href||usedUrls.has(href))return;let u;try{u=new URL(href)}catch(_){return}if(!allowed(u))return;if(u.host===location.host&&u.pathname!==path)return;let list=found.get(path);if(!list){list=[];found.set(path,list)}const idx=list.indexOf(u.href);if(idx>=0)list.splice(idx,1);list.push(u.href);if(list.length>48)list.shift()};
          const snapshot=()=>{const m=window.BIF?.map;if(!m||!Array.isArray(m.spine))return null;return {page:location.href,reserveId:String(m['-odread-crid']||''),title:m.title?.main||'',book:{spine:m.spine.map(x=>({path:x.path,'-odread-original-path':x['-odread-original-path'],'audio-duration':x['audio-duration'],'-odread-spine-position':x['-odread-spine-position'],'-odread-file-bytes':x['-odread-file-bytes']})),nav:m.nav||{},'-odread-cmpt-params':m['-odread-cmpt-params']||[]}}};
          window.addEventListener('message',async e=>{try{if(!['https://libbyapp.com','https://share.libbyapp.com',location.origin].includes(e.origin)||e.data?.type!=='kvekk-reader-start'||typeof e.data.nonce!=='string')return;nonce=e.data.nonce;stopped=false;const active=nonce;for(let i=0;i<100&&!stopped&&active===nonce;i++){const s=snapshot();if(s){send('snapshot',{snapshot:s});return}await new Promise(r=>setTimeout(r,100))}}catch(e){send('error')}});
          KvekkReader.onmessage=async e=>{try{
            const m=JSON.parse(e.data);if(m.nonce!==nonce)return;
            if(m.type==='cancel'){stopped=true;for(const done of requests.values())done(false);requests.clear();for(const a of arms.values())a.reject(Error());arms.clear();return}
            if(m.type==='armed'){const a=arms.get(m.file);if(a){arms.delete(m.file);a.resolve()}return}
            if(m.type==='verified'){const done=requests.get(m.request);if(done){requests.delete(m.request);done(m.ok===true)}return}
            if(m.type==='media'){record(m.path,m.url);return}
            if(m.type!=='collect'||!Array.isArray(m.parts))return;
            found.clear();checked.clear();usedUrls.clear();failureCode='exception';
            const canTry=(url,path)=>{const c=checked.get(path+'|'+url);if(!c)return true;if(c.ok)return true;return c.tries<3&&performance.now()-c.at>=1500};
            const verify=async(url,path)=>{const key=path+'|'+url,prev=checked.get(key);if(prev?.ok)return true;const ok=await new Promise(resolve=>{const id=++sequence;requests.set(id,resolve);send('candidate',{request:id,url,path});setTimeout(()=>{if(requests.has(id)){requests.delete(id);resolve(false)}},12000)});checked.set(key,{ok,at:performance.now(),tries:(prev?.tries||0)+1});return ok};
            const arm=(file,step)=>new Promise((resolve,reject)=>{arms.set(file,{resolve,reject});send('progress',{file,step});setTimeout(()=>{if(arms.has(file)){arms.delete(file);failureCode='arm-timeout';reject(Error())}},5000)});
            const original=BIF.objects.spool.focus.floc,media=Array.from(document.querySelectorAll('audio,video')).map(a=>({a,muted:a.muted,paused:a.paused}));
            let since=performance.now(),currentPath=null,directReaderWorks=false;
            const refresh=()=>{if(!currentPath)return;for(const e of performance.getEntriesByType('resource')){try{if(e.startTime<since)continue;const u=new URL(e.name);if(allowed(u)&&(u.host!==location.host||u.pathname===currentPath))record(currentPath,u.href)}catch(_){}}};
            const prioritized=p=>{const seen=new Set(),pool=[];const list=found.get(p.path)||[];for(let k=list.length-1;k>=0;k--){const h=list[k];if(!usedUrls.has(h)&&!seen.has(h)){seen.add(h);pool.push(h)}}if(p.url&&!usedUrls.has(p.url)&&!seen.has(p.url)){seen.add(p.url);pool.push(p.url)}return pool.map((href,idx)=>({href,idx,r:rank(new URL(href),p)})).sort((a,b)=>(a.r-b.r)||(a.idx-b.idx)).map(x=>x.href)};
            try{media.forEach(x=>{x.a.muted=true;x.a.pause()});const urls=new Array(m.parts.length),start=m.parts.length>1?(Math.floor(Number(original))+1)%m.parts.length:0;send('diagnostic',{code:'collect-start'});
              for(let step=0;step<m.parts.length;step++){const i=(start+step)%m.parts.length;if(stopped){failureCode='cancelled';throw Error()}const p=m.parts[i];await arm(i+1,step+1);currentPath=p.path;since=performance.now();found.delete(p.path);
                if(step>0&&directReaderWorks&&!usedUrls.has(p.url)){if(await verify(p.url,p.path)){urls[i]=p.url;usedUrls.add(p.url);continue}directReaderWorks=false}
                BIF.objects.compass.at({floc:i+0.1}).seek();
                for(let n=0;n<80&&Math.floor(Number(BIF.objects.spool.focus.floc))!==i&&!stopped;n++){if(n===25||n===50){try{BIF.objects.compass.at({floc:i+0.1}).seek()}catch(_){}}await new Promise(r=>setTimeout(r,100))}
                const focus=Math.floor(Number(BIF.objects.spool.focus.floc));if(focus!==i){failureCode='focus-mismatch';throw Error()}send('selected',{file:i+1,focus});
                let chosen=null,ok=false;const waitStart=performance.now();
                for(let n=0;n<100&&!ok&&!stopped&&performance.now()-waitStart<18000;n++){refresh();const list=prioritized(p).filter(h=>canTry(h,p.path));for(const h of list){if(stopped)break;if(await verify(h,p.path)){chosen=h;ok=true;break}}if(!ok&&!stopped)await new Promise(r=>setTimeout(r,100))}
                if(stopped||!ok||!chosen){failureCode=stopped?'cancelled':'missing-authorized-media';send('diagnostic',{code:failureCode});throw Error()}
                urls[i]=chosen;usedUrls.add(chosen);if(step===0&&chosen===p.url)directReaderWorks=true
              }send('complete',{urls});
            }finally{try{BIF.objects.compass.at({floc:original}).seek()}catch(e){}media.forEach(x=>{x.a.muted=x.muted;if(x.paused)x.a.pause();else x.a.play().catch(()=>{})})}
          }catch(e){send('error',{code:failureCode})}};
        })()"""
    }
}
