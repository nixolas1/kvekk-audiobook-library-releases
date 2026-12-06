# Working in this addon repository

This template targets unauthenticated JSON sources. The separate HTML runtime supports documented form-login sessions; consult its schema if explicitly asked to build an HTML add-on.

This repository publishes declarative source addons for Kvekk. An addon is JSON data, not code. You can create or change it without touching the Android app, and you must not try to.

## Hard rules

- Edit only `plugins/*.source.json`, `marketplace.json`, `fixtures/`, `README.md` and, if asked, `check_addon.py`.
- For this JSON template, no embedded executable code, regexes, headers, POST, pagination, sign-in, API keys, cookies or tokens in any manifest or fixture. If the source needs one, stop and report that a runtime change is required.
- No placeholders left behind: replace every `example.org`, `replace-me` and `REPLACE ME`.
- Never invent API fields. Every mapped path must come from a saved real response in `fixtures/`.
- Be honest in `description`, `kind` and capabilities. Metadata-only is `Metadata only`; a store link is a purchase, not a download; a library link is a loan.
- Source-specific facts (price, size, narrator, availability) stay with that source's records.
- Never grant or imply rights to third-party content. Do not copy provider text beyond short fixture samples needed for tests.

## Package rules (declarative-json, protocolVersion 1)

- Required: `id` (`[a-z0-9][a-z0-9._-]{2,63}`), `name` (≤60), `version`, `protocolVersion: 1`, `execution: "declarative-json"`, `capabilities`, `domains` (1..8 lowercase public DNS names; no wildcard, IP or port), `baseUrl` (https, declared domain), `authentication: {"type":"none"}`, `search`. File ≤ 64 KB.
- Capabilities: `catalog.search` (required) plus `catalog.details` ⇔ `details` block and `acquisition.resolve` ⇔ `acquisition` block.
- `search.url`: https, host equals `baseUrl` host, `{query}` only after `?`. `search.fields` allowed names: `id title author description cover series audioUrl tags durationMs durationSeconds sizeBytes releaseDate narrator`; `id` and `title` required. A value is a path (`a.b[].c`) or up to 4 fallback paths. `extract` targets (`author narrator series tags priceLabel availabilityLabel`) must not also appear in `fields`.
- Every URL the package contains or generates must be https on a declared domain. Cover hosts must be declared exactly.
- Acquisition is `external` (a product/loan page, plus `label`) or `files` (HTTP audio files listed by JSON). Never claim a download the source cannot deliver.
- Full reference: the runtime documents `declarative-plugins.md` and `html-source-plugins.md` in the Kvekk marketplace docs. HTML manifests (`declarative-html`) are for server-rendered torrent indexes and are only structure-checked by `check_addon.py`; do not create them unless asked.

## Workflow

1. Fetch and inspect the real API or page (read-only, at most a few requests). Save trimmed samples to `fixtures/<stem>.search.json`.
2. Write the package and catalog entry. Bump `version` for every change to a published package.
3. Run `python3 -I check_addon.py --write-sha --strict`, then again without `--write-sha`. Report the output verbatim.
4. Final report: files changed, evidence (commands and results), capabilities claimed and why, what is not verified (the app Preview/install was not run unless it was), and any runtime limitation hit.
