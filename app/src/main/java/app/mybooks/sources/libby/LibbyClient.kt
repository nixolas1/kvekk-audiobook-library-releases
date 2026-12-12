package app.mybooks.sources.libby

import android.content.Context
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Identifiers are scoped to a card: the same title may be borrowed on two cards. */
data class LibbyLoan(
    val id: String,
    val cardId: String,
    val title: String,
    val author: String,
    val cover: String?,
    val libraryKey: String? = null,
    val websiteId: String? = null,
    val dueAtEpochMs: Long? = null,
    val libraryName: String? = null,
    val reserveId: String? = null,
    val cardName: String? = null,
    val accountId: String? = null,
    val libraryKeys: Set<String> = emptySet(),
)
data class LibbyCard(
    val cardId: String,
    val cardName: String,
    val libraryKey: String?,
    val libraryName: String?,
    val websiteId: String?,
    val accountId: String = DEFAULT_ACCOUNT_ID,
    val loanCount: Int = 0,
    val loanLimit: Int? = null,
    val holdCount: Int = 0,
    val holdLimit: Int? = null,
    val isExpired: Boolean = false,
    val isSuspended: Boolean = false,
    val isVisiting: Boolean = false,
    val libraryKeys: Set<String> = emptySet(),
) {
    val displayName: String get() = cardName.ifBlank { "Card …${cardId.takeLast(4)}" }
    companion object {
        const val DEFAULT_ACCOUNT_ID = "default"
    }
}
data class LibbyAccountSummary(val accountId: String, val cards: List<LibbyCard>)
data class LibbySyncSnapshot(
    val cards: List<LibbyCard>,
    val loans: List<LibbyLoan>,
    val accounts: List<LibbyAccountSummary> = emptyList(),
    val failedAccountIds: Set<String> = emptySet(),
    val holds: List<LibbyHold> = emptyList(),
)
/** A title on hold at one card; the position is Libby's wait-list number when it reports one. */
data class LibbyHold(val cardId: String, val titleId: String, val title: String, val holdListPosition: Int? = null, val libraryKey: String? = null, val cardName: String? = null, val libraryKeys: Set<String> = emptySet())
data class LibbyLoanMetadata(val dueAtEpochMs: Long?, val libraryName: String?, val libraryKey: String? = null, val websiteId: String? = null)
data class LibbyChapter(val title: String, val startMs: Long)
data class LibbyAudio(val parts: List<File>, val chapters: List<LibbyChapter>, val durationsMs: List<Long> = emptyList())
/** Only this allowlisted message may be carried from the provider into a durable transfer error. */
internal class LibbyHttpFailure(val status: Int, val result: String?, message: String) : IOException(message)
private class NonRetryableAudioFailure(message: String) : IOException(message)
/** A circulation request was refused or could not be confirmed; only the sanitized status and reason code survive. */
class LibbyLendingRejection(val action: LibbyLendingAction, val status: Int?, val result: String?, cause: Throwable?) :
    IOException("Libby rejected the ${action.name.lowercase()} request" + (status?.let { " ($it" + (result?.let { r -> " $r" } ?: "") + ")" } ?: "") + ".", cause)
private data class DownloadedPartResult(val file: File, val bytes: Long, val sha256Hex: String, val part: LibbyPart)
class LibbyDownloadFailure(val stage: String, cause: Throwable, val incompletePart: Int? = null, val partCount: Int? = null) : IOException("Libby could not complete $stage. Open the loan in Libby, then try again.", cause) {
    val authorizationDenied: Boolean = stage == "loan authorization" && (cause as? LibbyHttpFailure)?.status in listOf(401, 403)
}

/** A setup code this device displays; the listener enters it on a device where Libby is already signed in. */
data class LibbyPairingCode(val code: String, val expiresAtEpochMs: Long)

/**
 * Two characters the official client derives from its identity and sends as Accept-Language on each /chip request,
 * the only request that carries them. Without them Libby keeps the chip on probation and refuses to clone onto it.
 */
internal fun libbyChipProof(identity: String?, chip: String?): String {
    val source = identity?.takeIf(String::isNotBlank) ?: chip?.takeIf(String::isNotBlank)?.let { "xxxxxx$it" } ?: "cudlkahllcnsjxhbmddl"
    return source.filter { it in 'a'..'z' }.reversed().drop("chip".length).take(2)
}

