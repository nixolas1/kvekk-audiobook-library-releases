# Declarative JSON plugins (protocol v1, extended)

A plugin is one JSON file (`protocolVersion` 1, `execution: "declarative-json"`, ≤ 64 KB). It is data, not code: URL
templates plus path mappings. The app validates everything at install time (`SourcePackage.parse`) and re-validates every
URL it generates at run time. Search-only v1 packages keep working unchanged.

Working examples: `examples/sources/librivox-archive.source.json` (search + details + multi-file downloads),
`examples/sources/openlibrary-metadata.source.json` (metadata only, external page),
`examples/sources/deichman-libby.source.json` (library loan, borrow or hold in Libby) and
`examples/sources/goodreads.source.json` (book ratings and public shelves).

## Capabilities (honest, closed list)

| Capability | Requires block | Meaning |
| --- | --- | --- |
| `catalog.search` | `search` (always) | Title search → books |
| `catalog.details` | `details` | One extra request enriches a found book |
| `acquisition.resolve` | `acquisition` | Resolve a book to HTTP audio files, or to the source's own product page |
| `library.public` | `publicLibrary` | Import a public RSS shelf by profile ID; no account sign-in or audio |

A capability and its block must appear together. Unknown capabilities, duplicates, and `authentication` other than `none`
are rejected. Domains must be declared in `domains` (public DNS names, no wildcards/IPs/ports); every template, generated
URL, redirect, cover and audio URL must be on one of them.

## Mapped fields

`fields` map a catalog field to a path (`a.b[].c`, `files[0].x`) or an array of up to 4 fallback paths.

`id`, `title`, `author`, `description`, `cover`, `series`, `audioUrl`, `tags` (as before), plus:

| Field | Value rules |
| --- | --- |
| `durationMs` | number/string of milliseconds, ≥ 0 |
| `durationSeconds` | seconds (`90`, `90.5`) or clock (`1:30`, `1:02:03`); used when `durationMs` is absent |
| `sizeBytes` | number/string ≥ 0 |
| `releaseDate` | `yyyy-MM-dd` or an ISO timestamp (date part kept). Year-only values are dropped (`CatalogBook.releaseDate` is a full date) |
| `narrator` | text |
| `goodreadsRating` | reader rating from 0 to 5, null when absent/invalid |
| `goodreadsRatingCount` | positive integer rating count, null when absent/invalid |
| `goodreadsUrl` | HTTPS book URL on a declared host; may use a `{id}` URL template |

Invalid or out-of-range values become "unknown" (0 / null); a bad record field never fails a search.

Two display-only fields come from `extract` (below), not `fields`: `priceLabel` (e.g. `USD 7.99`) and `availabilityLabel`
(e.g. `Available to borrow now`). They end up as `CatalogBook.priceLabel` / `availabilityLabel`, plain bounded text with no
URL, price arithmetic or checkout meaning.

## `extract` (`search` and `details`)

Bounded, declarative extraction for values a plain path cannot reach. No regexes, expressions or code.
Targets: `author`, `narrator`, `series`, `tags`, `priceLabel`, `availabilityLabel`. A target is mapped by `fields` **or**
`extract`, never both (install fails). Each entry is an object with only these keys:

| Key | Meaning |
| --- | --- |
| `from` | required path to the values (`tags[]`, `creators[]`, `isAvailable`) |
| `where` + `value` | `from` selects objects; keep those whose `where.path` equals one of `where.equals` (1..5 strings) and read `value` from each. `value` alone reads it from every object; `where` requires `value` |
| `stripPrefix` | keep only values with this prefix and remove it (`Narrator_Alex` → `Alex`); 1..40 chars |
| `labels` | map exact scalar values (`"true"`, `"false"`) to display text (1..8 entries, ≤ 80 chars); unmatched values are dropped. Not combinable with `stripPrefix`/`numeric` |
| `numeric` | keep only plain non-negative decimals with ≤ 2 decimals (`7.99`); for prices |
| `prefix` / `suffix` | text added around each kept value (`"USD "`), ≤ 20 chars |
| `max` | at most this many distinct values, 1..10 (default 5) |

