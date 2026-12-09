package app.mybooks.sources.libby

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import android.content.Context
import java.io.File
import java.nio.file.Files
import java.util.Timer
import java.util.TimerTask

/** Only media references from an explicitly opened, identity-checked official player enter this handoff. */
internal object LibbyBrowserTransfer {
    data class Request(val loan: LibbyLoan, val jobId: String, val createdAt: Long)
    class Audio(val loan: LibbyLoan, val jobId: String, val web: HttpUrl, val plan: LibbyAudioPlan,
        val cookies: Map<String, String>, val createdAt: Long) {
        override fun toString() = "LibbyBrowserAudio(redacted)"
    }
    class VerifiedParts(val loan: LibbyLoan, val jobId: String, val audio: LibbyAudio, val durationsMs: List<Long>, val createdAt: Long, ownedRoot: File? = null) {
        val ownedRoot: File? = ownedRoot?.canonicalFile
        val cleanupParts: List<File> = if (ownedRoot == null) emptyList() else audio.parts.map { it.canonicalFile }
        override fun toString() = "LibbyVerifiedParts(redacted)"
    }
    private val stagedParts = mutableMapOf<String, VerifiedParts>()
    /** Normal browser capture may stage app-private bytes; account secrets and grants never enter this model. */
    @Synchronized fun stageVerifiedParts(context: Context, loan: LibbyLoan, jobId: String, audio: LibbyAudio, durationsMs: List<Long>, ownedRoot: File? = null) {
        require(jobId.matches(Regex("[a-f0-9-]{36}")))
        require(audio.parts.isNotEmpty() && audio.parts.size == durationsMs.size && durationsMs.all { it > 0 })
        require(normalizeLibbyReserveId(loan.reserveId) != null)
        val roots = listOf(context.cacheDir.canonicalFile, context.filesDir.canonicalFile)
        require(audio.parts.all { file -> file.isFile && file.length() > 0 && roots.any { file.canonicalPath.startsWith(it.path + File.separator) } })
        require(audio.parts.map { it.canonicalPath }.distinct().size == audio.parts.size)
        if (ownedRoot != null) {
            val expected = File(context.cacheDir, "libby-browser-stages/$jobId").canonicalFile
            require(ownedRoot.canonicalFile == expected && audio.parts.all { it.canonicalPath.startsWith(expected.path + File.separator) })
        }
        stagedParts.remove(jobId)?.let(::releaseVerifiedParts)
        val staged = VerifiedParts(loan, jobId, audio, durationsMs, System.currentTimeMillis(), ownedRoot?.canonicalFile)
        stagedParts[jobId] = staged
        expiry.schedule(object : TimerTask() { override fun run() { expire() } }, AUDIO_TTL + 1)
    }
    @Synchronized fun consumeVerifiedParts(loan: LibbyLoan, jobId: String): VerifiedParts? {
        val staged = stagedParts.remove(jobId) ?: return null
        if (System.currentTimeMillis() - staged.createdAt !in 0..AUDIO_TTL || !sameLoan(staged.loan, loan) || !loanCurrent(loan)) {
            releaseVerifiedParts(staged)
            return null
        }
        return staged
    }
    /** Delete only files explicitly owned by this operation, never assisted/imported originals. */
    fun releaseVerifiedParts(staged: VerifiedParts) {
        // ownedRoot captured its canonical identity at staging. Re-resolving it as the new
        // authority would authorize a replacement symlink's unrelated target for deletion.
        val root = staged.ownedRoot ?: return
        fun unchangedPath(file: File): Boolean = runCatching {
            val absolute = file.absoluteFile.toPath().normalize()
            var cursor: java.nio.file.Path? = absolute
            while (cursor != null) {
                if (Files.isSymbolicLink(cursor)) return@runCatching false
                cursor = cursor.parent
            }
            file.canonicalFile.toPath() == absolute
        }.getOrDefault(false)
        if (!unchangedPath(root)) return
        staged.cleanupParts.forEach { file ->
            val owned = runCatching { file.canonicalPath.startsWith(root.path + File.separator) }.getOrDefault(false)
            if (owned && unchangedPath(root) && unchangedPath(file)) file.delete()
        }
        if (unchangedPath(root)) root.delete() // Never recursively removes unrelated content.
    }
    private val expiry = Timer("libby-browser-expiry", true)
    @Synchronized fun expire(now: Long = System.currentTimeMillis()) {
        requests.entries.removeAll { now - it.value.createdAt !in 0..REQUEST_TTL }
        audio.entries.removeAll { now - it.value.createdAt !in 0..AUDIO_TTL }
        stagedParts.entries.removeAll { entry ->
            (now - entry.value.createdAt !in 0..AUDIO_TTL).also { if (it) releaseVerifiedParts(entry.value) }
        }
    }
    @Synchronized fun cancelJob(jobId: String) {
        requests.entries.removeAll { it.value.jobId == jobId }
        audio.entries.removeAll { it.value.jobId == jobId }
        stagedParts.remove(jobId)?.let(::releaseVerifiedParts)
    }
    @Synchronized fun purge() {
        requests.clear(); audio.clear()
        stagedParts.values.forEach(::releaseVerifiedParts); stagedParts.clear()
    }
    @Synchronized fun retainLoans(loans: List<LibbyLoan>) {
        requests.entries.removeAll { entry -> loans.none { sameLoan(entry.value.loan, it) } }
        audio.entries.removeAll { entry -> loans.none { sameLoan(entry.value.loan, it) } }
        stagedParts.entries.removeAll { entry -> loans.none { sameLoan(entry.value.loan, it) }.also { if (it) releaseVerifiedParts(entry.value) } }
    }
    private fun sameLoan(first: LibbyLoan, second: LibbyLoan): Boolean {
        val firstEdition = normalizeLibbyReserveId(first.reserveId)
        val secondEdition = normalizeLibbyReserveId(second.reserveId)
        return first.cardId == second.cardId && first.id == second.id && first.libraryKey == second.libraryKey &&
            firstEdition == secondEdition && normalizedTitle(first.title) == normalizedTitle(second.title)
    }
    private val requests = mutableMapOf<String, Request>()
    private val audio = mutableMapOf<Pair<String, String>, Audio>()
    private const val REQUEST_TTL = 30 * 60_000L
    private const val AUDIO_TTL = 15 * 60_000L
    @Synchronized fun begin(loan: LibbyLoan, jobId: String): String {
        require(loan.id.matches(Regex("[0-9]+")) && loan.cardId.matches(Regex("[A-Za-z0-9_-]+")))
        require(jobId.matches(Regex("[a-f0-9-]{36}")))
        require(loan.libraryKey?.matches(LibbyLibrary.KEY) == true)
        expire()
        expiry.schedule(object : TimerTask() { override fun run() { expire() } }, REQUEST_TTL + 1)
        return UUID.randomUUID().toString().also { requests[it] = Request(loan, jobId, System.currentTimeMillis()) }
    }
    @Synchronized fun request(id: String): Request? = requests[id]?.takeIf { System.currentTimeMillis() - it.createdAt in 0..REQUEST_TTL }
    @Synchronized fun close(id: String) { requests.remove(id) }
    @Synchronized fun stage(request: Request, web: HttpUrl, plan: LibbyAudioPlan, cookies: Map<String, String>) {
        check(plan.parts.isNotEmpty() && plan.parts.all { mediaHost(it.url, web) })
        audio[request.loan.cardId to request.loan.id] = Audio(request.loan, request.jobId, web, plan, cookies, System.currentTimeMillis())
        expiry.schedule(object : TimerTask() { override fun run() { expire() } }, AUDIO_TTL + 1)
    }
    private fun loanCurrent(loan: LibbyLoan, now: Long = System.currentTimeMillis()) =
        loan.dueAtEpochMs == null || loan.dueAtEpochMs > now

