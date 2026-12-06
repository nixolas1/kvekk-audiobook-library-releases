# HTML source plugins (`declarative-html`)

Package `app.mybooks.sources.plugins.html`. A generic runtime that turns a **JSON manifest** (CSS selectors, attribute/text reads,
bounded static transforms) into a `CatalogSource` that can search a server-rendered HTML site, resolve a detail page to a torrent
`AcquisitionPlan`, and sign in through the site's own HTML form. There is **no per-site code**: AudiobookBay is
`examples/sources/audiobookbay.source.json`, and `HtmlGenericSiteTest` drives a second, differently shaped site from another config.

Manifest header: `protocolVersion: 1`, `execution: "declarative-html"`, capabilities from
`catalog.search`, `acquisition.resolve`, `account.sign-in`. It is parsed by `HtmlSourcePackage.parse(json)`, independent of
`SourcePackage` (which rejects this execution type).

## Public API

```kotlin
class HtmlSourcePackage private constructor(...) {
    val id; val name; val description; val version; val domains: List<String>; val baseUrl: HttpUrl
    val capabilities: List<String>; val coverPolicy: CoverPolicy
    val info: SourceInfo            // builtIn = false
    val permissions: SourcePermissions   // domains + capabilities, for the install preview
    companion object { fun parse(json: String): HtmlSourcePackage }   // throws SourceException.InvalidPackage / ProtectedSource
}

class HtmlCatalogSource(
    pkg: HtmlSourcePackage,
    secretStore: SecretStore,
    client: HtmlHttpClient = OkHttpHtmlClient(),
    clock: () -> Long = System::currentTimeMillis,
) : CatalogSource {
    constructor(pkg: HtmlSourcePackage, secretStore: SecretStore, okHttp: OkHttpClient)
    override val info: SourceInfo
    override val permissions: SourcePermissions
    override suspend fun search(query: String): List<CatalogBook>
    suspend fun resolve(book: CatalogBook): AcquisitionPlan     // Ready(Torrent) | Unavailable
    suspend fun login(username: String, password: String)       // throws HtmlLoginException; SourceException.Unsupported if no sign-in
    suspend fun logout()                                        // no-op without sign-in; always clears locally
    fun isAuthenticated(): Boolean
    val lastVerificationSummary: String?                        // safe flags/counts of the last protected-page check
}

class HtmlLoginException(val reason: Reason, message: String, cause: Throwable? = null, val diagnostics: String? = null) : Exception
    // Reason: INVALID_INPUT, INVALID_CREDENTIALS, CHALLENGE_REQUIRED, NOT_VERIFIED, FORM_CHANGED   (same names as AbbLoginException)

fun interface HtmlHttpClient { suspend fun execute(request: HtmlRequest): HtmlResponse }   // test seam; no redirects/cookies/logging
class OkHttpHtmlClient(client: OkHttpClient = OkHttpClient(), maxBytes: Long = 3 MiB) : HtmlHttpClient
```

Transport errors use the existing `SourceException` (`Network`, `RateLimited`, `AuthRequired`, `BadStatus`, `SourceChanged`).

## Manifest

```jsonc
{
  "id": "…", "name": "…", "description": "…", "version": "1.0.0",
  "protocolVersion": 1, "execution": "declarative-html",
  "capabilities": ["catalog.search", "acquisition.resolve", "account.sign-in"],
  "domains": ["example.org"],             // every request and redirect target must be https on one of these (max 8)
  "baseUrl": "https://example.org/",       // an origin
  "coverPolicy": "declared" | "any-https", // "any-https" = any public https host, as the compiled ABB source always allowed
  "bookPath": { "prefix": "/abss/", "suffix": "/", "maxSegment": 300 },   // the only accepted book ids (see below)
  "search":  { "url": "https://example.org/?s={query}", "lowercaseQuery": true, "queryEncoding": "plus|percent",
               "recognize": "<selector>",     // page layout check; absent → SourceChanged
               "loginRequired": "<selector>", // present → AuthRequired
               "item": "<selector>", "maxResults": 50,
               "fields": { "id", "title", "author", "description", "cover", "series", "tags", "sizeBytes" } },
  "detail":  { "recognize", "title", "loginRequired", "magnet": "<selector>",
               "table": { "rows", "label", "value" }, "infoHashLabels": [..], "trackerLabels": [..],
               "trackerSchemes": ["http","https","udp"], "maxTrackers": 12 },
  "authentication": { "type": "html-form", … }   // below
}
```

