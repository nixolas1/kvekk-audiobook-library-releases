# Example source packages

Declarative JSON packages for the app's source registry (`protocolVersion` 1, `execution: "declarative-json"`).
Install by picking the file in the app. Schema reference: `docs/development/declarative-plugins.md` (and the KDoc on `SourcePackage`).

- `librivox-archive.source.json` — real public-domain LibriVox search via archive.org: title, author, description, cover,
  duration, size and date; `/metadata/{id}` details; resolves to the full ordered list of original MP3 chapter files.
- `openlibrary-metadata.source.json` — Open Library book metadata and covers. Metadata only: no audio and no audiobook
  availability; resolves to the exact openlibrary.org work page.
- `goodreads.source.json` — Goodreads public autocomplete book metadata with rating, rating count, cover and a short
  excerpt. Public shelves use the profile ID and RSS; neither search nor shelves imply an audiobook recording.
- `deichman-libby.source.json` — Deichman (Oslo) library audiobooks with narrators, duration and availability. A loan:
  the offer opens the title's Libby share page ("Find this title in Libby"); borrowing needs a library card and is not done in-app.
- `audio-reference.source.json.example` — shows optional `audioUrl` / `audioKind` mapping. The host is a placeholder
  (`api.example.org`), so it is not installable against a real service; it validates, which the unit tests check.

Rules enforced at install: https only, no credentials/ports in URLs, every domain a public DNS name, `baseUrl` and
`search.url` on the same declared host, `{query}` only in the query string, package ≤ 64 KB, no scripts, no authentication.
Cover and audio URLs from responses that are not on a declared domain are dropped. A package never downloads audio;
`audioUrl` is only a reference the core transfer engines may later act on.