    /** Admission proof only; consumption still rechecks the freshly synced loan and edition. */
    @Synchronized fun hasPreparedForJob(jobId: String, cardId: String, titleId: String): Boolean {
        expire()
        fun matches(loan: LibbyLoan) = loan.cardId == cardId && loan.id == titleId && loanCurrent(loan)
        return stagedParts[jobId]?.let { matches(it.loan) } == true ||
            audio[cardId to titleId]?.let { it.jobId == jobId && matches(it.loan) } == true
    }

    @Synchronized fun consume(loan: LibbyLoan, jobId: String? = null): Audio? {
        val key = loan.cardId to loan.id
        val saved = audio[key] ?: return null
        if (jobId != null && saved.jobId != jobId) return null
        audio.remove(key)
        if (System.currentTimeMillis() - saved.createdAt !in 0..AUDIO_TTL || !sameLoan(saved.loan, loan) || !loanCurrent(loan)) return null
        return saved
    }
    fun playerHost(url: HttpUrl) = shelfHost(url)
    /** The per-loan media shelf; Libby moved its banks from the app shelf domain to libbyshelf.com. */
    fun shelfHost(url: HttpUrl) = url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443 &&
        (url.host.endsWith(".listen.libbyapp.com") || url.host.endsWith(".listen.libbyshelf.com") || url.host.endsWith(".listen.overdrive.com"))
    fun mediaHost(url: HttpUrl, player: HttpUrl) = url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443 &&
        (url.host == player.host || url.host == "audioclips.cdn.overdrive.com" || url.host.endsWith(".cdn.overdrive.com"))
    fun sameObservedPart(actual: HttpUrl, expected: HttpUrl, player: HttpUrl): Boolean {
        if (!mediaHost(actual, player)) return false
        return if (actual.host == player.host) actual.encodedPath == expected.encodedPath
        else actual.pathSegments.lastOrNull()?.takeIf { it.isNotBlank() } == expected.pathSegments.lastOrNull()
    }
    private fun normalizedTitle(title: String) = title.trim().replace(Regex("\\s+"), " ").lowercase()

