# Creating a source addon

An addon is a JSON manifest that tells Kvekk which public HTTPS endpoint to search and how to read the answer. It contains no code. You can build and publish one in your own repository without modifying the Android app.

Accurate for app version 0.10.0 (`protocolVersion` 1). Exact field semantics live in [JSON runtime](declarative-plugins.md) and [HTML runtime](html-source-plugins.md); this page is the workflow and the limits. If the app and this page disagree, the app's installer (`SourcePackage.parse`, `Marketplace.parse`) wins.

## Decide what you can build

| Your source… | Build | Capabilities |
| --- | --- | --- |
| has a JSON search endpoint | `declarative-json` | `catalog.search` |
| also has a JSON per-item endpoint | add `details` block | `catalog.details` |
| serves audio files over HTTPS, listed as JSON | add `acquisition` `type: files` | `acquisition.resolve` |
| sells or lends titles on its own web page | add `acquisition` `type: external` (button label and URL) | `acquisition.resolve` |
| only has HTML pages and torrents | `declarative-html`, rare (server-rendered torrent index; sign-in via the site's own HTML form) | see HTML runtime |

The app does the downloading, torrent/TorBox work, playback and history. A manifest only discovers and resolves. Be honest about what a user gets: metadata only, a purchase page, a library loan or real downloads. Do not describe a store preview as a full audiobook.

### Needs a runtime change (cannot be an addon)

Sign-in or account sessions for JSON sources, API keys, custom request headers or POST bodies, pagination, regex or expressions, wildcard or IP domains, non-HTTPS or non-443 ports, DRM or protected content, more than 500 files per book, or any new acquisition type or capability. Stop and report the limitation; do not work around it. Changing the runtime is an app-source change and is outside an addon repository.

A supported HTML form-login manifest is still an add-on. A separate API-key/JWT service, protected protocol or cross-client progress workflow may instead need an app-compiled native adapter, subject to a scoped app change. Contributors with app-repository access should use the [native source extension guide](../../docs/architecture/source-plugins.md#native-source-extensions); that guide does not add capabilities to this JSON template or make Android code installable from a catalog. Report the missing capability and proposed listener outcome rather than embedding credentials, executable code or an undocumented request workaround in a manifest.

The steps and constraints below target the JSON template. HTML add-ons use the separate [HTML schema and form-login rules](html-source-plugins.md#authentication-type-html-form); those supported form sessions do not require an app change.

## Step by step

1. **Start from the template.** Copy [`templates/community-source/`](../templates/community-source/) into a new public repository. Every `example.org`, `replace-me` and `REPLACE ME` value is a placeholder.
2. **Inspect the real API first.** Run a few read-only searches (a known title, a short query, a title with no results). Save a *trimmed* real response to `fixtures/<stem>.search.json`, plus a details response if you use `details`. Remove keys, cookies and personal data. If the endpoint needs a key, header or sign-in, stop (see above).
3. **Write the package** `plugins/<stem>.source.json`:
   - `id` is stable and lowercase (`[a-z0-9][a-z0-9._-]{2,63}`); reverse-domain style (`com.acme.books`) avoids collisions. Never reuse an id for a different source.
   - `domains`: the exact public hosts you call, including image/CDN hosts for covers. Max 8.
   - `search.url`: `{query}` only after `?`; host must equal `baseUrl`'s host.
   - `search.resultsPath` and `search.fields`: map `id` and `title` at least; map only what the response has. Use `extract` for tag-style values, prices and availability text.
4. **Add the catalog entry** in `marketplace.json`: same `id`, `name`, `version`; a short truthful `description` (≤ 500), `kind` (for example `Metadata only`, `Purchase`, `Library loans`, `Free downloads`), up to 12 tags, `package` as `plugins/<file>`.
5. **Generate the checksum.** The SHA-256 covers the exact bytes of the package file. Any edit, even a newline, changes it:
   ```sh
   python3 -I check_addon.py --write-sha --strict   # from the template; writes sha256, fails on placeholders
   shasum -a 256 plugins/<stem>.source.json         # independent check (sha256sum on Linux)
   ```
6. **Validate** with `python3 -I check_addon.py` (0 errors). See *What validation proves* below.
7. **Host it** over public HTTPS (below), commit the catalog and package together.
8. **Preview and install** in the app, then run a real search.
9. **Update** by bumping `version` in package and catalog, regenerating the checksum, publishing, and reinstalling from the catalog in the app. Updates are never silent. A published version's bytes must not change.

## Constraints that cause most failures

| Item | Limit |
| --- | --- |
| Package size | ≤ 64 KB |
| Catalog size / entries | ≤ 256 KB / ≤ 200 |
| `domains` | 1..8, lowercase public DNS names, no wildcard, IP, port or `.local`-style suffix |
| Every URL | `https`, port 443, no credentials or fragment, host in `domains` (redirects too) |
| `name` | ≤ 60 characters; manifest `description` ≤ 300; catalog `description` ≤ 500; `kind` ≤ 60; tag ≤ 40 |
| `version` | `[0-9A-Za-z][0-9A-Za-z.+-]{0,31}` and equal in package and catalog |
| Package location | in the catalog's own host, path relative to the catalog URL |
| Cover/audio hosts | must be declared exactly; undeclared hosts are dropped |
| Requests | GET only, no headers, no body |
| `authentication` | `none` for JSON packages |

Bad individual records are skipped at run time, and a changed response shape produces a "source changed" error.

## Hosting without secrets

Serve `marketplace.json` and `plugins/` unchanged from GitHub Pages, a GitHub repository (bare URL = branch `main`), `raw.githubusercontent.com`, or any static HTTPS host. The app requires the catalog and packages to share a host. A private repository, a login-gated URL or a URL containing a token does not work, and must not be tried: the app never collects tokens. Commit no secrets, cookies or personal data anywhere in the repository. Publish catalog and package in one commit. If a checksum differs, compare the served package bytes against the catalog before installing; a stale host cache is one possible cause.

An optional install link for your web page:

```html
<a href="myaudiobooks://install?url=https%3A%2F%2Fgithub.com%2FOWNER%2FREPOSITORY">Add to Kvekk</a>
```

The link only prefills a preview; nothing is fetched or installed until the user confirms. Community catalogs are labelled Community; only the catalog bundled with the app is Official.

## What validation proves

- The template's `check_addon.py` and the repo's `validate_catalog.py` (the latter in this repository, which is currently private) check catalog structure, package size, checksum, id/version agreement and that every package is listed. `validate_catalog.py` does **not** validate manifest contents (capabilities, domains, URLs, fields).
- `check_addon.py` adds the main manifest rules and a fixture reachability check for `declarative-json`, and structure only for `declarative-html`. It is a subset of the installer, not a replacement, and makes no network request.
- Only the app's own install preview runs the real parser. Only a real search in the app proves the endpoint works today. Record which of these you ran.
- Fixtures show that your mapping matches a sample you saved, not that the live service still behaves that way or is permitted for your use.

## Contribution and licences

You own your addon repository and choose its licence. A manifest grants no rights to any provider's content, API or trademarks; follow each provider's terms and do not redistribute third-party content. Kvekk is licensed under GNU GPL v3.0 (with trademarks and brand artwork reserved under TRADEMARKS.md). Its source repository remains private until Google Play preparation is complete; standalone addon repositories work independently, and community catalogs are installed by users through a URL.

## Ready-to-paste agent prompt

Paste into a coding agent in an empty copy of `templates/community-source/`. Replace the bracketed parts.

```text
Create a Kvekk source addon for [SERVICE NAME] in this repository, using only its public, unauthenticated HTTPS API [API/ENDPOINT URL, or "find it"]. Read AGENTS.md and README.md first and follow them.

Do not modify any Android app code, build files or anything outside this repository. Do not add scripts, API keys, headers, sign-in, cookies or secrets. If the service needs any of those, or pagination, regexes or non-HTTPS hosts, stop and tell me a runtime change would be required instead of working around it.

Order of work:
1. Inspect the real API first: make a few read-only requests (a known title "[KNOWN TITLE]", a short query, a query with no results). Save trimmed real responses to fixtures/<stem>.search.json (and a details response if useful). Do not invent fields.
2. Decide the honest capabilities: metadata only, purchase link, library loan or real downloadable audio. Claim nothing the service does not provide, and do not copy price/size/narrator facts across different sources.
3. Write plugins/<stem>.source.json (declarative-json, protocolVersion 1) with the smallest correct set of capabilities and exact declared domains including cover hosts.
4. Update marketplace.json with a truthful description, kind and tags; use version 1.0.0 for the first release.
5. Run `python3 -I check_addon.py --write-sha --strict`, then `python3 -I check_addon.py`, and show the output. Replace every placeholder.
6. Report: files created, fixture request URLs and dates, the capabilities claimed and why, the exact validation output, and what remains unverified (for example, the in-app Preview/install and a live search in the app). Do not commit, push or publish.
```