Values are sanitized like other text (tags stripped, ≤ 80 chars), distinct, in document order; single-valued targets join
multiple values with `, `. Unknown keys or targets, bad paths, oversized affixes and conflicts fail at install. At run time
odd data just yields no value.

```json
"extract": {
  "tags": {"from": "tags[]", "stripPrefix": "Genre_"},
  "priceLabel": {"from": "price", "numeric": true, "prefix": "USD "},
  "narrator": {"from": "creators[]", "where": {"path": "role", "equals": ["Narrator"]}, "value": "name"},
  "availabilityLabel": {"from": "isAvailable", "labels": {"true": "Available to borrow now", "false": "Not available now: place a hold"}}
}
```

Tag-style narrators (`Narrator_Alex`) use `"narrator": {"from": "tags[]", "stripPrefix": "Narrator_"}`.

## Per-record URL templates (`search` and `details`)

```json
"vars": {"cover_i": "cover_i"},
"templates": {"cover": "https://covers.openlibrary.org/b/id/{cover_i}-L.jpg"}
```

`cover`, `audioUrl`, and `goodreadsUrl` can be templated. The mapped field wins; the template is used when it is absent or rejected.
`{id}` (the book id) is always available; `vars` add record values. A missing value drops the field.

Template rules (checked at install; `UrlTemplate`):

- literal `https://<declared host>/…` origin: no placeholder in scheme, host, port or credentials, no fragment;
- `{name}` in the path: one segment, percent-encoded (`/ ? # %` and spaces cannot break out); value `.`/`..` refused;
- `{name:path}`: multi-segment value (`/works/OL1W`, `disc 1/ch1.mp3`); must be the last path part after a `/`; each segment is
  encoded, empty/`.`/`..` segments refused;
- `{name}` in the query: only as a whole value (`?a={name}&…`), never in keys;
- unknown names, stray braces, undeclared hosts → install fails. The expanded URL is re-parsed, must keep the same host, and
  must contain no dot segments.

## `details`

```json
"details": {"url": "https://archive.org/metadata/{id}", "fields": {"title": "metadata.title", …}, "templates": {…}}
```

`{id}` is the book id, encoded. Paths are relative to the response root. Non-empty detail values override search values;
`sourceId` and `id` are never changed. `DeclarativeSource.details(book)` returns the original book if the package has no
details block, the request fails, or the answer is malformed.

## `acquisition`

`type: "external"`: `externalUrl` (template over `{id}`, usually `{id:path}`) and optional `label`. Resolves to
`ExternalAction(url, label)` with no network request.

`type: "files"`: fetch `url` (default: `details.url`) and select audio files from the JSON:

| Key | Meaning |
| --- | --- |
| `filesPath` | path to the file array |
| `filters` | up to 4 `{path, equals:[…]}`; a file must match all (exact string match) |
| `formatPreference` | `{path, order:[…]}`: keep only files whose value is the first listed one that exists (so renditions are never mixed or duplicated) |
| `fileFields` | `name` (required), `title` (display name), `size` (expected bytes) |
| `fileUrl` | template over `{id}` and file fields, e.g. `https://archive.org/download/{id}/{name:path}` |
| `sort` | `document` (default) or `name` (natural order, `2` before `10`) |
| `maxFiles` | 1..500 (default 300); more matches → `Unavailable` (never silently truncated) |
| `externalUrl`, `label` | optional fallback `ExternalAction` when nothing downloadable is found or the request fails (non-transient) |

Outcome of `DeclarativeSource.resolve(book)`: `Ready(items = HttpFile…, locator = "<sourceId>:<bookId>")`, `ExternalAction`, or
`Unavailable(reason, retryable)`. Network errors, 429 and 5xx are `Unavailable(retryable = true)`. Other failures fall back to
`externalUrl` when declared. `resolve` does not throw source errors. Items carry no credentials; `sha256` is not provided.

## Live probes (16 Oct 2026) behind the examples

- `archive.org/advancedsearch.php?...&fl=identifier,title,creator,description,date,runtime,item_size&output=json`: `response.docs[]`;
  `runtime` is `H:MM:SS` text (a few items use odd forms such as `16:31.09`, which parse as minutes:seconds), `date` is an
  ISO timestamp, `item_size` bytes, `creator`/`description` strings.
