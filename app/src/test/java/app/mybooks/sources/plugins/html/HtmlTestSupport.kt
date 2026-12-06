package app.mybooks.sources.plugins.html

import app.mybooks.sources.auth.SecretStore
import java.io.File

class HtmlMemorySecrets : SecretStore {
    val map = HashMap<String, String>()
    override fun read(key: String) = map[key]
    override fun write(key: String, value: String) { map[key] = value }
    override fun delete(key: String) { map.remove(key) }
}

/** Transport double: records every request (URL, headers, form) and answers from [handler]. */
class FakeSite(private val handler: (HtmlRequest) -> HtmlResponse) : HtmlHttpClient {
    val requests = mutableListOf<HtmlRequest>()
    override suspend fun execute(request: HtmlRequest): HtmlResponse {
        synchronized(requests) { requests += request }
        return handler(request)
    }

    fun path(r: HtmlRequest) = r.url.encodedPath + (r.url.encodedQuery?.let { "?$it" } ?: "")
    fun to(host: String) = requests.filter { it.url.host == host }
}

fun example(name: String): String {
    val dir = listOf("examples/sources", "../examples/sources").map(::File).first { it.isDirectory }
    return File(dir, name).readText()
}

fun abbPackage() = HtmlSourcePackage.parse(example("audiobookbay.source.json"))

fun html(body: String, vararg cookies: String) = HtmlResponse(200, body, setCookies = cookies.toList())

fun redirect(to: String, status: Int = 302, vararg cookies: String) = HtmlResponse(status, location = to, setCookies = cookies.toList())

/** A scripted audiobookbay.lu built from the repository's real-page fixtures. */
class AbbSite {
    var password = "hunter2"
    var loginPage = AbbFixtures.LOGIN
    var challengeOnPost = false
    var dashboardOverride: String? = null
    val site = FakeSite { route(it) }

    private fun signedIn(r: HtmlRequest) = r.headers["Cookie"]?.contains("abbsess=good") == true

    private fun route(r: HtmlRequest): HtmlResponse {
        val path = r.url.encodedPath
        val query = r.url.encodedQuery.orEmpty()
        if (r.url.host == "www.audiobookbay.lu") return redirect("https://audiobookbay.lu" + path + (if (query.isEmpty()) "" else "?$query"), 301, "PHPSESSID=wwwonly; path=/")
        check(r.url.host == "audiobookbay.lu") { "unexpected host ${r.url.host}" }
        val anon = "PHPSESSID=anon1; path=/; domain=audiobookbay.lu; Secure; HttpOnly; SameSite=None"
        return when {
            path == "/member/login.php" && !r.isPost -> html(loginPage, anon)
            path == "/member/login.php" && r.isPost -> {
                val form = r.form!!.toMap()
                when {
                    challengeOnPost -> html(AbbFixtures.LOGIN.replace("<table>", "<div class=\"g-recaptcha\"></div><table>"))
                    form["username"] == "bob" && form["password"] == password ->
                        redirect("https://audiobookbay.lu/", 302, "abbsess=good; path=/; HttpOnly")
                    else -> html(AbbFixtures.LOGIN.replace("<div class=\"entry\" style=\"text-align:left;\">", "<div class=\"entry\"><p class=\"warning\">Invalid username or password</p>"))
                }
            }
            path == "/" && query.startsWith("s=") -> html(if ("zzq" in query) AbbFixtures.NOT_FOUND else AbbFixtures.SEARCH)
            path == "/" -> html(AbbFixtures.HOME_ANON) // static public header, even when signed in
            path.startsWith("/member/users") -> html(dashboardOverride ?: if (signedIn(r)) AbbFixtures.DASHBOARD_SIGNED_IN else AbbFixtures.META_REFRESH_ANON)
            path.startsWith("/abss/") -> html(AbbFixtures.DETAIL)
            path == "/member/logout.php" -> redirect("https://audiobookbay.lu/")
            else -> HtmlResponse(404)
        }
    }
}