/** Native, account-scoped Libby transport. Pairing codes are never persisted. */
class LibbyClient internal constructor(
    private val secrets: SecretStore,
    private val http: OkHttpClient,
    private val api: HttpUrl,
    private val gateway: HttpUrl,
    private val appUrl: HttpUrl,
    private val context: Context? = null,
    private val catalogApi: HttpUrl = "https://thunder.api.overdrive.com/v2/".toHttpUrl(),
    private val probeDurationMs: (suspend (File) -> Long)? = null,
    private val pairingPollMs: Long = SETUP_CODE_POLL_MS,
) {
    constructor(context: Context) : this(AndroidSecretStore(context), transport(),
        "https://sentry.libbyapp.com/".toHttpUrl(),
        "https://sentry.libbyapp.com/".toHttpUrl(), "https://libbyapp.com/".toHttpUrl(), context.applicationContext)

    private data class StoredAccount(val id: String, val identity: String, val chip: String)

    // Keep the upgrade notice across restarts without retaining credentials issued by the old flow.
    var needsReconnect: Boolean = migratePreviousConnection()
        private set

    private fun migratePreviousConnection(): Boolean {
        val previous = secrets.read(OLD_SECRET)?.takeIf(String::isNotBlank) ?: return false
        if (!secrets.read(SECRET).isNullOrBlank()) {
            if (previous == RECONNECT_NOTICE) secrets.delete(OLD_SECRET)
            return false
        }
        if (previous != RECONNECT_NOTICE) secrets.write(OLD_SECRET, RECONNECT_NOTICE)
        return true
    }

    private val mutation = Mutex()
    val connected: Boolean get() = readAccounts().isNotEmpty()
    fun connectedAccountCount(): Int = readAccounts().size

    private val loanMetadataPreferences = context?.getSharedPreferences("libby.loan-metadata", Context.MODE_PRIVATE)
    private val diagnosticsPreferences = context?.getSharedPreferences("libby.diagnostics", Context.MODE_PRIVATE)
    private val _lendingDiagnostic = MutableStateFlow(loadLendingDiagnostic())
    /** The most recent refused circulation request: status and reason code only, never a title, card or identity. */
    internal val lendingDiagnostic: StateFlow<app.mybooks.support.LibbyLendingDiagnostic?> get() = _lendingDiagnostic
    private fun loadLendingDiagnostic(): app.mybooks.support.LibbyLendingDiagnostic? = diagnosticsPreferences?.getString("lending", null)?.let { stored ->
        runCatching {
            val obj = JSONObject(stored)
            app.mybooks.support.LibbyLendingDiagnostic(obj.optString("action").takeIf { it == "hold" || it == "borrow" } ?: return@let null,
                obj.optInt("status").takeIf { it in 100..599 }, obj.optString("result").takeIf { it.matches(Regex("[A-Za-z0-9_]{1,64}")) })
        }.getOrNull()
    }
    private fun recordLendingDiagnostic(action: LibbyLendingAction, status: Int?, result: String?) {
        val diagnostic = app.mybooks.support.LibbyLendingDiagnostic(if (action == LibbyLendingAction.BORROW) "borrow" else "hold", status, result)
        _lendingDiagnostic.value = diagnostic
        diagnosticsPreferences?.edit()?.putString("lending", JSONObject().put("action", diagnostic.action)
            .put("status", diagnostic.status ?: 0).put("result", diagnostic.result ?: "").toString())?.apply()
        // Reason codes are the only provider text kept, so this line is safe in release builds too.
        if (context != null) android.util.Log.w("LibbyLending", "${diagnostic.action} rejected status=${status ?: "none"} result=${result ?: "unclassified"}")
    }
    private var cachedLoans: List<LibbyLoan> = emptyList()
    private var hasSyncedInMemory = false
    private var cachedCards: List<LibbyCard> = loadCachedCards()
    private val _cards = MutableStateFlow(cachedCards)
    val cards: StateFlow<List<LibbyCard>> get() = _cards
    private val mutableLoanMetadataRevision = MutableStateFlow(0L)
    val loanMetadataRevision: StateFlow<Long> = mutableLoanMetadataRevision
    fun loanMetadata(cardId: String, titleId: String): LibbyLoanMetadata? {
        val accounts = readAccounts()
        if (accounts.isEmpty()) return null
        val memory = cachedLoans.firstOrNull { it.cardId == cardId && it.id == titleId }
        if (memory != null) return LibbyLoanMetadata(memory.dueAtEpochMs, memory.libraryName, memory.libraryKey, memory.websiteId)
        val stored = loanMetadataPreferences?.getString("loans", null) ?: return null
        return runCatching {
            val root = JSONObject(stored)
            if (root.optString("account") != accountFingerprint(accounts)) return null
            val entries = root.getJSONArray("loans")
            (0 until entries.length()).map { entries.getJSONObject(it) }
                .firstOrNull { it.optString("card") == cardId && it.optString("title") == titleId }
                ?.let { LibbyLoanMetadata(it.optLong("due").takeIf { value -> value > 0 }, it.optString("library").takeIf(String::isNotBlank), it.optString("libraryKey").takeIf(String::isNotBlank), it.optString("websiteId").takeIf(String::isNotBlank)) }
        }.getOrNull()
    }
    private fun accountFingerprint(accounts: List<StoredAccount> = readAccounts()): String {
        val material = accounts.sortedBy { it.id }.joinToString("|") { "${it.id}:${it.identity}" }
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
    private fun loadCachedCards(): List<LibbyCard> {
        val accounts = readAccounts()
        if (accounts.isEmpty()) return emptyList()
        val stored = loanMetadataPreferences?.getString("cards", null) ?: return emptyList()
        return runCatching {
            val root = JSONObject(stored)
            if (root.optString("account") != accountFingerprint(accounts)) return emptyList()
            val entries = root.optJSONArray("cards") ?: return emptyList()
            (0 until entries.length()).mapNotNull { index ->
                val obj = entries.optJSONObject(index) ?: return@mapNotNull null
                val cardId = obj.optString("cardId").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
                LibbyCard(
                    cardId = cardId,
                    cardName = obj.optString("cardName").takeIf { it != "null" }.orEmpty(),
                    libraryKey = obj.optString("libraryKey").takeIf { it.isNotBlank() && it != "null" },
                    libraryName = obj.optString("libraryName").takeIf { it.isNotBlank() && it != "null" },
                    websiteId = obj.optString("websiteId").takeIf { it.isNotBlank() && it != "null" },
                    accountId = obj.optString("accountId").takeIf { it.isNotBlank() && it != "null" } ?: LibbyCard.DEFAULT_ACCOUNT_ID,
                    loanCount = obj.optInt("loanCount", 0),
                    loanLimit = if (obj.has("loanLimit") && !obj.isNull("loanLimit")) obj.optInt("loanLimit") else null,
                    holdCount = obj.optInt("holdCount", 0),
                    holdLimit = if (obj.has("holdLimit") && !obj.isNull("holdLimit")) obj.optInt("holdLimit") else null,
                    isExpired = obj.optBoolean("isExpired", false),
                    isSuspended = obj.optBoolean("isSuspended", false),
                    isVisiting = obj.optBoolean("isVisiting", false),
                )
            }
        }.getOrDefault(emptyList())
    }
    private fun cacheSyncMetadata(cards: List<LibbyCard>, loans: List<LibbyLoan>, accounts: List<StoredAccount> = readAccounts()) {
        cachedCards = cards
        _cards.value = cards
        cachedLoans = loans
        mutableLoanMetadataRevision.value += 1
        val fingerprint = accountFingerprint(accounts)
        val loanEntries = JSONArray()
        loans.forEach { loan ->
            loanEntries.put(
                JSONObject().put("card", loan.cardId).put("title", loan.id)
                    .put("due", loan.dueAtEpochMs).put("library", loan.libraryName)
                    .put("libraryKey", loan.libraryKey).put("websiteId", loan.websiteId)
                    .put("cardName", loan.cardName).put("accountId", loan.accountId)
            )
        }
        val cardEntries = JSONArray()
        cards.forEach { card ->
            cardEntries.put(
                JSONObject().put("cardId", card.cardId).put("cardName", card.cardName)
                    .put("libraryKey", card.libraryKey).put("libraryName", card.libraryName)
                    .put("websiteId", card.websiteId).put("accountId", card.accountId)
                    .put("loanCount", card.loanCount).put("loanLimit", card.loanLimit)
                    .put("holdCount", card.holdCount).put("holdLimit", card.holdLimit)
                    .put("isExpired", card.isExpired).put("isSuspended", card.isSuspended)
                    .put("isVisiting", card.isVisiting)
            )
        }
        loanMetadataPreferences?.edit()
            ?.putString("loans", JSONObject().put("account", fingerprint).put("loans", loanEntries).toString())
            ?.putString("cards", JSONObject().put("account", fingerprint).put("cards", cardEntries).toString())
            ?.apply()
    }

    private fun pairingDiagnostic(message: String) {
        if (context != null && app.mybooks.BuildConfig.DEBUG) android.util.Log.d("LibbyPairing", message)
    }

    /**
     * Links the listener's Libby account the way the official shell does: this device displays a setup code, the
     * listener enters it in Libby's Copy To Another Device screen, and the approving device is then cloned here.
     */
    suspend fun connectWithLibbyApp(onCode: suspend (LibbyPairingCode) -> Unit) = withContext(Dispatchers.IO) {
        val version = clientVersion()
        val created = acquireChip(version, null, null)
        val chip = created.getString("chip").takeIf(String::isNotBlank) ?: throw IOException("Libby did not confirm this device.")
        val identity = acquireChip(version, created.getString("identity"), chip).getString("identity")
        val blessing = awaitSetupCodeApproval(identity, onCode)
        mutation.withLock {
            val payload = JSONObject().put("blessing", blessing).toString().toByteArray(Charsets.UTF_8)
            val cloned = json(auth(api.resolve("chip/clone")!!, identity).post(jsonBody(payload)).build(), once())
            check(cloned.optString("result") == "cloned") { "Libby did not link this device." }
            val account = StoredAccount(id = chip, identity = acquireChip(version, identity, chip).getString("identity"), chip = chip)
            val state = json(auth(api.resolve("chip/sync")!!, account.identity).build())
            if (state.getJSONArray("cards").length() == 0) throw IOException("No library card was shared. Enter the code on a device where Libby is signed in.")
            adoptAccount(account, LibbyProtocol.cards(state, account.id), LibbyProtocol.loans(state, account.id))
        }
    }

    /** A fresh shell chip. Each call proves the caller's identity; Libby never replaces a known chip. */
    private fun acquireChip(version: String, identity: String?, chip: String?): JSONObject {
        val url = chipUrl(version).apply { chip?.let { addQueryParameter("v", it.substringBefore('-')) } }.build()
        val request = (if (identity == null) Request.Builder().url(url) else auth(url, identity))
            .header("Accept-Language", libbyChipProof(identity, chip)).post(ByteArray(0).toRequestBody()).build()
        val response = json(request)
        if (chip != null) check(response.getString("chip") == chip) { "Libby returned a different device." }
        return response
    }

    /** The signed-in device approves the displayed code on its own screen; polling only reads and replaces an expired code. */
    private suspend fun awaitSetupCodeApproval(identity: String, onCode: suspend (LibbyPairingCode) -> Unit): String {
        fun approval(code: String?) = auth(api.resolve("chip/clone/code")!!.newBuilder().addQueryParameter("role", "pointer")
            .apply { code?.let { addQueryParameter("code", it) } }.build(), identity).build()
        fun approvalBlessing(response: JSONObject): String? {
            if (response.optString("result") != "fulfilled") return null
            val blessing = response.getString("blessing")
            if (blessing == "failure") throw IOException("Libby did not approve this code. Try again with a new code.")
            return blessing
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val generated = json(approval(null))
            var code = generated.getString("code")
            var deadline = code.expiry(generated)
            onCode(LibbyPairingCode(code, deadline))
            while (System.currentTimeMillis() < deadline) {
                delay(pairingPollMs)
                currentCoroutineContext().ensureActive()
                // A connectivity blip must not abandon the pairing; the displayed code is valid until its deadline.
                var unusable = false
                val poll = try {
                    json(approval(code))
                } catch (e: LibbyHttpFailure) {
                    pairingDiagnostic("poll failed status=${e.status} result=${e.result ?: "unclassified"}")
                    if (e.status == 408 || e.status == 429 || e.status in 500..599) null else { unusable = true; null }
                } catch (e: IOException) {
                    pairingDiagnostic("poll network failure type=${e.javaClass.simpleName}")
                    null
                } catch (e: JSONException) {
                    pairingDiagnostic("poll response invalid type=${e.javaClass.simpleName}")
                    null
                }
                if (unusable) break
                if (poll == null) continue
                pairingDiagnostic("poll result=${poll.optString("result")} blessingPresent=${poll.has("blessing")}")
                approvalBlessing(poll)?.let { return it }
                val renewed = poll.optString("code").takeIf { it.isNotBlank() && it != code } ?: continue
                code = renewed; deadline = code.expiry(poll)
                onCode(LibbyPairingCode(code, deadline))
            }
            // The process may have been frozen in the background past the deadline. Check the old code once more
            // before replacing it, so an approval made just before the freeze is not lost.
            val late = try { json(approval(code)) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (late != null) approvalBlessing(late)?.let { return it }
        }
    }

    private fun String.expiry(response: JSONObject): Long = response.optLong("expiry").takeIf { it > 0L }?.times(1000L)
        ?: System.currentTimeMillis() + 60_000L

    /** A new chip joins the saved accounts; an older chip that shares its cards is replaced in place. */
    private suspend fun adoptAccount(newAccount: StoredAccount, newCards: List<LibbyCard>, newLoans: List<LibbyLoan>) {
        val newCardIds = newCards.map { it.cardId }.toSet()

        val existingAccounts = readAccounts()
        val survivingAccounts = mutableListOf<StoredAccount>()
        val otherCards = mutableListOf<LibbyCard>()
        val otherLoans = mutableListOf<LibbyLoan>()
        var allOtherSynced = true
        var insertAt: Int? = null

        for (existing in existingAccounts) {
            if (existing.id == newAccount.id || (existing.chip.isNotBlank() && existing.chip == newAccount.chip)) {
                if (insertAt == null) insertAt = survivingAccounts.size
                continue
            }
            val synced = try {
                val existingState = json(auth(api.resolve("chip/sync")!!, existing.identity).build())
                LibbyProtocol.cards(existingState, existing.id) to LibbyProtocol.loans(existingState, existing.id)
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                allOtherSynced = false
                null
            }
            if (synced != null) {
                val (cardsForExisting, loansForExisting) = synced
                if (cardsForExisting.any { it.cardId in newCardIds }) {
                    if (insertAt == null) insertAt = survivingAccounts.size
                    continue
                }
                survivingAccounts += existing
                otherCards += cardsForExisting
                otherLoans += loansForExisting
            } else {
                val cachedForExisting = cachedCards.filter { it.accountId == existing.id }
                val cachedLoansForExisting = cachedLoans.filter { it.accountId == existing.id }
                if (cachedForExisting.any { it.cardId in newCardIds } || cachedLoansForExisting.any { it.cardId in newCardIds }) {
                    if (insertAt == null) insertAt = survivingAccounts.size
                    continue
                }
                survivingAccounts += existing
                otherCards += cachedForExisting
                otherLoans += cachedLoansForExisting
            }
        }

        val updatedAccounts = survivingAccounts.toMutableList().apply {
            add(insertAt ?: size, newAccount)
        }.toList()
        val dedupedCards = (newCards + otherCards).distinctBy { it.cardId }
        val dedupedLoans = (newLoans + otherLoans).distinctBy { it.cardId to it.id }

        writeAccounts(updatedAccounts)
        hasSyncedInMemory = true
        cacheSyncMetadata(dedupedCards, dedupedLoans, updatedAccounts)
        if (allOtherSynced) LibbyBrowserTransfer.retainLoans(dedupedLoans)
    }

    /** Approves a pointer code generated by the visible official browser for this exact active loan. */
    suspend fun authorizeBrowserSession(loan: LibbyLoan, code: String, trustedDocument: () -> Boolean): Unit = withContext(Dispatchers.IO) {
        check(trustedDocument()) { "The official Libby page changed." }
        require(code.matches(Regex("[0-9]{8}"))) { "Libby did not provide a valid browser setup code." }
        require(loan.libraryKey?.matches(LibbyLibrary.KEY) == true) { "Refresh your Libby loans before continuing." }
        mutation.withLock {
            try {
                val matched = loans().singleOrNull {
                    it.cardId == loan.cardId && it.id == loan.id && it.libraryKey == loan.libraryKey
                } ?: throw IOException("This loan is no longer confirmed on the connected library card.")
                val account = resolveAccountForCard(matched.cardId, matched.accountId ?: loan.accountId)
                currentCoroutineContext().ensureActive()
                val payload = JSONObject().put("code", code).put("role", "primary").toString().toByteArray(Charsets.UTF_8)
                val body = jsonBody(payload)
                val session = once()
                check(trustedDocument()) { "The official Libby page changed." }
                json(auth(api.resolve("chip/clone/code")!!, account.identity).post(body).build(), session)
                currentCoroutineContext().ensureActive()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { throw IOException("Libby could not connect this browser. Sign in to Libby to continue the download.", error) }
        }
    }

    private fun chipUrl(version: String) = api.newBuilder().addPathSegment("chip").addQueryParameter("c", "d:$version").addQueryParameter("s", SHELL_PLATFORM)
    @Volatile private var cachedClientVersion: String? = null
    private fun clientVersion(): String {
        val html = text(Request.Builder().url(appUrl).build())
        return Regex("version:\\s*['\"]([0-9.]+)['\"]").find(html)?.groupValues?.get(1)
            ?.also { cachedClientVersion = it }
            ?: throw IOException("Libby client version changed. Try again after updating Kvekk.")
    }

    /** Read-only preparation; each option remains scoped to one explicitly chosen card and title. */
    suspend fun lendingOptions(libraryKey: String, titleId: String): List<LibbyLendingOption> =
        lendingOptionsWithAccounts(libraryKey, titleId).map { it.first }

    private suspend fun lendingOptionsWithAccounts(libraryKey: String, titleId: String): List<Pair<LibbyLendingOption, StoredAccount>> = withContext(Dispatchers.IO) {
        require(LibbyLibrary.KEY.matches(libraryKey) && titleId.matches(Regex("[0-9]+"))) { "Invalid Libby title." }
        val accounts = readAccounts()
        if (accounts.isEmpty()) throw IllegalStateException("Connect Libby first.")
        val syncedStates = mutableListOf<Pair<StoredAccount, JSONObject>>()
        var lastError: IOException? = null
        for (account in accounts) {
            currentCoroutineContext().ensureActive()
            try {
                syncedStates += account to json(auth(api.resolve("chip/sync")!!, account.identity).build())
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                lastError = error
            }
        }
        if (syncedStates.isEmpty()) {
            throw lastError ?: IOException("Libby could not complete the request. Check your connection and try again.")
        }
        val matching = syncedStates.flatMap { (account, state) ->
            val cards = state.optJSONArray("cards") ?: return@flatMap emptyList()
            (0 until cards.length()).mapNotNull { index ->
                val card = cards.optJSONObject(index) ?: return@mapNotNull null
                val lib = card.optJSONObject("library")
                val preferredKey = lib?.optString("preferredKey")?.takeIf { it != "null" }
                val baseKey = lib?.optString("baseKey")?.takeIf { it != "null" }
                val advantageKey = card.optString("advantageKey").takeIf { it != "null" }
                if (preferredKey == libraryKey || baseKey == libraryKey || advantageKey == libraryKey) {
                    Triple(account, state, card)
                } else null
            }
        }.distinctBy { (_, _, card) -> card.getString("cardId") }
        if (matching.isEmpty()) return@withContext emptyList()
        // The title presented for consent must come from this library, never a catalog seed or backup.
        val media = json(Request.Builder().url(catalogApi.resolve("libraries/$libraryKey/media/$titleId")!!)
            .header("Accept", "application/json").header("x-client-id", "dewey").build())
        val confirmedTitle = media.optString("title").trim()
        require(media.optString("id") == titleId && confirmedTitle.isNotBlank() && confirmedTitle.length <= 1000) {
            "Libby could not verify this title. Open it in Libby to continue."
        }
        val availability = json(Request.Builder().url(catalogApi.resolve("libraries/$libraryKey/media/availability")!!)
            .header("Accept", "application/json").header("x-client-id", "dewey")
            .post(JSONObject().put("ids", JSONArray().put(titleId)).toString().toRequestBody("application/json".toMediaType())).build())
            .optJSONArray("items")?.let { items -> (0 until items.length()).map { items.getJSONObject(it) }.firstOrNull { it.optString("id") == titleId } }
        matching.map { (account, state, card) ->
            val cardId = card.getString("cardId")
            val label = card.optString("cardName").takeIf { it != "null" }.orEmpty().ifBlank { "Card …${cardId.takeLast(4)}" }
            fun alreadyHas(kind: String): Boolean = state.optJSONArray(kind)?.let { entries ->
                (0 until entries.length()).any { index -> entries.getJSONObject(index).let { it.optString("id") == titleId && it.optString("cardId") == cardId } }
            } ?: false
            val held = alreadyHas("holds")
            val base = LibbyLendingOption(cardId, label, libraryKey, titleId, LibbyLendingAction.OFFICIAL, held = held,
                confirmedTitle = confirmedTitle,
                confirmedLibrary = card.optJSONObject("library")?.optString("name")?.takeIf { it.isNotBlank() && it != "null" } ?: libraryKey)
            val expireTime = card.optString("expireTime").takeIf { it.isNotBlank() && it != "null" }
            val counts = card.optJSONObject("counts")
            val limits = card.optJSONObject("limits")
            fun atLimit(vararg kinds: String): Boolean = kinds.any { kind -> counts?.has(kind) == true && limits?.has(kind) == true && counts.optInt(kind) >= limits.optInt(kind) }
            // Card state and availability use the live /chip/sync and media/availability shapes. A maturity
            // contentMask or a visiting card is not a lending block: the library decides holds for visitors.
            val cardDenial = when {
                alreadyHas("loans") -> LibbyLendingDenial.ALREADY_BORROWED
                held -> LibbyLendingDenial.ON_HOLD
                card.optBoolean("isExpired") || expireTime?.let { runCatching { java.time.Instant.parse(it).isBefore(java.time.Instant.now()) }.getOrDefault(true) } == true -> LibbyLendingDenial.CARD_EXPIRED
                card.optBoolean("isSuspended") -> LibbyLendingDenial.CARD_SUSPENDED
                else -> null
            }
            val option = run {
                if (cardDenial != null) return@run base.copy(denial = cardDenial)
                val avail = availability ?: return@run base.copy(denial = LibbyLendingDenial.UNKNOWN_AVAILABILITY)
                val available = avail.has("availableCopies") && avail.optInt("availableCopies") > 0
                val holdable = avail.has("availableCopies") && avail.optInt("availableCopies") == 0 && avail.optBoolean("isHoldable")
                when {
                    avail.optBoolean("isLuckyDay") || avail.optInt("luckyDayAvailableCopies") > 0 -> base.copy(denial = LibbyLendingDenial.LUCKY_DAY)
                    avail.has("ownedCopies") && avail.optInt("ownedCopies") == 0 -> base.copy(denial = LibbyLendingDenial.NO_COPIES)
                    available && atLimit("loan", "audiobook") -> base.copy(denial = LibbyLendingDenial.LOAN_LIMIT)
                    available && avail.has("isAvailable") && !avail.optBoolean("isAvailable") -> base.copy(denial = LibbyLendingDenial.NOT_AVAILABLE)
                    available -> {
                        val periods = runCatching { json(auth(api.resolve("card/$cardId/loan/$titleId/periods")!!, account.identity).build()) }.getOrNull()
                        val preferred = periods?.optJSONArray("preference") ?: card.optJSONObject("lendingPeriods")?.optJSONObject("audiobook")?.optJSONArray("preference")
                        val period = preferred?.optInt(0, 0) ?: 0
                        val units = preferred?.optString(1).orEmpty()
                        if (period > 0 && units in setOf("days", "hours")) base.copy(action = LibbyLendingAction.BORROW, period = period, units = units)
                        else base.copy(denial = LibbyLendingDenial.NO_LENDING_PERIOD)
                    }
                    holdable && !card.optBoolean("canPlaceHolds") -> base.copy(denial = LibbyLendingDenial.HOLDS_NOT_ALLOWED)
                    holdable && atLimit("hold") -> base.copy(denial = LibbyLendingDenial.HOLD_LIMIT)
                    holdable -> base.copy(action = LibbyLendingAction.HOLD)
                    else -> base.copy(denial = LibbyLendingDenial.NOT_HOLDABLE)
                }
            }
            option to account
        }
    }

    /** Never retries a circulation POST. Reconciles an ambiguous response before reporting failure. */
    suspend fun submitLending(option: LibbyLendingOption) = withContext(Dispatchers.IO) {
        mutation.withLock {
            val (fresh, account) = lendingOptionsWithAccounts(option.libraryKey, option.titleId)
                .firstOrNull { it.first.cardId == option.cardId }
                ?: (null to null)
            check(fresh == option && option.action != LibbyLendingAction.OFFICIAL && account != null) { "This lending offer changed. Refresh or open this title in Libby." }
            val borrow = option.action == LibbyLendingAction.BORROW
            // Wire shape of the Libby web client: holds carry only days_to_suspend; checkouts always send
            // lucky_day (Thunder answers 500 without it) plus the client's reporting context.
            val clientVersion = if (borrow) try { clientVersion() } catch (error: Exception) {
                if (error is CancellationException) throw error
                cachedClientVersion ?: throw IOException("Kvekk could not read Libby’s client version. Check your connection and try again, or borrow this title in Libby.", error)
            } else null
            val payload = JSONObject().apply {
                if (borrow) {
                    put("period", option.period); put("units", option.units); put("lucky_day", 0); put("title_format", "audiobook")
                    clientVersion?.let { put("reporting_context", JSONObject().put("clientName", "Dewey").put("clientVersion", it).put("environment", "charlie")) }
                } else put("days_to_suspend", 0)
            }.toString().toByteArray()
            val body = jsonBody(payload)
            val circulation = once()
            try { json(auth(api.resolve("card/${option.cardId}/${if (borrow) "loan" else "hold"}/${option.titleId}")!!, account.identity)
                .header("Accept", "application/json").post(body).build(), circulation) }
            catch (error: Exception) {
                if (error is CancellationException) throw error
                val refusal = error as? LibbyHttpFailure
                val state = runCatching { json(auth(api.resolve("chip/sync")!!, account.identity).build()) }.getOrNull()
                val records = state?.optJSONArray(if (borrow) "loans" else "holds")
                val completed = records != null && (0 until records.length()).any { index -> records.getJSONObject(index).let { it.optString("id") == option.titleId && it.optString("cardId") == option.cardId } }
                if (!completed) {
                    val action = if (borrow) LibbyLendingAction.BORROW else LibbyLendingAction.HOLD
                    recordLendingDiagnostic(action, refusal?.status, refusal?.result)
                    throw LibbyLendingRejection(action, refusal?.status, refusal?.result, error)
                }
            }
        }
        Unit
    }

    suspend fun sync(): LibbySyncSnapshot = withContext(Dispatchers.IO) {
        val accounts = readAccounts()
        if (accounts.isEmpty()) throw IllegalStateException("Connect Libby first.")
        val allCards = mutableListOf<LibbyCard>()
        val allLoans = mutableListOf<LibbyLoan>()
        val allHolds = mutableListOf<LibbyHold>()
        val summaries = mutableListOf<LibbyAccountSummary>()
        val failedIds = linkedSetOf<String>()
        var lastError: IOException? = null
        for (account in accounts) {
            currentCoroutineContext().ensureActive()
            try {
                val state = json(auth(api.resolve("chip/sync")!!, account.identity).build())
                val accountCards = LibbyProtocol.cards(state, account.id)
                val accountLoans = LibbyProtocol.loans(state, account.id)
                summaries += LibbyAccountSummary(account.id, accountCards)
                allCards += accountCards
                allLoans += accountLoans
                allHolds += LibbyProtocol.holds(state, account.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                failedIds += account.id
                lastError = error
            }
        }
        if (summaries.isEmpty()) {
            throw lastError ?: IOException("Libby could not complete the request. Check your connection and try again.")
        }
        val dedupedCards = allCards.distinctBy { it.cardId }
        val dedupedLoans = allLoans.distinctBy { it.cardId to it.id }
        val currentAccounts = readAccounts()
        if (currentAccounts == accounts) {
            hasSyncedInMemory = true
            cacheSyncMetadata(dedupedCards, dedupedLoans, currentAccounts)
        }
        if (failedIds.isEmpty()) {
            LibbyBrowserTransfer.retainLoans(dedupedLoans)
        }
        LibbySyncSnapshot(
            cards = dedupedCards,
            loans = dedupedLoans,
            accounts = summaries,
            failedAccountIds = failedIds,
            holds = allHolds.distinctBy { it.cardId to it.titleId },
        )
    }

    suspend fun loans(): List<LibbyLoan> = sync().loans

    internal suspend fun download(loan: LibbyLoan, directory: File, progress: (Int) -> Unit): LibbyAudio =
        downloadInternal(loan, null, directory, progress, null)

    /** Audio the official browser staged for this exact job is used when present; otherwise the shell's own chain downloads. */
    internal suspend fun downloadPrepared(loan: LibbyLoan, jobId: String, directory: File, progress: (Int) -> Unit): LibbyAudio =
        downloadInternal(loan, jobId, directory, progress, null)

    internal suspend fun downloadPrepared(
        loan: LibbyLoan,
        jobId: String,
        directory: File,
        progress: (Int) -> Unit,
        onTransferProgress: ((Long, Long, String?) -> Unit)?,
        requireBrowser: Boolean = false,
    ): LibbyAudio =
        downloadInternal(loan, jobId, directory, progress, onTransferProgress, requireBrowser = requireBrowser)

    internal suspend fun downloadNative(loan: LibbyLoan, directory: File, progress: (Int) -> Unit,
        onTransferProgress: ((Long, Long, String?) -> Unit)?): LibbyAudio =
        downloadInternal(loan, null, directory, progress, onTransferProgress, nativeOnly = true)

    private fun normalizeEtag(raw: String?): String? = raw?.trim()?.removePrefix("W/")?.takeIf { it.isNotBlank() }

    private suspend fun downloadInternal(
        loan: LibbyLoan,
        preparedJobId: String?,
        directory: File,
        progress: (Int) -> Unit,
        onTransferProgress: ((Long, Long, String?) -> Unit)? = null,
        requireBrowser: Boolean = false,
        nativeOnly: Boolean = false,
    ): LibbyAudio = withContext(Dispatchers.IO) {
        require(loan.id.matches(Regex("[0-9]+")) && loan.cardId.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid Libby loan." }
        val prepared = if (nativeOnly) null else LibbyBrowserTransfer.consume(loan, preparedJobId)
        check(!requireBrowser || prepared != null) { "Web preparation expired. Open the Libby web player again from Downloads." }
        var stage = "loan authorization"
        try {
        val web: HttpUrl
        val session = http.newBuilder().cookieJar(SessionCookies()).apply { if (prepared != null) followRedirects(false) }.build()
        var plan: LibbyAudioPlan
        if (prepared != null) {
            pairingDiagnostic("download stage=authorized-browser-transfer")
            web = prepared.web
            plan = prepared.plan
            prepared.cookies.forEach { (url, value) ->
                val media = url.toHttpUrl()
                check(LibbyBrowserTransfer.mediaHost(media, web)) { "The browser player changed its media host." }
                session.cookieJar.saveFromResponse(media, value.split(';').mapNotNull { Cookie.parse(media, it.trim()) })
            }
        } else {
        pairingDiagnostic("download stage=authorization")
        val account = resolveAccountForCard(loan.cardId, loan.accountId)
        // The server checks current entitlement again when issuing the passport.
        val openUrl = gateway.resolve("open/audiobook/card/${loan.cardId}/title/${loan.id}")!!.newBuilder()
        loan.websiteId?.let { openUrl.addQueryParameter("website_id", it) }
        val codex = JSONObject().put("codex", JSONObject()
            .put("title", JSONObject().put("titleId", loan.id).put("slug", loan.id))
            .put("loan", JSONObject().put("psnKey", "${loan.cardId}-${loan.id}").put("slug", "${loan.cardId}-${loan.id}"))
            .put("library", JSONObject().put("key", loan.libraryKey.orEmpty()).put("name", loan.libraryKey.orEmpty())))
            .put("dewey-url", "https://libbyapp.com").put("spec", "V32")
        openUrl.addQueryParameter("t", java.util.Base64.getEncoder().encodeToString(codex.toString().toByteArray(Charsets.UTF_8)))
        fun authorized(identity: String) = json(auth(openUrl.build(), identity).header("Accept", "application/json")
            .header("Accept-Language", java.util.Locale.getDefault().toLanguageTag()).build())
        var passport = try { authorized(account.identity) } catch (error: LibbyHttpFailure) {
            if (error.result != "missing_chip") throw error
            pairingDiagnostic("download recovery=refresh-same-chip")
            authorized(refreshIdentityForLoan(loan, account))
        }
        // A chip last proven as a web client is only offered the player page; proving it as the shell admits the roster.
        if (passport.optJSONObject("urls")?.has("rosters") != true) {
            pairingDiagnostic("download recovery=native-shell-session")
            passport = authorized(refreshIdentityForLoan(loan, account))
        }
        stage = "opening the loan player"
        pairingDiagnostic("download stage=player")
        val urls = passport.getJSONObject("urls")
        val message = passport.getString("message")
        web = urls.getString("web").toHttpUrl()
        require(LibbyBrowserTransfer.shelfHost(web)) { "Invalid Libby playback host." }
        // The shell chain: the roster session admits this loan and issues the cookie that authorizes its openbook and audio.
        val roster = urls.optString("rosters").toHttpUrlOrNull()?.takeIf { it.isHttps && it.host == web.host }
        val direct = urls.optString("openbook").toHttpUrlOrNull()?.takeIf { it.isHttps && (it.host == web.host || it.host == gateway.host) }
        stage = "reading chapter metadata"
        pairingDiagnostic("download stage=metadata")
        val sizes = if (roster == null || direct == null) null else try {
            LibbyProtocol.rosterSizes(jsonArray(Request.Builder().url(roster.newBuilder().encodedQuery(message).build()).build(), session))
        } catch (error: IOException) {
            pairingDiagnostic("roster unavailable type=${error.javaClass.simpleName}")
            null
        }
        val openbook = direct?.let { url ->
            // Without a roster session, loading the player page is what admits the loan and issues the cookie.
            if (sizes == null) text(Request.Builder().url(web.newBuilder().encodedQuery(message).build()).build(), session)
            try { json(Request.Builder().url(url).build(), session) } catch (_: IOException) { null }
        } ?: LibbyProtocol.decodePlayer(text(Request.Builder().url(web).build(), session), web.host.substringBefore('.').substringAfter('-'))
        plan = LibbyProtocol.audio(openbook, web).let { audio ->
            audio.copy(parts = audio.parts.map { part -> if (part.bytes > 0L) part else sizes?.get(part.url.encodedPath)?.let { bytes -> part.copy(bytes = bytes) } ?: part })
        }
        val needsPlayer = plan.parts.filter { it.url.query.isNullOrBlank() }.any { part ->
            session.newCall(Request.Builder().url(part.url).header("Range", "bytes=0-0").header("Referer", web.toString()).build()).execute().use {
                !it.isSuccessful || it.body?.contentType()?.toString().orEmpty().let { type -> type.contains("html") || type.contains("json") }
            }
        }
        if (needsPlayer && context != null) {
            stage = "authorizing audio files"
            pairingDiagnostic("download stage=audio-authorization")
            val resolved = LibbyPlayerResolver(context).resolve(web, passport.getString("message"), plan.parts)
            plan = plan.copy(parts = plan.parts.map { part -> resolved[part.url.encodedPath]?.let { part.copy(url = it.url) } ?: part })
            resolved.values.forEach { media ->
                if (media.cookie.isNotBlank()) session.cookieJar.saveFromResponse(media.url,
                    media.cookie.split(';').mapNotNull { Cookie.parse(media.url, it.trim()) })
            }
        }
        }
        stage = "saving audio files"
        pairingDiagnostic("download stage=audio-transfer")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create Libby download folder." }
        val created = Collections.synchronizedList(mutableListOf<File>())
        val semaphore = Semaphore(3)
        val totalExpectedBytes = if (plan.parts.any { it.bytes <= 0L }) 0L else plan.parts.sumOf { it.bytes.coerceAtLeast(0L) }
        val downloadedBytes = AtomicLong(0L)
        val completedParts = AtomicInteger(0)
        val lastTransferNotifyNs = AtomicLong(0L)
        val retryDelaysMs = longArrayOf(1_000L, 3_000L)
        fun emitTransferProgress(done: Long, force: Boolean) {
            val callback = onTransferProgress ?: return
            val now = System.nanoTime()
            if (!force) {
                val prev = lastTransferNotifyNs.get()
                if (now - prev < 150_000_000L || !lastTransferNotifyNs.compareAndSet(prev, now)) return
            } else {
                lastTransferNotifyNs.set(now)
            }
            val completed = completedParts.get()
            val detail = "Downloading part ${minOf(completed + 1, plan.parts.size)} of ${plan.parts.size}"
            callback(done.coerceAtLeast(0L), totalExpectedBytes, detail)
        }
        try {
            progress(0)
            emitTransferProgress(0L, force = true)
            val results = coroutineScope {
                plan.parts.mapIndexed { index, part ->
                    async {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            val target = File(directory, "Part %03d.mp3".format(index + 1))
                            check(!target.exists()) { "Libby download already exists in this folder." }
                            val pending = File.createTempFile("libby-", ".part", directory)
                            try {
                                var downloadedCount = 0L
                                var sha256Hex = ""
                                var lastError: IOException? = null
                                for (attempt in 0..retryDelaysMs.size) {
                                    currentCoroutineContext().ensureActive()
                                    var attemptBytes = 0L
                                    try {
                                        val digest = MessageDigest.getInstance("SHA-256")
                                        var count = 0L
                                        (if (prepared != null) browserMedia(session, part.url, web)
                                        else session.newCall(Request.Builder().url(part.url).header("Referer", web.toString()).build()).execute()).use { response ->
                                            val responseType = response.body?.contentType()?.toString().orEmpty()
                                            val responseKind = when { responseType.startsWith("audio/") -> "audio"; responseType.contains("html") -> "html"; responseType.contains("json") -> "json"; else -> "other" }
                                            pairingDiagnostic("audio response status=${response.code} kind=$responseKind expectedBytes=${part.bytes} headerBytes=${response.body?.contentLength() ?: -1}")
                                            if (!response.isSuccessful) {
                                                val code = response.code
                                                val message = "Libby audio download failed ($code). Open this loan in Libby and try again."
                                                if (code == 408 || code == 429 || code in 500..599) throw IOException(message)
                                                else throw NonRetryableAudioFailure(message)
                                            }
                                            val expectedEtag = normalizeEtag(part.etag)
                                            val actualEtag = normalizeEtag(response.header("ETag"))
                                            if (part.browserVerified && expectedEtag != null && actualEtag != null && actualEtag != expectedEtag) {
                                                throw NonRetryableAudioFailure("The authorized audio representation changed. Prepare this loan again.")
                                            }
                                            val body = response.body ?: throw IOException("Libby audio response was empty.")
                                            val type = body.contentType()?.toString().orEmpty()
                                            if (type.contains("html") || type.contains("json")) throw NonRetryableAudioFailure("Libby returned a page instead of audio.")
                                            body.byteStream().use { input -> pending.outputStream().use { output ->
                                                val buffer = ByteArray(65536)
                                                while (true) {
                                                    currentCoroutineContext().ensureActive()
                                                    val n = input.read(buffer)
                                                    if (n < 0) break
                                                    output.write(buffer, 0, n)
                                                    digest.update(buffer, 0, n)
                                                    count += n
                                                    attemptBytes += n
                                                    val currentDone = downloadedBytes.addAndGet(n.toLong())
                                                    emitTransferProgress(currentDone, force = false)
                                                }
                                            } }
                                            pairingDiagnostic("audio received actualBytes=$count expectedBytes=${part.bytes}")
                                            validateLibbyAudioLength(response.code, response.header("Content-Range"), body.contentLength(),
                                                type, count, part.bytes, part.browserVerified)
                                        }
                                        downloadedCount = count
                                        sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
                                        lastError = null
                                        break
                                    } catch (error: CancellationException) {
                                        if (attemptBytes > 0L) downloadedBytes.addAndGet(-attemptBytes)
                                        throw error
                                    } catch (error: NonRetryableAudioFailure) {
                                        if (attemptBytes > 0L) downloadedBytes.addAndGet(-attemptBytes)
                                        throw error
                                    } catch (error: IOException) {
                                        if (attemptBytes > 0L) downloadedBytes.addAndGet(-attemptBytes)
                                        lastError = error
                                        if (attempt < retryDelaysMs.size) {
                                            currentCoroutineContext().ensureActive()
                                            delay(retryDelaysMs[attempt])
                                            currentCoroutineContext().ensureActive()
                                        } else {
                                            if (error is LibbyIncompleteAudioFailure) throw LibbyDownloadFailure("saving audio files", error, index + 1, plan.parts.size)
                                            throw error
                                        }
                                    } catch (error: Throwable) {
                                        if (attemptBytes > 0L) downloadedBytes.addAndGet(-attemptBytes)
                                        throw error
                                    }
                                }
                                if (lastError != null) throw lastError
                                if (part.browserVerified) {
                                    verifyBrowserFile(pending, part.durationMs, part.browserSpineIndex, part.browserManifestDurationsMs, part.exactPathMatched)
                                }
                                check(pending.renameTo(target)) { "Cannot save Libby audio." }
                                created.add(target)
                                val completed = completedParts.incrementAndGet()
                                progress(completed * 100 / plan.parts.size)
                                emitTransferProgress(downloadedBytes.get(), force = true)
                                DownloadedPartResult(target, downloadedCount, sha256Hex, part)
                            } finally { pending.delete() }
                        }
                    }
                }.awaitAll()
            }
            if (plan.parts.size > 1 && plan.parts.any { it.browserVerified }) {
                val seen = HashSet<Pair<Long, String>>()
                for (result in results) {
                    if (result.part.browserVerified && result.part.durationMs >= 5_000L && !seen.add(result.bytes to result.sha256Hex)) {
                        throw IOException("The player returned duplicate audio files. Prepare this loan again.")
                    }
                }
            }
            LibbyAudio(results.map { it.file }, plan.chapters, results.map { it.part.durationMs })
        } catch (error: Throwable) {
            synchronized(created) { created.forEach { it.delete() } }
            throw error
        }
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) {
            pairingDiagnostic("download failed stage=$stage type=${error.javaClass.simpleName}")
            if (error is LibbyDownloadFailure) throw error
            throw LibbyDownloadFailure(stage, error)
        }
    }

    internal suspend fun acceptVerifiedBrowserParts(staged: LibbyBrowserTransfer.VerifiedParts, progress: (Int) -> Unit): LibbyAudio = withContext(Dispatchers.IO) {
        staged.audio.parts.forEachIndexed { index, file ->
            currentCoroutineContext().ensureActive()
            verifyBrowserFile(file, staged.durationsMs[index])
            progress((index + 1) * 100 / staged.audio.parts.size)
        }
        staged.audio.copy(durationsMs = staged.durationsMs)
    }

    private suspend fun verifyBrowserFile(
        file: File,
        expectedDurationMs: Long,
        selectedIndex: Int = -1,
        manifestDurationsMs: List<Long> = emptyList(),
        exactPathMatched: Boolean = false,
    ) {
        check(app.mybooks.downloads.FileNames.sniff(file)?.mimeType == "audio/mpeg") { "The official player did not return an MP3 part." }
        check(expectedDurationMs > 0) { "The player did not provide this part's duration." }
        val actual = probeDurationMs?.invoke(file) ?: app.mybooks.media.NativeAudio.lock.withLock {
            try {
                val probe = com.arthenica.ffmpegkit.FFprobeKit.executeWithArguments(arrayOf("-v", "quiet", "-protocol_whitelist", "file", "-i", file.path, "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1"))
                probe.output?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.times(1000)?.toLong() ?: 0L
            } finally { com.arthenica.ffmpegkit.FFmpegKitConfig.clearSessions() }
        }
        pairingDiagnostic("browser file verifiedBytes=${file.length()} expectedDurationMs=${expectedDurationMs} actualDurationMs=$actual")
        check(libbyDurationMatches(actual, expectedDurationMs)) { "The authorized audio did not match this loan part's duration." }
        if (manifestDurationsMs.isNotEmpty()) check(libbyPartDurationMatchesSelection(actual, selectedIndex, manifestDurationsMs, exactPathMatched)) {
            "The player did not unambiguously identify this audio part. Prepare this loan again."
        }
    }

    /** A requested URL is not proof of playable audio; verify current browser media before handing off. */
    internal suspend fun verifyBrowserPart(
        player: HttpUrl,
        part: LibbyPart,
        cookie: String,
        partIndex: Int = -1,
        manifestBytes: List<Long> = emptyList(),
    ): LibbyPart? = withContext(Dispatchers.IO) {
        if (!LibbyBrowserTransfer.mediaHost(part.url, player)) return@withContext null
        val session = http.newBuilder().followRedirects(false).followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS).cookieJar(SessionCookies()).build()
        if (cookie.isNotBlank()) session.cookieJar.saveFromResponse(part.url, cookie.split(';').mapNotNull { Cookie.parse(part.url, it.trim()) })
        try { browserMedia(session, part.url, player, "bytes=0-1023").use { response ->
            val body = response.body ?: return@use null
            val type = body.contentType()?.toString().orEmpty()
            pairingDiagnostic("browser probe status=${response.code} kind=${if (type.startsWith("audio/")) "audio" else "non-audio"} manifestBytes=${part.bytes} headerBytes=${body.contentLength()}")
            if (!response.isSuccessful || !type.startsWith("audio/")) return@use null
            val total = if (response.code == 206) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else body.contentLength()
            if (total == null || total <= 0) return@use null
            if (part.bytes > 0 && total != part.bytes && manifestBytes.isNotEmpty()) {
                if (manifestBytes.indices.any { i -> i != partIndex && manifestBytes[i] == total }) return@use null
            }
            val source = body.source(); source.request(4)
            val prefix = source.buffer.clone().readByteArray(minOf(4L, source.buffer.size))
            val mp3 = prefix.size >= 3 && (prefix.take(3) == listOf(73.toByte(), 68.toByte(), 51.toByte()) ||
                (prefix[0].toInt() and 255 == 255 && prefix[1].toInt() and 224 == 224 && prefix[1].toInt() and 6 != 0))
            if (!mp3) return@use null
            pairingDiagnostic("browser probe verified representationBytes=$total manifestBytes=${part.bytes} validatorPresent=${!response.header("ETag").isNullOrBlank()}")
            part.copy(bytes = total, etag = response.header("ETag"), browserVerified = true)
        } } catch (_: IOException) { null }
    }

    /** Follow only the actual player or the publisher's audio CDN; never carry browser cookies cross-host. */
    private fun browserMedia(session: OkHttpClient, initial: HttpUrl, player: HttpUrl, range: String? = null): Response {
        var url = initial
        val origin = player.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
        repeat(6) {
            check(LibbyBrowserTransfer.mediaHost(url, player)) { "The official player redirected audio outside its approved hosts." }
            val transport = if (url.host == player.host) session else session.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
            val response = transport.newCall(Request.Builder().url(url).header("Referer", origin).apply { range?.let { header("Range", it) } }.build()).execute()
            if (response.code !in setOf(301, 302, 303, 307, 308)) return response
            val next = response.header("Location")?.let(url::resolve)
            val redirectCategory = when { next == null -> "missing"; next.host == player.host -> "reader"; next.host == "audioclips.cdn.overdrive.com" || next.host.endsWith(".cdn.overdrive.com") -> "audio-cdn"; next.host.endsWith(".overdrive.com") -> "other-overdrive"; else -> "outside" }
            pairingDiagnostic("browser audio redirect status=${response.code} target=$redirectCategory")
            response.close()
            url = next ?: throw IOException("The official player returned an invalid audio redirect.")
        }
        throw IOException("The official player redirected audio too many times.")
    }

    fun disconnect() {
        LibbyBrowserTransfer.purge()
        (context?.applicationContext as? app.mybooks.AudiobookApp)?.let { owner ->
            owner.transfers.jobs.value.filter { it.kind == app.mybooks.downloads.TransferKind.LIBBY && it.state !in app.mybooks.downloads.TransferStates.terminal }
                .forEach { owner.transfers.cancel(it.id) }
        }
        cachedLoans = emptyList()
        cachedCards = emptyList()
        hasSyncedInMemory = false
        _cards.value = emptyList()
        mutableLoanMetadataRevision.value += 1
        loanMetadataPreferences?.edit()?.clear()?.apply()
        secrets.delete(SECRET)
    }

    fun disconnectAccount(accountId: String) {
        val accounts = readAccounts()
        val remaining = accounts.filterNot { it.id == accountId }
        if (remaining.size == accounts.size) return
        if (remaining.isEmpty()) {
            disconnect()
            return
        }
        val removedCards = (cachedCards.filter { it.accountId == accountId }.map { it.cardId } +
            cachedLoans.filter { it.accountId == accountId }.map { it.cardId }).toSet()
        val keptCards = (cachedCards.filter { it.accountId != accountId }.map { it.cardId } +
            cachedLoans.filter { it.accountId != accountId }.map { it.cardId }).toSet()
        val exclusiveRemovedCards = removedCards - keptCards
        if (exclusiveRemovedCards.isNotEmpty()) {
            (context?.applicationContext as? app.mybooks.AudiobookApp)?.let { owner ->
                owner.transfers.jobs.value.filter { job ->
                    job.kind == app.mybooks.downloads.TransferKind.LIBBY &&
                        job.state !in app.mybooks.downloads.TransferStates.terminal &&
                        app.mybooks.downloads.LibbyReference.decode(job.source)?.first in exclusiveRemovedCards
                }.forEach { owner.transfers.cancel(it.id) }
            }
        }
        val remainingCards = cachedCards.filterNot { it.accountId == accountId }
        val remainingLoans = cachedLoans.filterNot { it.accountId == accountId }
        writeAccounts(remaining)
        cacheSyncMetadata(remainingCards, remainingLoans, remaining)
        if (hasSyncedInMemory) {
            LibbyBrowserTransfer.retainLoans(remainingLoans)
        }
    }

    private fun readAccounts(): List<StoredAccount> {
        val raw = secrets.read(SECRET)?.takeIf { it.isNotBlank() } ?: return emptyList()
        if (!raw.startsWith("{")) {
            return listOf(StoredAccount(id = "legacy", identity = raw, chip = ""))
        }
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (root.optInt("version", 0) == 2 || root.has("accounts")) {
            val entries = root.optJSONArray("accounts") ?: return emptyList()
            return (0 until entries.length()).mapNotNull { index ->
                val obj = entries.optJSONObject(index) ?: return@mapNotNull null
                val identity = obj.optString("identity").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
                val chip = obj.optString("chip").takeIf { it != "null" }.orEmpty()
                val id = obj.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: chip.ifBlank { "legacy" }
                StoredAccount(id = id, identity = identity, chip = chip)
            }
        }
        val identity = root.optString("identity").takeIf { it.isNotBlank() && it != "null" } ?: return emptyList()
        val chip = root.optString("chip").takeIf { it != "null" }.orEmpty()
        return listOf(StoredAccount(id = chip.ifBlank { "legacy" }, identity = identity, chip = chip))
    }

    private fun writeAccounts(accounts: List<StoredAccount>) {
        if (accounts.isEmpty()) {
            secrets.delete(SECRET)
            return
        }
        val array = JSONArray()
        accounts.forEach { account ->
            check(account.identity.isNotBlank()) { "Libby did not confirm this device." }
            array.put(
                JSONObject()
                    .put("id", account.id)
                    .put("identity", account.identity)
                    .put("chip", account.chip)
            )
        }
        secrets.write(SECRET, JSONObject().put("version", 2).put("accounts", array).toString())
        if (needsReconnect) {
            secrets.delete(OLD_SECRET)
            needsReconnect = false
        }
    }

    private suspend fun resolveAccountForCard(cardId: String, preferredAccountId: String? = null): StoredAccount {
        val accounts = readAccounts()
        if (accounts.isEmpty()) throw IllegalStateException("Connect Libby first.")
        if (accounts.size == 1) return accounts.single()
        if (preferredAccountId != null) {
            accounts.firstOrNull { it.id == preferredAccountId }?.let { return it }
        }
        cachedCards.firstOrNull { it.cardId == cardId }?.let { card ->
            accounts.firstOrNull { it.id == card.accountId }?.let { return it }
        }
        cachedLoans.firstOrNull { it.cardId == cardId }?.let { cached ->
            accounts.firstOrNull { it.id == cached.accountId }?.let { return it }
        }
        for (account in accounts) {
            currentCoroutineContext().ensureActive()
            val matched = try {
                val state = json(auth(api.resolve("chip/sync")!!, account.identity).build())
                val cards = LibbyProtocol.cards(state, account.id)
                val loans = LibbyProtocol.loans(state, account.id)
                cards.any { it.cardId == cardId } || loans.any { it.cardId == cardId }
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                false
            }
            if (matched) return account
        }
        throw IOException("Libby could not find the connected account for this library card.")
    }

    /** Official missing_chip recovery, restricted to this device and the already synced loan. */
    private suspend fun refreshIdentityForLoan(loan: LibbyLoan, targetAccount: StoredAccount? = null): String {
        check(cachedLoans.any { it.cardId == loan.cardId && it.id == loan.id }) { "Refresh your Libby loans before downloading." }
        val account = targetAccount ?: resolveAccountForCard(loan.cardId, loan.accountId)
        val knownChip = account.chip.takeIf(String::isNotBlank)
        val refreshed = acquireChip(clientVersion(), account.identity, knownChip)
        val chip = refreshed.getString("chip")
        val identity = refreshed.getString("identity").takeIf(String::isNotBlank) ?: throw IOException("Libby did not confirm this device.")
        val updatedAccountId = if (account.id == "legacy" && account.chip.isBlank()) chip else account.id
        val syncState = json(auth(api.resolve("chip/sync")!!, identity).build())
        val confirmedCards = LibbyProtocol.cards(syncState, updatedAccountId)
        val confirmedLoans = LibbyProtocol.loans(syncState, updatedAccountId)
        check(confirmedLoans.any { it.cardId == loan.cardId && it.id == loan.id }) { "Libby did not confirm this loan for the connected card." }
        val updatedAccount = StoredAccount(id = updatedAccountId, identity = identity, chip = chip)
        mutation.withLock {
            val currentAccounts = readAccounts()
            val updatedAccounts = if (currentAccounts.any { it.id == account.id }) {
                currentAccounts.map { if (it.id == account.id) updatedAccount else it }
            } else {
                currentAccounts + updatedAccount
            }
            writeAccounts(updatedAccounts)
            val mergedCards = (cachedCards.filter { it.accountId != account.id && it.accountId != updatedAccount.id } + confirmedCards)
                .distinctBy { it.cardId }
            val mergedLoans = (cachedLoans.filter { it.accountId != account.id && it.accountId != updatedAccount.id } + confirmedLoans)
                .distinctBy { it.cardId to it.id }
            hasSyncedInMemory = true
            cacheSyncMetadata(mergedCards, mergedLoans, updatedAccounts)
        }
        return identity
    }
    private fun auth(url: HttpUrl, token: String) = Request.Builder().url(url).header("Authorization", "Bearer $token")
    /** Single-shot transport: a clone or circulation request is never retried or redirected. */
    private fun once() = http.newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private fun jsonBody(payload: ByteArray) = object : okhttp3.RequestBody() {
        override fun contentType() = "application/json".toMediaType()
        override fun contentLength() = payload.size.toLong()
        override fun isOneShot() = true
        override fun writeTo(sink: okio.BufferedSink) { sink.write(payload) }
    }
    private fun json(request: Request, client: OkHttpClient = http) = JSONObject(text(request, client))
    private fun jsonArray(request: Request, client: OkHttpClient = http) = JSONArray(text(request, client))
    private fun text(request: Request, client: OkHttpClient = http): String = client.newCall(request.newBuilder()
        .header("User-Agent", "Mozilla/5.0").header("Origin", "https://libbyapp.com").build()).execute().use {
        val safeStage = when {
            request.url.encodedPath.startsWith("/open/audiobook/") -> "loan-authorization"
            request.url.host.endsWith(".listen.libbyapp.com") || request.url.host.endsWith(".listen.libbyshelf.com") -> "playback"
            else -> "provider"
        }
        pairingDiagnostic("request stage=$safeStage method=${request.method} status=${it.code} setCookiePresent=${it.headers.values("Set-Cookie").isNotEmpty()}")
        if (safeStage == "loan-authorization") {
            var hop: okhttp3.Response? = it
            while (hop != null) {
                pairingDiagnostic("authorization hop host=${hop.request.url.host} https=${hop.request.url.isHttps} status=${hop.code} authPresent=${hop.request.header("Authorization") != null} cookiePresent=${hop.request.header("Cookie") != null}")
                hop = hop.priorResponse
            }
        }
        if (request.url.encodedPath in setOf("/chip", "/chip/clone/code", "/chip/clone", "/chip/sync")) {
            pairingDiagnostic("${request.method} ${request.url.scheme}://${request.url.host}${request.url.encodedPath} status=${it.code}")
        }
        if (!it.isSuccessful) {
            val reason = runCatching { JSONObject(it.peekBody(4096).string()).optString("result") }.getOrDefault("")
            val safeReason = reason.takeIf { value -> value.matches(Regex("[A-Za-z0-9_]{1,64}")) }
            pairingDiagnostic("request failed stage=$safeStage status=${it.code} result=${safeReason ?: "unclassified"}")
            throw LibbyHttpFailure(it.code, safeReason, when (it.code) {
            401, 403 -> "Libby did not authorize this connection. Check your setup in Libby, then try again."
            429 -> "Libby is busy. Wait a moment before trying again."
            else -> "Libby could not complete the request. Check your connection and try again."
        })
        }
        it.body?.string() ?: throw IOException("Libby response was empty.")
    }
    companion object {
        private const val SECRET = "libby.device-pairing"
        private const val OLD_SECRET = "libby.identity"
        private const val RECONNECT_NOTICE = """{"accounts":[],"reconnect":true}"""
        /** The Android shell's platform tag: sentry admits the roster and openbook session only to a chip proven with it. */
        internal const val SHELL_PLATFORM = "n-a:9.6.0"
        private const val SETUP_CODE_POLL_MS = 3_000L
        private fun transport() = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS)
            .followSslRedirects(false).build()
    }
}

private class SessionCookies : CookieJar {
    private val cookies = mutableListOf<Cookie>()
    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.forEach { incoming -> this.cookies.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }; this.cookies += incoming }
    }
    @Synchronized override fun loadForRequest(url: HttpUrl) = cookies.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
}