- `archive.org/services/img/{identifier}` returns a JPEG directly (HTTP 200).
- `archive.org/metadata/{identifier}`: `metadata{…}`, `item_size`, `files[]` with `name`, `source` (`original`/`derivative`),
  `format`, `size` (string), and for audio `title`, `track`, `length`. Unknown ids answer HTTP 200 `{}`.
  A typical LibriVox item has one `original` `VBR MP3` per chapter plus derivative `64Kbps MP3`, `Ogg Vorbis`, etc., and
  sometimes `original` `Audiobook` (m4b). Among the 40 most-downloaded collection entries, every audiobook had `VBR MP3` originals except one with `128Kbps MP3`.
- `archive.org/download/{id}/{name}` answers **302** to a `dn*.archive.org` host. The core downloader must follow redirects
  to `archive.org` subdomains (the declarative `HttpFetcher` stays on declared hosts and is not used for audio).
- `openlibrary.org/search.json?q=…&fields=key,title,author_name,cover_i,first_publish_year,subject`: `docs[]`, `key`
  like `/works/OL66554W`, `cover_i` integer (may be absent).
- `covers.openlibrary.org/b/id/{cover_i}-L.jpg` answers **302** to `archive.org/download/l_covers_…zip/…jpg`. The image loader
  must follow it; the template itself stays on the declared host.

Fixtures from these calls: `app/src/test/resources/fixtures/plugins/` (trimmed, public data only).

## Library plugin (honest offers)

The library plugin returns `ExternalAction` only; it never produces a file download or claims to authenticate.

- **Deichman via Libby** (`no.deichman.libby`): OverDrive Thunder `media?mediaTypes=audiobook` returns `id`, `creators[]` with
  `role` (Author/Narrator), `series`, `covers.cover510Wide.href`, `formats[0].duration` (`HH:MM:SS`) and `fileSize`,
  `publishDate`, and `isAvailable`. The offer is `https://share.libbyapp.com/title/{id}` labelled
  **Find this title in Libby**. The share page shows the title and helps locate a library; a loan needs a Deichman card and happens in Libby. `sample.href` is a preview and is never
  mapped. `sizeBytes` is the library file size, not a purchase. English titles only; many LitRPG titles are missing.
- Cover hosts must be declared exactly: Deichman `img1`/`img2`/`img3.od-cdn.com`. Another OverDrive
  image host would be dropped until added. Libby cover hrefs contain `{GUID}` braces, which `HttpUrl` percent-encodes.
- Fixtures: `deichman-libby-search.json` under `app/src/test/resources/fixtures/plugins/`
  (live probes of 16 Oct 2026). Tests: `PaidAndLibraryPluginsTest`.

## Public RSS library shelves

`library.public` pairs with a `publicLibrary` block. Goodreads supplies public shelves by numeric profile ID; this does
not sign in to an account or expose private shelves. The URL must be HTTPS on a declared host and use exactly
`{profileId}`, `{shelf}`, and `{page}` as path/query values. The runtime accepts only listed shelf names and reads at
most 100 direct RSS `<item>` entries per page, up to 50 pages. `fields` names direct child tags, not JSON paths:
`id`, `title`, and `author` are required; `cover`, `description`, `shelves`, `userRating`, and `avgRating` are optional.
`goodreadsUrlTemplate` may construct the canonical book URL from `{id}`. Item text and HTML descriptions are sanitized.
An RSS review link is not a book link. Public RSS is a reading-list import, never a claim that a title is an audiobook.

The Goodreads search example uses the public `book/auto_complete` JSON endpoint. `description.html` is a truncated
excerpt; it is not a complete synopsis. Ratings and covers describe a book work/edition and may enrich only a strict
title-and-author match. The plugin does not map narrator, length, file size, price, or audio.

## Not supported (by design)

Scripts, expressions, regexes, conditionals, request headers/bodies, POST, authentication, general catalog pagination, wildcard domains,
placeholders in hosts, non-HTTP(S) schemes. Public RSS shelves use the bounded pagination described above. For other unsupported operations, write a compiled source.
