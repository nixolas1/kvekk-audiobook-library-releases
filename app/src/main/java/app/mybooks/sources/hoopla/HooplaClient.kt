package app.mybooks.sources.hoopla

import app.mybooks.sources.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Network & protocol client for Hoopla Digital GraphQL, Patron Core REST, and upfront Castlabs auth. */
internal class HooplaClient internal constructor(
    client: OkHttpClient = defaultOkHttpClient(),
    private val gatewayBaseUrl: HttpUrl = DEFAULT_GATEWAY_URL,
    private val allowCustomGatewayForTests: Boolean = false,
) {
    constructor(client: OkHttpClient = defaultOkHttpClient()) : this(client, DEFAULT_GATEWAY_URL, false)

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    init {
        validateGatewayBase(gatewayBaseUrl)
    }

    private fun validateGatewayBase(url: HttpUrl) {
        if (allowCustomGatewayForTests) {
            require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) {
                "Invalid Hoopla gateway URL."
            }
            return
        }
        require(
            url.isHttps &&
                url.host == OFFICIAL_GATEWAY_HOST &&
                url.port == 443 &&
                url.username.isEmpty() &&
                url.password.isEmpty() &&
                url.fragment == null,
        ) { "Unsupported Hoopla gateway host." }
    }

    private fun requireGatewayRequestUrl(url: HttpUrl) {
        if (allowCustomGatewayForTests) {
            require(url.scheme == gatewayBaseUrl.scheme && url.host == gatewayBaseUrl.host && url.port == gatewayBaseUrl.port &&
                url.username.isEmpty() && url.password.isEmpty()) {
                "Refusing request outside configured Hoopla test gateway."
            }
            return
        }
        require(
            url.isHttps &&
                url.host == OFFICIAL_GATEWAY_HOST &&
                url.port == 443 &&
                url.username.isEmpty() &&
                url.password.isEmpty(),
        ) { "Refusing request outside Hoopla official gateway." }
    }

    private fun gatewayUrl(vararg segments: String, queryParams: Map<String, String> = emptyMap()): HttpUrl {
        val builder = gatewayBaseUrl.newBuilder().query(null).fragment(null)
        segments.forEach { segment ->
            require(segment.isNotBlank() && '/' !in segment && segment != "." && segment != ".." && segment.none(Char::isISOControl)) {
                "Invalid Hoopla path segment."
            }
            builder.addPathSegment(segment)
        }
        queryParams.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().also(::requireGatewayRequestUrl)
    }

    suspend fun searchAudiobooks(
        query: String,
        page: Int = 1,
        pageSize: Int = 24,
        token: String? = null,
        patronId: String? = null,
    ): HooplaSearchResponse {
        require(query.isNotBlank()) { "Enter a search query." }
        require(page >= 1 && pageSize in 1..50) { "Invalid pagination." }
        val criteria = JSONObject()
            .put("q", query)
            .put("kindId", AUDIOBOOK_KIND_ID)
            .put("pagination", JSONObject().put("page", page).put("pageSize", pageSize))
        val variables = JSONObject().put("criteria", criteria)
        val data = executeGraphQl(SEARCH_AUDIOBOOKS_QUERY, variables, token, patronId)
        val searchObj = data.optJSONObject("search")
            ?: throw SourceException.SourceChanged("Hoopla search response is missing search data.")
        return parseSearchResponse(searchObj)
    }

    suspend fun genres(token: String? = null): List<HooplaGenre> {
        val data = executeGraphQl(GET_AUDIO_GENRES_QUERY, null, token)
        val array = data.optJSONArray("genres")
            ?: throw SourceException.SourceChanged("Hoopla genre response is missing genres.")
        require(array.length() <= 200) { "Hoopla returned too many genres." }
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optCleanString("id") ?: continue
                val name = obj.optCleanString("name") ?: continue
                if (HooplaIds.isValidSafeId(id)) add(HooplaGenre(id, name))
            }
        }
    }

    suspend fun browseGenre(
        genreId: String,
        page: Int = 1,
        pageSize: Int = 24,
        token: String? = null,
        patronId: String? = null,
    ): HooplaSearchResponse {
        require(HooplaIds.isValidSafeId(genreId)) { "Invalid Hoopla genre identifier." }
        require(page >= 1 && pageSize in 1..50) { "Invalid pagination." }
        val criteria = JSONObject()
            .put("kindId", AUDIOBOOK_KIND_ID)
            .put("genreId", genreId.trim())
            .put("pagination", JSONObject().put("page", page).put("pageSize", pageSize))
        val variables = JSONObject().put("criteria", criteria)
        val data = executeGraphQl(SEARCH_AUDIOBOOKS_QUERY, variables, token, patronId)
        val searchObj = data.optJSONObject("search")
            ?: throw SourceException.SourceChanged("Hoopla genre browse response is missing search data.")
        return parseSearchResponse(searchObj)
    }

    suspend fun titleDetail(titleId: String, token: String? = null, patronId: String? = null): HooplaTitle {
        val cleanId = titleId.trim()
        require(HooplaIds.isValidTitleId(cleanId)) { "Invalid Hoopla title identifier." }
        val variables = JSONObject().put("id", cleanId)
        val data = executeGraphQl(TITLE_DETAIL_QUERY, variables, token, patronId)
        val titleObj = data.optJSONObject("title")
            ?: throw SourceException.SourceChanged("Hoopla did not return details for this title.")
        val parsed = parseTitle(titleObj)
            ?: throw SourceException.SourceChanged("Hoopla returned an incomplete title record.")
        if (parsed.id != cleanId) {
            throw SourceException.SourceChanged("Hoopla returned a different title than requested.")
        }
        return parsed
    }

    suspend fun currentlyBorrowed(token: String, patronId: String? = null): HooplaCurrentlyBorrowedResponse {
        validateToken(token)
        val data = executeGraphQl(CURRENTLY_BORROWED_QUERY, null, token, patronId)
        val borrowedArr = data.optJSONArray("currentlyBorrowed")
            ?: throw SourceException.SourceChanged("Hoopla did not return borrowed titles.")
        require(borrowedArr.length() <= 500) { "Hoopla returned too many borrowed titles." }
        val borrowed = buildList {
            for (i in 0 until borrowedArr.length()) {
                val obj = borrowedArr.optJSONObject(i) ?: continue
                val title = parseTitle(obj) ?: continue
                if (title.kind != null && !title.kind.isAudiobook) continue
                title.toBorrowedBook()?.let(::add)
            }
        }
        val remaining = data.optJSONObject("remainingBorrows")?.let(::parseRemainingBorrows)
        return HooplaCurrentlyBorrowedResponse(borrowed = borrowed, remainingBorrows = remaining)
    }

    suspend fun signIn(email: String, password: String): String {
        val cleanEmail = email.trim()
        require(cleanEmail.isNotEmpty() && password.isNotEmpty()) { "Enter your Hoopla email and password." }
        val form = FormBody.Builder()
            .add("username", cleanEmail)
            .add("password", password)
            .build()
        val url = gatewayUrl("core", "tokens")
        val body = executeRest(url = url, method = "POST", body = form, token = null, patronId = null)
        return parseAuthTokenResponse(body)
    }

    suspend fun user(token: String, patronId: String? = null): HooplaUser {
        validateToken(token)
        val url = gatewayUrl("core", "users")
        val body = executeRest(url = url, method = "GET", body = null, token = token, patronId = patronId)
        return parseUserResponse(body)
    }

    suspend fun borrowTitle(token: String, userId: String, patronId: String, titleId: String): HooplaCirculation? {
        validateToken(token)
        val cleanUser = requireSafeSegment(userId, "user")
        val cleanPatron = requireSafeSegment(patronId, "patron")
        val cleanTitle = requireTitleSegment(titleId)
        val url = gatewayUrl(
            "core", "v2", "users", cleanUser, "patrons", cleanPatron, "borrowed-titles", cleanTitle,
            queryParams = mapOf("returnBorrowedTitles" to "true"),
        )
        val body = executeRest(url = url, method = "POST", body = EMPTY_BODY, token = token, patronId = cleanPatron)
        return parseOptionalCirculation(body, cleanPatron)
    }

    suspend fun renewTitle(token: String, userId: String, patronId: String, titleId: String): HooplaCirculation? {
        validateToken(token)
        val cleanUser = requireSafeSegment(userId, "user")
        val cleanPatron = requireSafeSegment(patronId, "patron")
        val cleanTitle = requireTitleSegment(titleId)
        val url = gatewayUrl(
            "core", "v2", "users", cleanUser, "patrons", cleanPatron, "borrowed-titles", cleanTitle, "renew",
        )
        val body = executeRest(url = url, method = "POST", body = EMPTY_BODY, token = token, patronId = cleanPatron)
        return parseOptionalCirculation(body, cleanPatron)
    }

    suspend fun returnTitle(token: String, userId: String, patronId: String, titleId: String) {
        validateToken(token)
        val cleanUser = requireSafeSegment(userId, "user")
        val cleanPatron = requireSafeSegment(patronId, "patron")
        val cleanTitle = requireTitleSegment(titleId)
        val url = gatewayUrl(
            "core", "users", cleanUser, "patrons", cleanPatron, "borrowed-titles", cleanTitle,
        )
        executeRest(url = url, method = "DELETE", body = null, token = token, patronId = cleanPatron)
    }

    suspend fun upfrontAuthToken(
        token: String,
        mediaKey: String,
        deviceId: String,
        circulationId: String,
        patronId: String? = null,
    ): String {
        validateToken(token)
        val cleanMediaKey = mediaKey.trim().also { require(HooplaIds.isValidMediaKey(it)) { "Invalid Hoopla media key." } }
        val cleanDeviceId = requireSafeSegment(deviceId, "device")
        val cleanCirculation = requireSafeSegment(circulationId, "circulation")
        val url = gatewayUrl("license", "castlabs", "upfront-auth-tokens", cleanMediaKey, cleanDeviceId, cleanCirculation)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
            .apply {
                patronId?.trim()?.takeIf { HooplaIds.isValidSafeId(it) }?.let { header("patron-id", it) }
            }
            .get()
            .build()
        val body = executeRequest(request)
        return parseUpfrontAuthToken(body)
    }

    private suspend fun executeGraphQl(query: String, variables: JSONObject?, token: String?, patronId: String? = null): JSONObject {
        token?.let(::validateToken)
        val payload = JSONObject().put("query", query)
        if (variables != null) payload.put("variables", variables)
        val url = gatewayUrl("graphql")
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Origin", HOOPLA_ORIGIN)
            .header("Referer", HOOPLA_REFERER)
            .header("binge-pass-external-enabled", "true")
            .header("binge-pass-internal-enabled", "true")
            .header("external-promos-enabled", "true")
            .header("traditional-manga-enabled", "true")
            .apply {
                if (token != null) header("Authorization", "Bearer $token")
                patronId?.trim()?.takeIf { HooplaIds.isValidSafeId(it) }?.let { header("patron-id", it) }
            }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val raw = executeRequest(request)
        val root = try {
            JSONObject(raw)
        } catch (error: Exception) {
            throw SourceException.SourceChanged("Hoopla returned malformed GraphQL data.", error)
        }
        val data = root.optJSONObject("data")
        val errors = root.optJSONArray("errors")
        if (data == null || (errors != null && errors.length() > 0 && isAllNullData(data))) {
            throw mapGraphQlError(errors)
        }
        return data
    }

    private suspend fun executeRest(
        url: HttpUrl,
        method: String,
        body: RequestBody?,
        token: String?,
        patronId: String?,
    ): String {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("app", "WWW")
            .header("ws-api", "2.1")
            .header("hoopla-version", HOOPLA_APP_VERSION)
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (patronId != null) builder.header("patron-id", patronId)
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(body ?: EMPTY_BODY)
            "DELETE" -> builder.delete(body)
            else -> error("Unsupported HTTP method $method")
        }
        return executeRequest(builder.build())
    }

    private suspend fun executeRequest(request: Request): String = withContext(Dispatchers.IO) {
        requireGatewayRequestUrl(request.url)
        val call = http.newCall(request)
        val response = try {
            suspendCancellableCoroutine<Response> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        cont.resumeWithException(SourceException.Network(e))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (cont.isActive) cont.resume(response) else response.close()
                    }
                })
            }
        } catch (error: SourceException) {
            throw error
        } catch (error: IOException) {
            throw SourceException.Network(error)
        }
        response.use { r ->
            if (!r.isSuccessful) {
                throw when (r.code) {
                    401, 403 -> SourceException.AuthRequired(r.code)
                    429 -> SourceException.RateLimited(r.header("Retry-After")?.trim()?.toIntOrNull())
                    else -> SourceException.BadStatus(r.code)
                }
            }
            val rb = r.body ?: return@use ""
            if (rb.contentLength() > MAX_RESPONSE_BYTES) {
                throw SourceException.SourceChanged("Hoopla response exceeded maximum size.")
            }
            try {
                readBounded(rb)
            } catch (error: IOException) {
                throw SourceException.Network(error)
            }
        }
    }

    private fun readBounded(rb: okhttp3.ResponseBody): String {
        val source = rb.source()
        val buf = okio.Buffer()
        while (buf.size <= MAX_RESPONSE_BYTES) {
            if (source.read(buf, 8192) == -1L) return buf.readUtf8()
        }
        throw SourceException.SourceChanged("Hoopla response exceeded maximum size.")
    }

    private fun isAllNullData(data: JSONObject): Boolean {
        val keys = data.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (data.opt(k) != null && data.opt(k) !== JSONObject.NULL) return false
        }
        return true
    }

    private fun mapGraphQlError(errors: JSONArray?): SourceException {
        if (errors != null) {
            for (i in 0 until errors.length()) {
                val err = errors.optJSONObject(i) ?: continue
                val msg = err.optCleanString("message").orEmpty()
                val code = err.optJSONObject("extensions")?.optCleanString("code").orEmpty()
                if (code.equals("UNAUTHENTICATED", true) ||
                    code.equals("FORBIDDEN", true) ||
                    msg.contains("unauthorized", ignoreCase = true) ||
                    msg.contains("unauthenticated", ignoreCase = true)
                ) {
                    return SourceException.AuthRequired(401)
                }
            }
        }
        return SourceException.SourceChanged("Hoopla returned an unexpected GraphQL response.")
    }

    companion object {
        const val OFFICIAL_GATEWAY_HOST = "patron-api-gateway.hoopladigital.com"
        val DEFAULT_GATEWAY_URL: HttpUrl = "https://$OFFICIAL_GATEWAY_HOST/".toHttpUrl()
        private const val HOOPLA_ORIGIN = "https://www.hoopladigital.com"
        private const val HOOPLA_REFERER = "https://www.hoopladigital.com/"
        private const val HOOPLA_APP_VERSION = "5.13.4"
        private const val AUDIOBOOK_KIND_ID = 8
        private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()

        internal const val SEARCH_AUDIOBOOKS_QUERY = """
            query SearchAudiobooks(${'$'}criteria: SearchCriteria!) {
              search(criteria: ${'$'}criteria) {
                found
                hits {
                  id title subtitle artKey status licenseType abridged releaseDate isbn seconds
                  kind { id name }
                  primaryArtist { name }
                  authors { name }
                  readers { name }
                  series { name }
                }
              }
            }
        """

        internal const val GET_AUDIO_GENRES_QUERY = """
            query GetAudioGenres {
              genres(criteria: { pagination: { page: 1, pageSize: 25 }, kindId: "8", audience: ANY, type: CAROUSEL }) { id name }
            }
        """

        internal const val TITLE_DETAIL_QUERY = """
            query TitleDetail(${'$'}id: ID!) {
              title(criteria: { id: ${'$'}id }) {
                id title subtitle synopsis artKey seconds abridged year releaseDate isbn licenseType status lendingMessage mediaKey
                kind { id name }
                primaryArtist { name }
                authors { name }
                readers { name }
                publisher { name }
                series { name }
                chapters { chapter title start duration ordinal }
                circulation { id borrowedDate dueDate isRenewable licenseType patron { id } }
              }
            }
        """

        internal const val CURRENTLY_BORROWED_QUERY = """
            query CurrentlyBorrowed {
              currentlyBorrowed(criteria: { pagination: { page: 1, pageSize: 50 }, audience: ANY }) {
                id title subtitle artKey seconds abridged releaseDate isbn licenseType status mediaKey
                kind { id name }
                primaryArtist { name }
                authors { name }
                readers { name }
                series { name }
                circulation { id borrowedDate dueDate isRenewable licenseType patron { id } }
              }
              remainingBorrows {
                borrowsRemaining borrowsRemainingMessage
                flexBorrowsRemaining flexBorrowsRemainingMessage
                instantBorrowsRemaining instantBorrowsRemainingMessage
              }
            }
        """

        private fun validateToken(token: String) {
            require(token.isNotBlank() && token.length <= 16384 && token.none(Char::isISOControl)) {
                "Invalid Hoopla session token."
            }
        }

        private fun requireSafeSegment(value: String, label: String): String {
            val clean = value.trim()
            require(HooplaIds.isValidSafeId(clean)) { "Invalid Hoopla $label identifier." }
            return clean
        }

        private fun requireTitleSegment(value: String): String {
            val clean = value.trim()
            require(HooplaIds.isValidTitleId(clean)) { "Invalid Hoopla title identifier." }
            return clean
        }

        internal fun parseAuthTokenResponse(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("<")) {
                throw SourceException.SourceChanged("Hoopla did not return a session token.")
            }
            val token = if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                    ?: throw SourceException.SourceChanged("Hoopla returned an invalid sign-in response.")
                listOf("token", "accessToken", "access_token").firstNotNullOfOrNull { obj.optCleanString(it) }
            } else if (trimmed.startsWith("\"")) {
                runCatching { JSONTokener(trimmed).nextValue() as? String }.getOrNull()?.trim()
            } else {
                trimmed
            }
            return token?.takeIf { it.isNotBlank() && it.length <= 16384 && it.none(Char::isISOControl) }
                ?: throw SourceException.SourceChanged("Hoopla did not return a valid session token.")
        }

        internal fun parseUpfrontAuthToken(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("<")) {
                throw SourceException.SourceChanged("Hoopla did not return a playback authorization token.")
            }
            val token = if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                    ?: throw SourceException.SourceChanged("Hoopla returned an invalid playback authorization response.")
                listOf("token", "authToken", "upfrontAuthToken", "data").firstNotNullOfOrNull { obj.optCleanString(it) }
            } else if (trimmed.startsWith("\"")) {
                runCatching { JSONTokener(trimmed).nextValue() as? String }.getOrNull()?.trim()
            } else {
                trimmed
            }
            return token?.takeIf { it.isNotBlank() && it.length <= 16384 && it.none(Char::isISOControl) }
                ?: throw SourceException.SourceChanged("Hoopla returned an empty playback authorization token.")
        }

        internal fun parseUserResponse(raw: String): HooplaUser {
            val trimmed = raw.trim()
            val root = try {
                when {
                    trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                    else -> JSONObject(trimmed).let { it.optJSONObject("user") ?: it }
                }
            } catch (error: Exception) {
                throw SourceException.SourceChanged("Hoopla returned an unsupported user response.", error)
            } ?: throw SourceException.SourceChanged("Hoopla user profile was empty.")

            val userId = (root.optCleanString("id") ?: root.optCleanString("userId"))
                ?.takeIf { HooplaIds.isValidSafeId(it) }
                ?: throw SourceException.SourceChanged("Hoopla user profile is missing a user ID.")
            val email = root.optCleanString("email")
            val patronsArr = root.optJSONArray("patrons") ?: JSONArray()
            val patrons = buildList {
                for (i in 0 until patronsArr.length()) {
                    val p = patronsArr.optJSONObject(i) ?: continue
                    val id = p.optCleanString("id")?.takeIf { HooplaIds.isValidSafeId(it) } ?: continue
                    val libraryObj = p.optJSONObject("library")
                    val libraryId = p.optCleanString("libraryId") ?: libraryObj?.optCleanString("id")
                    val libraryName = libraryObj?.optCleanString("name")
                        ?: p.optCleanString("libraryName")
                        ?: p.optCleanString("name")
                        ?: "Public Library"
                    add(HooplaPatron(id = id, libraryId = libraryId, libraryName = libraryName))
                }
            }
            return HooplaUser(userId = userId, email = email, patrons = patrons)
        }

        internal fun parseSearchResponse(searchObj: JSONObject): HooplaSearchResponse {
            val found = searchObj.optInt("found", 0).coerceAtLeast(0)
            val hits = searchObj.optJSONArray("hits")
                ?: throw SourceException.SourceChanged("Hoopla search response is missing hits.")
            require(hits.length() <= 200) { "Hoopla returned too many search hits." }
            val titles = buildList {
                for (i in 0 until hits.length()) {
                    val obj = hits.optJSONObject(i) ?: continue
                    val title = parseTitle(obj) ?: continue
                    if (title.kind != null && !title.kind.isAudiobook) continue
                    add(title)
                }
            }
            if (hits.length() > 0 && titles.isEmpty()) {
                // Allow empty result if all hits were filtered out by kind, otherwise check malformed items
                val hadAudiobooks = (0 until hits.length()).any { idx ->
                    val kindObj = hits.optJSONObject(idx)?.optJSONObject("kind")
                    kindObj == null || parseKind(kindObj)?.isAudiobook == true
                }
                if (hadAudiobooks) {
                    throw SourceException.SourceChanged("Hoopla search returned malformed audiobook records.")
                }
            }
            return HooplaSearchResponse(found = found, titles = titles)
        }

        internal fun parseTitle(obj: JSONObject): HooplaTitle? {
            val id = obj.optCleanString("id")?.takeIf { HooplaIds.isValidTitleId(it) } ?: return null
            val title = obj.optCleanString("title") ?: return null
            val kind = obj.optJSONObject("kind")?.let(::parseKind)
            val primaryArtist = obj.optJSONObject("primaryArtist")?.optCleanString("name")
            val authors = extractNames(obj, "authors").ifEmpty { listOfNotNull(primaryArtist) }
            val readers = extractNames(obj, "readers")
            val series = extractNames(obj, "series")
            val publisher = obj.optJSONObject("publisher")?.optCleanString("name") ?: obj.optCleanString("publisher")
            val chapters = parseChapters(obj.optJSONArray("chapters"))
            val circulation = obj.optJSONObject("circulation")?.let { parseCirculation(it, fallbackPatronId = null) }
            val seconds = optLongCompat(obj, "seconds").coerceAtLeast(0L)
            val year = obj.opt("year")?.takeUnless { it === JSONObject.NULL }?.toString()?.toIntOrNull()
            val mediaKey = obj.optCleanString("mediaKey")?.takeIf { HooplaIds.isValidMediaKey(it) }
            return HooplaTitle(
                id = id,
                title = title,
                subtitle = obj.optCleanString("subtitle"),
                synopsis = obj.optCleanString("synopsis"),
                artKey = obj.optCleanString("artKey")?.takeIf { HooplaIds.ART_KEY_REGEX.matches(it) },
                status = obj.optCleanString("status"),
                licenseType = obj.optCleanString("licenseType"),
                abridged = obj.optBoolean("abridged", false),
                releaseDate = obj.optCleanString("releaseDate"),
                year = year,
                isbn = obj.optCleanString("isbn"),
                durationSeconds = seconds,
                mediaKey = mediaKey,
                kind = kind,
                authors = authors,
                readers = readers,
                publisher = publisher,
                series = series,
                lendingMessage = obj.optCleanString("lendingMessage"),
                chapters = chapters,
                circulation = circulation,
            )
        }

        private fun parseKind(obj: JSONObject): HooplaKind? {
            val id = obj.optCleanString("id").orEmpty()
            val name = obj.optCleanString("name").orEmpty()
            if (id.isEmpty() && name.isEmpty()) return null
            return HooplaKind(id = id, name = name)
        }

        private fun extractNames(parent: JSONObject, key: String): List<String> {
            val raw = parent.opt(key) ?: return emptyList()
            return when (raw) {
                is JSONArray -> buildList {
                    for (i in 0 until raw.length()) {
                        val item = raw.opt(i) ?: continue
                        when (item) {
                            is JSONObject -> item.optCleanString("name")?.let(::add)
                            is String -> HooplaIds.cleanText(item)?.let(::add)
                        }
                    }
                }
                is JSONObject -> listOfNotNull(raw.optCleanString("name"))
                is String -> listOfNotNull(HooplaIds.cleanText(raw))
                else -> emptyList()
            }
        }

        private fun parseChapters(array: JSONArray?): List<HooplaChapter> {
            if (array == null) return emptyList()
            return buildList {
                for (i in 0 until minOf(array.length(), 5000)) {
                    val obj = array.optJSONObject(i) ?: continue
                    val start = optDoubleCompat(obj, "start").coerceAtLeast(0.0)
                    val duration = optDoubleCompat(obj, "duration").coerceAtLeast(0.0)
                    val ordinal = obj.optInt("ordinal", i)
                    val chapterLabel = obj.optCleanString("chapter")
                    val title = obj.optCleanString("title") ?: chapterLabel?.let { "Chapter $it" } ?: "Chapter ${i + 1}"
                    add(
                        HooplaChapter(
                            chapter = chapterLabel,
                            title = title,
                            startSeconds = start,
                            durationSeconds = duration,
                            ordinal = ordinal,
                        ),
                    )
                }
            }.sortedWith(compareBy<HooplaChapter> { it.ordinal }.thenBy { it.startSeconds })
        }

        private fun parseOptionalCirculation(raw: String, fallbackPatronId: String?): HooplaCirculation? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null
            val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            val target = root.optJSONObject("circulation") ?: root
            return parseCirculation(target, fallbackPatronId)
        }

        internal fun parseCirculation(obj: JSONObject, fallbackPatronId: String?): HooplaCirculation? {
            val id = (obj.optCleanString("id") ?: obj.optCleanString("circulationId"))
                ?.takeIf { HooplaIds.isValidSafeId(it) } ?: return null
            val patronId = obj.optJSONObject("patron")?.optCleanString("id")
                ?: obj.optCleanString("patronId")
                ?: fallbackPatronId
            return HooplaCirculation(
                id = id,
                borrowedDate = obj.optCleanString("borrowedDate"),
                dueDate = obj.optCleanString("dueDate"),
                isRenewable = obj.optBoolean("isRenewable", false),
                licenseType = obj.optCleanString("licenseType"),
                patronId = patronId?.takeIf { HooplaIds.isValidSafeId(it) },
            )
        }

        internal fun parseRemainingBorrows(obj: JSONObject): HooplaRemainingBorrows {
            fun optIntOrNull(key: String): Int? =
                obj.opt(key)?.takeUnless { it === JSONObject.NULL }?.toString()?.toIntOrNull()
            return HooplaRemainingBorrows(
                borrowsRemaining = optIntOrNull("borrowsRemaining"),
                borrowsRemainingMessage = obj.optCleanString("borrowsRemainingMessage"),
                flexBorrowsRemaining = optIntOrNull("flexBorrowsRemaining"),
                flexBorrowsRemainingMessage = obj.optCleanString("flexBorrowsRemainingMessage"),
                instantBorrowsRemaining = optIntOrNull("instantBorrowsRemaining"),
                instantBorrowsRemainingMessage = obj.optCleanString("instantBorrowsRemainingMessage"),
            )
        }

        private fun optLongCompat(obj: JSONObject, key: String): Long {
            val value = obj.opt(key) ?: return 0L
            if (value === JSONObject.NULL) return 0L
            return when (value) {
                is Number -> value.toLong()
                else -> value.toString().trim().toDoubleOrNull()?.toLong() ?: 0L
            }
        }

        private fun optDoubleCompat(obj: JSONObject, key: String): Double {
            val value = obj.opt(key) ?: return 0.0
            if (value === JSONObject.NULL) return 0.0
            return when (value) {
                is Number -> value.toDouble()
                else -> value.toString().trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            }
        }
    }
}

internal fun JSONObject.optCleanString(key: String): String? {
    val raw = opt(key)
    if (raw == null || raw === JSONObject.NULL) return null
    return HooplaIds.cleanText(raw.toString())
}