    /** Missing native loan proof is a stop, never a title-only match. Raw snapshot never reaches logs/storage. */
    fun parse(snapshot: JSONObject, expected: LibbyLoan, actualPage: HttpUrl): Pair<HttpUrl, LibbyAudioPlan> {
        if (!playerHost(actualPage)) throw IOException("Open this audiobook in Libby's official player first.")
        val web = snapshot.optString("page").toHttpUrlOrNull()?.takeIf(::playerHost)
            ?: throw IOException("Open this audiobook in Libby's official player first.")
        check(web.scheme == actualPage.scheme && web.host == actualPage.host && web.port == actualPage.port) { "The player document changed while preparing audio." }
        val nativeEdition = normalizeLibbyReserveId(expected.reserveId)
        val playerEdition = normalizeLibbyReserveId(snapshot.optString("reserveId"))
        val editionMatches = nativeEdition != null && nativeEdition == playerEdition
        val explicitLoanMatches = snapshot.optString("titleId") == expected.id && snapshot.optString("loanKey") == "${expected.cardId}-${expected.id}"
        check(editionMatches || explicitLoanMatches) { "The official player has not confirmed this loan's audiobook edition." }
        check(snapshot.optString("titleId").let { it.isBlank() || it == expected.id } &&
            snapshot.optString("loanKey").let { it.isBlank() || it == "${expected.cardId}-${expected.id}" }) { "The player is showing another loan." }
        check(normalizedTitle(snapshot.optString("title")) == normalizedTitle(expected.title)) { "This player is showing a different audiobook." }
        val book = snapshot.getJSONObject("book")
        val plan = LibbyProtocol.audio(book, web)
        val positions = book.getJSONArray("spine").let { array -> (0 until array.length()).map { array.getJSONObject(it).getInt("-odread-spine-position") } }
        check(positions.distinct().size == positions.size && positions.sorted() == (0 until positions.size).toList()) { "The player did not provide a complete ordered file list." }
        check(plan.parts.map { it.url.encodedPath }.distinct().size == plan.parts.size) { "The player returned duplicate audio files." }
        return web to plan
    }
}
