package app.mybooks.sources.libby

import android.webkit.WebView
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The official page owns its browser identity. Only its short-lived setup code crosses to native. */
internal class LibbyWebRecovery(private val view: WebView, private val trustedPage: () -> Boolean) {
    private suspend fun evaluate(script: String): JSONObject = suspendCancellableCoroutine { continuation ->
        try {
            check(trustedPage()) { "The official Libby page changed." }
            view.evaluateJavascript("JSON.stringify((()=>{$script})())") { raw ->
                if (continuation.isActive) try {
                    check(trustedPage()) { "The official Libby page changed." }
                    continuation.resume(JSONObject(JSONTokener(raw).nextValue() as String))
                } catch (failure: Exception) { continuation.resumeWithException(failure) }
            }
        } catch (failure: Exception) { continuation.resumeWithException(failure) }
    }

    suspend fun open(loan: LibbyLoan, authorize: suspend (String) -> Unit, status: (LibbyRecoveryStatus) -> Unit) {
        val key = JSONObject.quote("__kvekkRecovery_" + UUID.randomUUID().toString().replace("-", ""))
        val card = JSONObject.quote(loan.cardId)
        val title = JSONObject.quote(loan.id)
        val library = JSONObject.quote(requireNotNull(loan.libraryKey))
        val website = loan.websiteId?.let(JSONObject::quote)
        val lookup = "APP.patron.loans.find({'title.titleId':$title,'card.cardId':$card})"
        val exact = "l&&l.card.cardId===$card&&l.title.titleId===$title&&(l.card.advantageKey||l.library?.baseKey||l.library?.preferredKey)===$library" +
            (website?.let { "&&l.library&&String(l.library.websiteId)===$it" } ?: "")
        var syncedExisting = false
        var started = false
        var delegated = false
        var login = false
        suspend fun requestCloneCode() {
            started = true
            evaluate("""
                const s=window[$key]={state:'requesting'};
                const active=()=>window[$key]===s&&!s.cancelled;
                APP.sentry.get('chip/clone/code',{role:'pointer'},r=>{if(active()){s.state='code';s.code=r.code}},()=>{if(active())s.state='login'});
                return {state:'requesting'};
            """.trimIndent())
        }
        try {
            withTimeout(180_000) {
                while (true) {
                    check(trustedPage()) { "The official Libby page changed." }
                    val result = evaluate("""
                        if(!window.APP?.patron?.loans||!APP.sentry||!APP.nav||!APP.router?.route)return {state:'loading'};
                        let l=$lookup;
                        // Exact official open/loan/card/title route used by fulfiller.open(useExactLoan).
                        // Wait for router initialization; startup can replace the first requested route.
                        if($exact){
                          const expectedRoute='open/loan/'+$card+'/'+$title;
                          const route=(APP.router.route.path||'').replace(/^\/+/,'');
                          const onRoute=route===expectedRoute||route.startsWith(expectedRoute+'/');
                          if(!window[$key]?.opened){
                            window[$key]={opened:true,openedAt:Date.now(),openAttempts:1};
                            APP.nav.go(expectedRoute);return {state:'opening'};
                          }
                          const attempt=window[$key];
                          if(!onRoute&&Date.now()-attempt.openedAt>=8000&&attempt.openAttempts<4){
                            attempt.openAttempts++;attempt.openedAt=Date.now();APP.nav.go(expectedRoute);return {state:'opening'};
                          }
                          const frames=Array.from(document.querySelectorAll('iframe')).filter(f=>{
                            const r=f.getBoundingClientRect(),style=getComputedStyle(f);
                            if(!(r.width>0&&r.height>0&&r.bottom>0&&r.right>0&&r.top<innerHeight&&r.left<innerWidth&&style.display!=='none'&&style.visibility!=='hidden'))return false;
                            try{const u=new URL(f.src,location.href);return u.protocol==='https:'&&!u.username&&!u.password&&(!u.port||u.port==='443')&&(u.hostname.endsWith('.listen.libbyapp.com')||u.hostname.endsWith('.listen.overdrive.com')||u.hostname.endsWith('.listen.libbyshelf.com'));}catch(_){return false;}
                          });
                          return {state:onRoute&&frames.length===1?'ready':'opening',cardId:l.card.cardId,titleId:l.title.titleId,libraryKey:(l.card.advantageKey||l.library?.baseKey||l.library?.preferredKey||''),websiteId:String(l.library?.websiteId||'')};
                        }
                        if(!window[$key]&&APP.patron.cards?.all?.length)return {state:'needs-sync'};
                        return {state:window[$key]?.state||'absent',code:window[$key]?.code||''};
                    """.trimIndent())
                    when (result.optString("state")) {
                        "ready" -> {
                            check(matchesLibbyBrowserLoan(result, loan)) { "The browser loan changed." }
                            return@withTimeout
                        }
                        "needs-sync" -> when {
                            !syncedExisting -> {
                                syncedExisting = true
                                status(LibbyRecoveryStatus.Preparing("Syncing your Libby library…"))
                                evaluate("""
                                    const s=window[$key]={state:'syncing'};
                                    const active=()=>window[$key]===s&&!s.cancelled;
                                    if(APP.patron?.sync?.commence){
                                      setTimeout(()=>{if(active()&&s.state==='syncing')s.state='refreshed'},15000);
                                      APP.patron.sync.commence({freshness:0,syncTags:'coordinate',syncJourneys:false,onSuccess:()=>{if(active())s.state='refreshed'},onFailure:()=>{if(active())s.state='refreshed'}});
                                    }else{s.state='refreshed';}
                                    return {state:s.state};
                                """.trimIndent())
                            }
                            !started -> requestCloneCode()
                        }
                        "absent", "refreshed" -> if (!started) requestCloneCode()
                        "code" -> if (!delegated) {
                            delegated = true
                            val code = result.optString("code")
                            if (!code.matches(Regex("[0-9]{8}"))) throw IOException("Libby did not provide a setup code.")
                            try {
                                check(trustedPage()) { "The official Libby page changed." }
                                authorize(code)
                                evaluate("""
                                    const code=window[$key].code;window[$key]={state:'polling',code};
                                    return {state:'polling'};
                                """.trimIndent())
                            } catch (_: IOException) {
                                evaluate("window[$key]={state:'login'};return {state:'login'};")
                            }
                        }
                        "polling" -> evaluate("""
                            const s=window[$key];s.state='checking';
                            const active=()=>window[$key]===s&&!s.cancelled;
                            APP.sentry.get('chip/clone/code',{role:'pointer',code:s.code},r=>{
                              if(!active())return;
                              if(r.result!=='fulfilled'){s.state=r.code===s.code?'polling':'login';return;}
                              delete s.code;s.state='cloning';
                              APP.sentry.post('chip/clone',{blessing:r.blessing},()=>{
                                if(!active())return;
                                APP.sentry.forgetIdentity();
                                APP.patron.sync.commence({freshness:0,syncTags:'coordinate',syncJourneys:false,onSuccess:()=>{if(active())s.state='synced'},onFailure:()=>{if(active())s.state='login'}});
                              },()=>{if(active())s.state='login'});
                            },()=>{if(active())s.state='login'});
                            return {state:'checking'};
                        """.trimIndent())
                        "login", "synced" -> if (!login) {
                            login = true
                            status(LibbyRecoveryStatus.SignIn("Sign in to Libby with the card for this loan. Kvekk will continue automatically."))
                            evaluate("window[$key]={state:'login'};APP.nav.go('interview/authenticate/recover');return {state:'login'};")
                        }
                        "opening" -> status(LibbyRecoveryStatus.Preparing("Preparing this loan’s audio…"))
                    }
                    delay(750)
                }
            }
        } finally {
            // Delete only this attempt. Late callbacks retain their old object and fail active().
            withContext(NonCancellable) {
                withTimeoutOrNull(1_000) {
                    runCatching { evaluate("const s=window[$key];if(s){s.cancelled=true;delete s.code;}delete window[$key];return {state:'closed'};") }
                }
            }
        }
    }
}

/** Nonsecret browser scope is checked independently of its page routing. Edition is verified by the reader. */
internal fun matchesLibbyBrowserLoan(proof: JSONObject, loan: LibbyLoan): Boolean =
    proof.optString("cardId") == loan.cardId && proof.optString("titleId") == loan.id &&
        loan.libraryKey != null && proof.optString("libraryKey") == loan.libraryKey &&
        (loan.websiteId == null || proof.optString("websiteId") == loan.websiteId)

/** Only the explicit official sign-in state permits interaction with the provider page. */
internal sealed interface LibbyRecoveryStatus {
    val message: String
    data class Preparing(override val message: String, val completedParts: Int? = null, val totalParts: Int? = null) : LibbyRecoveryStatus
    data class Failure(override val message: String) : LibbyRecoveryStatus
    data class SignIn(override val message: String) : LibbyRecoveryStatus
}