**Field spec** (every `fields.*`, `detail.title`): a selector string, or
`{ selector, attr, text: "text|own|raw", pick: "first|last|all", transforms: [...], fallbacks: [spec], parts: [spec], join }`.
No `selector` ⇒ the scope element itself. `raw` text keeps `<br>` as `\n` and `&nbsp;` as U+00A0 so labels can be split on them.
`parts` are concatenated, `join` collapses to one string.

**Transforms** (static, ≤ 8 per field, literals ≤ 120 chars; no code, no regex): `trim`, `lowercase`, `prefix`, `suffix`, `replace`,
`stripPrefix`, `stripSuffix`, `between{start,end}`, `splitFirst|splitLast{separator, part: before|after}` (the bounded
`Title - Author` rule), `split{separators}`, `maxLength`, `sizeToBytes` (`7.42 GBs` → bytes).

**Selector bounds** (checked at install by compiling with jsoup): ≤ 512 chars, no control characters, no `[attr~=regex]` and no
`:matches*` pseudo-selectors (user-supplied regex is where catastrophic backtracking comes from), ≤ 2 `:has(`, ≤ 3 `:not(`.
Packages ≤ 64 KB; pages ≤ 3 MiB; ≤ 200 elements read per selector; ≤ 50 results.

**Book ids** are always the book's URL path on `baseUrl` (`/abss/<slug>/`). A link is accepted only if it is https, on a declared
domain, default port, no userinfo/query/fragment, and the path is `prefix + segment + suffix` where the segment uses a fixed URL
path character set (no `/`, no `..`, no `%2e`, `%2f`, `%5c`). `resolve` re-validates the stored id, so a tampered id never causes
a request.

**Resolve** reads only: an explicit `magnet:` link (`detail.magnet`) and/or a table row whose label is in `infoHashLabels` (40-hex)
plus `trackerLabels` rows (scheme filtered, ≤ 200 chars, ≤ `maxTrackers`). A magnet and a table hash that disagree → `Unavailable`.
The final magnet is checked with `AcquisitionPlanner.validateReference(…, "torrent", …)`/`magnetInfoHash`. Direct-download, "secured
download" and other ad links are never selected, so nothing but a torrent can come out. `Unavailable` suggests signing in only when
the source has `account.sign-in` and the user is signed out.

### `authentication` (`type: "html-form"`)

```jsonc
"cookieHosts": ["audiobookbay.lu"],   // subset of domains; the ONLY hosts that get cookies or credentials
"loginUrl": "https://…/member/login.php",
"form": { "selector": "form:has(input[type=password][name])", "username": "<selector>",
          "password": "input[type=password][name]", "hidden": "input[type=hidden][name]", "imageSubmit": "input[type=image][name]" },
"challenge": { "markers": ["g-recaptcha", …], "noticeSelector": "…", "noticeWords": ["captcha", …] },
"verify": { "url": "https://…/member/users/",             // a PROTECTED page
            "loginHints": ["/member/login", "takelogin"],  // literal substrings
            "loginForms": ["form:has(input[type=password]):has(input[name=username])", …],
            "authenticated": [ {"selector": "a[href*='logout']", "minCount": 1},
                               {"textAny": ["ratio","inbox"], "minMatches": 2},
                               {"all": [rule, rule]} ] },  // any rule true ⇒ positive evidence
"logout": { "linkSelector": "a[href*='logout']" }, "recheckSeconds": 300
```

Flow (`HtmlCatalogSource.login`): GET `loginUrl` → find the form (first form with a named password input), echo hidden inputs, send
`<imageSubmit>.x/.y=1` for a named image button → POST once (credentials never kept) → if the reply asks for a CAPTCHA
(`CHALLENGE_REQUIRED`) or still shows a login form (`INVALID_CREDENTIALS`) stop → **independent GET of `verify.url`** classified as
authenticated / anonymous / unknown. Anonymous = HTTP 401/403, final URL path containing a login hint, a `<meta refresh>` whose target
contains one, an inline `location = '…hint'` script, or a login form. Authenticated needs positive evidence from a rule; absence of
login evidence is `unknown` and never success (`NOT_VERIFIED`, with a `diagnostics` string of flags/counts/path only). Only then are
cookies persisted. The static public header (`Login` even when signed in) is never consulted.