enum class LibbyLendingAction { BORROW, HOLD, OFFICIAL }
/** Why Libby cannot offer a native action for this card; every value maps to one short user-facing reason. */
enum class LibbyLendingDenial { ALREADY_BORROWED, ON_HOLD, CARD_EXPIRED, CARD_SUSPENDED, UNKNOWN_AVAILABILITY, LUCKY_DAY, NO_COPIES, LOAN_LIMIT, NOT_AVAILABLE, NO_LENDING_PERIOD, HOLDS_NOT_ALLOWED, HOLD_LIMIT, NOT_HOLDABLE }
data class LibbyLendingOption(val cardId: String, val cardLabel: String, val libraryKey: String, val titleId: String,
    val action: LibbyLendingAction, val period: Int? = null, val units: String? = null, val held: Boolean = false,
    val denial: LibbyLendingDenial? = null, val confirmedTitle: String? = null, val confirmedLibrary: String? = null)

/** Metadata can describe a different packaging; a complete HTTP audio representation declares its own size. */
internal fun validateLibbyAudioLength(
    status: Int, contentRange: String?, contentLength: Long, contentType: String,
    actualBytes: Long, metadataBytes: Long, browserVerified: Boolean,
) {
    val range = contentRange?.let { Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(it.trim()) }
    val rangeStart = range?.groupValues?.get(1)?.toLongOrNull()
    val rangeEnd = range?.groupValues?.get(2)?.toLongOrNull()
    val rangeTotal = range?.groupValues?.get(3)?.toLongOrNull()
    if (status == 206 || contentRange != null) {
        if (status != 206 || rangeStart != 0L || rangeTotal == null || rangeTotal <= 0L ||
            rangeEnd != rangeTotal - 1L || actualBytes != rangeTotal ||
            (contentLength >= 0L && contentLength != rangeTotal)) {
            throw LibbyIncompleteAudioFailure()
        }
    }
    val mediaType = contentType.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
    val audioRepresentation = mediaType.startsWith("audio/") || mediaType == "application/octet-stream"
    val representationBytes = when {
        !audioRepresentation -> null
        status == 206 -> rangeTotal
        status == 200 && contentRange == null && contentLength > 0L -> contentLength
        else -> null
    }
    if (actualBytes <= 0L || (contentLength >= 0L && actualBytes != contentLength) ||
        (browserVerified && metadataBytes > 0L && actualBytes != metadataBytes) ||
        (representationBytes == null && metadataBytes > 0L && actualBytes != metadataBytes)) {
        throw LibbyIncompleteAudioFailure()
    }
}

internal class LibbyIncompleteAudioFailure : IOException("Libby audio download was incomplete.")
