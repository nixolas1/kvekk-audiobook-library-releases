# Kvekk addon repository (template)

Copy this directory into a new, empty repository to publish your own source addon (a declarative JSON or HTML manifest) for Kvekk. Nothing here is a working service: every `example.org` host, the `com.example.replace-me` id, the `REPLACE ME` text and `fixtures/replace-me.search.json` are **placeholders** you must replace.

```
marketplace.json                    catalog: one entry per package, with its SHA-256
plugins/replace-me.source.json      the package (rename it, keep the .source.json ending)
fixtures/replace-me.search.json     a trimmed REAL sample API response (currently invented placeholder data)
check_addon.py                      standalone checker (standard library only, no network)
AGENTS.md                           rules for coding agents working in this repository
```

## Steps

1. Create a public repository and copy these files in. Rename `plugins/replace-me.source.json` and `fixtures/replace-me.search.json` to the same stem, for example `acme.source.json` and `acme.search.json`.
2. Inspect the real API first (`curl` a search for a title you know). Save a trimmed response as `fixtures/<stem>.search.json`. Do not include keys, cookies or personal data.
3. Edit the package: `id` (stable, lowercase, never reused for another source), `name`, honest `description`, `domains` (exact public hosts, max 8), `baseUrl`, `search.url` (`{query}` only after `?`), `search.resultsPath` and `search.fields` (at least `id` and `title`).
4. Add `catalog.details` (a `details` block) or `acquisition.resolve` (an `acquisition` block) only if the source really provides them. A capability and its block go together.
5. Edit `marketplace.json`: same `id`, `name`, `version` as the package; a short description, `kind` and tags. Keep `package` as `plugins/<file>`.
6. Run `python3 -I check_addon.py --write-sha --strict`. It updates `sha256` and fails while placeholders remain. Run it again without `--write-sha`; it must report 0 errors.
7. Commit, push, and serve the repository over public HTTPS (see below). Publish the catalog and package in the same commit.
8. In Kvekk, **Profile → Sources → Browse source marketplace → link button**, paste your repository URL and tap **Preview**. Check the domains and capabilities listed, install, and search for a title you know.

## Updating

Edit the package, **increase `version`** in both the package and the catalog entry, run `check_addon.py --write-sha`, push. Users reinstall from the catalog; installed addons never update silently. Do not reuse a version number for different bytes.

## Hosting

Anything static and public over HTTPS works. The app resolves package paths against the catalog URL and requires the package to be on the **same host** as the catalog. A GitHub repository URL uses branch `main`. GitHub Pages and `raw.githubusercontent.com` both work; if a checksum differs after publishing, compare the served package bytes to the catalog. Hosting caches can be stale; do not disable checksum checks. A private repository does not work. Never put tokens in URLs.

## Limits of the checker

`check_addon.py` mirrors the installer's main structural rules and checks your fixture reaches `resultsPath` and the `id`/`title` paths. It does **not** run the app's parser, evaluate `extract`/`acquisition` rules, check HTML selectors, or touch the network. Preview in the app is the real test. No release has been tested against your addon until you do that.

## Licence

You choose and state a licence for your own manifest and fixtures. Publishing a manifest grants no rights to any provider's content, API or trademarks; follow each provider's terms. Kvekk itself is licensed under GNU GPL v3.0 (with trademarks reserved separately).