Gotchas learnt from audiobookbay.lu and handled: `www.audiobookbay.lu` 301s to the apex (declared domain, followed, but gets no
cookies); every response sets a `PHPSESSID` that the login POST needs; the submit is an unnamed `<input type=image>`; the anonymous
protected page is a bare `<meta http-equiv=refresh>` to the login page (not an HTTP redirect); a legacy server may emit `http://`
hops (same declared host on port 80 is upgraded before any request); the public header is static.

## Security properties (tested)

- https only; fixed declared domains; redirects are manual, ≤ 5; a target outside the domains is refused **before** a request.
- Cookies exist only for `cookieHosts`, are attached only to requests for those hosts and are never stored from other hosts.
  `OkHttp`'s own jar, redirects and authenticators are disabled in `OkHttpHtmlClient`.
- The login form action must be https on a cookie host or sign-in stops with `FORM_CHANGED` before any credentials are sent.
  A POST body is re-sent only on a 307/308 to the identical origin; 301/302/303 become body-less GETs; anything else is refused.
- Nothing is persisted until the protected page confirms the session; failures clear the session. The password is not stored.
- No logging anywhere. `HtmlRequest.toString()` omits form and cookies. Errors/diagnostics never contain credentials, cookies,
  HTML, tokens or query strings.
- The secret key is always `"<id>.session"` (no manifest knob), so a plugin cannot read another provider's secrets; ids `audible`,
  `audible.owned`, `audiobookdb` are rejected.

## AudiobookBay plugin and migration

`examples/sources/audiobookbay.source.json`: id `audiobookbay`, domains `audiobookbay.lu` and `www.audiobookbay.lu` (the only mirror
the code ever referenced is the canonical `www` redirect), cookie host `audiobookbay.lu` only, `coverPolicy: any-https`.
Verified read-only against the live site on 16 Oct 2026 (search + detail: 8–9 cards with title/author/tags/size/cover, detail →
40-hex hash + 9–12 trackers → `Ready(Torrent)`); no account was touched.

The registry installs this manifest once and uses the generic HTML runtime. The former native ABB adapter has been removed; its relevant fixtures and regression coverage now exercise the plugin runtime.

Source ID `audiobookbay`, book IDs `/abss/<slug>/`, and locators `audiobookbay:/abss/<slug>/` remain stable. The secret key remains `audiobookbay.session`. Old `{verified,cookies:[{n,v,e}]}` sessions migrate only for that exact ID and the former cookie host `audiobookbay.lu`. New sessions also store `h`, the allowed cookie-host set; mismatched origins invalidate the session. These are session-migration rules, not site-specific parsing logic.

`SourceRegistry` dispatches by `execution`, exposes password sign-in for plugins declaring `account.sign-in`, and resolves through `acquisition.resolve`. Removal signs out. A changed authentication/domain boundary drops the old account. Install previews parse permissions without constructing a source session. Included plugins seed once; removal persists, and updates require an explicit reinstall from a catalog.

## Tests

`app/src/test/java/app/mybooks/sources/plugins/html/`: `HtmlSourcePackageTest` (manifest validation, regex/selector bounds, domain and
cookie-host rules, book-path rule), `HtmlAudiobookBayPluginTest` (the repository's real-page ABB fixtures through a scripted
transport: cards, size/tags/description, magnet from hash + trackers, explicit magnet agreement, ad links, login success / wrong
password / unverified / meta-refresh / HTTP redirect / CAPTCHA before and after POST, foreign and `www` form actions, off-origin and
307 redirects, www canonical hop without cookies, legacy session blob load and rewrite, stale/unknown/rate-limited rechecks, logout),
`HtmlGenericSiteTest` (a different site: different domain, selectors, percent encoding, CSRF hidden field, 303 after POST,
verification by a signed-in link, base32 magnet, scheme-filtered trackers, plugin without sign-in).
`AbbFixtures` lives beside the HTML runtime tests. The native ABB adapter and its superseded tests have been removed.