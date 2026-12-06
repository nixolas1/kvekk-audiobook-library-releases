package app.mybooks.sources.hoopla

import android.content.Context
import app.mybooks.sources.SourceException
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Secret-store-backed Hoopla session manager. Passwords exist strictly in memory during [signIn];
 * bearer token and user/patron identifiers live in [AndroidSecretStore] under [KEY].
 */
internal class HooplaAccount internal constructor(
    private val secrets: SecretStore,
    private val client: HooplaClient = HooplaClient(),
    private val metadataStore: HooplaMetadataStore? = null,
) {
    private val mutex = Mutex()
    private val generation = AtomicLong()
    private val invalidationListeners = CopyOnWriteArrayList<() -> Unit>()

    fun addInvalidationListener(listener: () -> Unit) {
        invalidationListeners += listener
    }

    fun sessionGeneration(): Long = generation.get()

    fun session(): HooplaAccountSession? {
        val raw = synchronized(generation) { secrets.read(KEY) } ?: return null
        return decodeSession(raw)
    }

    fun isSignedIn(): Boolean = session() != null

    fun disconnect() {
        synchronized(generation) {
            generation.incrementAndGet()
            secrets.delete(KEY)
            metadataStore?.clear()
        }
        invalidationListeners.forEach { runCatching { it() } }
    }

    suspend fun signIn(email: String, password: String): HooplaAccountSession = mutex.withLock {
        val epoch = generation.get()
        val cleanEmail = email.trim()
        require(cleanEmail.isNotEmpty() && password.isNotEmpty()) { "Enter your Hoopla email and password." }
        val token = client.signIn(cleanEmail, password)
        currentCoroutineContext().ensureActive()
        val user = client.user(token)
        currentCoroutineContext().ensureActive()
        require(user.patrons.isNotEmpty()) { "No active library card was found on this Hoopla account." }
        val session = HooplaAccountSession(
            token = token,
            userId = user.userId,
            email = user.email ?: cleanEmail,
            patrons = user.patrons,
            activePatronId = user.patrons.first().id,
            deviceId = UUID.randomUUID().toString(),
        )
        synchronized(generation) {
            check(epoch == generation.get()) { "Hoopla sign-in was cancelled." }
            secrets.write(KEY, encodeSession(session))
            metadataStore?.clear()
            generation.incrementAndGet()
        }
        invalidationListeners.forEach { runCatching { it() } }
        session
    }

    suspend fun selectPatron(patronId: String): HooplaAccountSession = mutex.withLock {
        val cleanId = patronId.trim()
        require(HooplaIds.isValidSafeId(cleanId)) { "Choose a valid Hoopla library card." }
        val updated = synchronized(generation) {
            val current = session() ?: throw SourceException.AuthRequired(401)
            require(current.patrons.any { it.id == cleanId }) { "Selected library card is not on this Hoopla account." }
            val next = current.copy(activePatronId = cleanId)
            secrets.write(KEY, encodeSession(next))
            metadataStore?.clear()
            generation.incrementAndGet()
            next
        }
        invalidationListeners.forEach { runCatching { it() } }
        updated
    }

    suspend fun currentlyBorrowed(): HooplaCurrentlyBorrowedResponse = withSession { active ->
        client.currentlyBorrowed(active.token, patronId = active.activePatronId)
    }

    suspend fun titleDetail(titleId: String): HooplaTitle = withSession { active ->
        client.titleDetail(titleId, token = active.token, patronId = active.activePatronId)
    }

    suspend fun borrowTitle(titleId: String): HooplaCirculation? = withSession { active ->
        client.borrowTitle(active.token, active.userId, active.activePatronId, titleId)
    }

    suspend fun renewTitle(titleId: String): HooplaCirculation? = withSession { active ->
        client.renewTitle(active.token, active.userId, active.activePatronId, titleId)
    }

    suspend fun returnTitle(titleId: String) = withSession { active ->
        client.returnTitle(active.token, active.userId, active.activePatronId, titleId)
    }

    suspend fun upfrontAuthToken(mediaKey: String, circulationId: String, patronId: String? = null): String =
        withSession { active ->
            client.upfrontAuthToken(
                token = active.token,
                mediaKey = mediaKey,
                deviceId = active.deviceId,
                circulationId = circulationId,
                patronId = patronId ?: active.activePatronId,
            )
        }

    private suspend fun <T> withSession(block: suspend (HooplaAccountSession) -> T): T {
        val (epoch, active) = synchronized(generation) {
            generation.get() to (session() ?: throw SourceException.AuthRequired(401))
        }
        val result = block(active)
        currentCoroutineContext().ensureActive()
        check(epoch == generation.get()) { "Hoopla account changed. Try again." }
        return result
    }

    companion object {
        const val KEY = "hoopla.account.v1"

        internal fun encodeSession(session: HooplaAccountSession): String = JSONObject().apply {
            put("v", 1)
            put("token", session.token)
            put("userId", session.userId)
            session.email?.let { put("email", it) }
            put("activePatronId", session.activePatronId)
            put("deviceId", session.deviceId)
            put("patrons", JSONArray().apply {
                session.patrons.forEach { patron ->
                    put(JSONObject().apply {
                        put("id", patron.id)
                        patron.libraryId?.let { put("libraryId", it) }
                        put("libraryName", patron.libraryName)
                    })
                }
            })
        }.toString()

        internal fun decodeSession(raw: String): HooplaAccountSession? = runCatching {
            val obj = JSONObject(raw)
            val token = obj.optCleanString("token")?.takeIf { it.length <= 16384 && it.none(Char::isISOControl) }
                ?: return null
            val userId = obj.optCleanString("userId")?.takeIf { HooplaIds.isValidSafeId(it) } ?: return null
            val email = obj.optCleanString("email")
            val deviceId = obj.optCleanString("deviceId")?.takeIf { HooplaIds.isValidSafeId(it) }
                ?: UUID.randomUUID().toString()
            val patronsArr = obj.optJSONArray("patrons") ?: return null
            val patrons = buildList {
                for (i in 0 until patronsArr.length()) {
                    val p = patronsArr.optJSONObject(i) ?: continue
                    val id = p.optCleanString("id")?.takeIf { HooplaIds.isValidSafeId(it) } ?: continue
                    add(
                        HooplaPatron(
                            id = id,
                            libraryId = p.optCleanString("libraryId"),
                            libraryName = p.optCleanString("libraryName") ?: "Public Library",
                        ),
                    )
                }
            }
            if (patrons.isEmpty()) return null
            val activePatronId = obj.optCleanString("activePatronId")
                ?.takeIf { candidate -> patrons.any { it.id == candidate } }
                ?: patrons.first().id
            HooplaAccountSession(
                token = token,
                userId = userId,
                email = email,
                patrons = patrons,
                activePatronId = activePatronId,
                deviceId = deviceId,
            )
        }.getOrNull()

        @Volatile
        private var instance: HooplaAccount? = null

        fun get(context: Context): HooplaAccount = instance ?: synchronized(this) {
            instance ?: HooplaAccount(
                secrets = AndroidSecretStore(context.applicationContext),
                client = HooplaClient(),
                metadataStore = HooplaMetadataStore(context.applicationContext),
            ).also { instance = it }
        }
    }
}
