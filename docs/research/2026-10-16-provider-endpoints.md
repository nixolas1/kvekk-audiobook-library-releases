# Provider endpoints for declarative JSON plugins

Probed 16 October 2026 with anonymous `curl`: no credentials, no cookies, no purchases, and no audio transfers. Region was Norway. Endpoints are public but unofficial or lightly documented unless noted, so they can change. Sample values come from live responses.

## Recommendation

| Priority | Source | Why |
| --- | --- | --- |
| **1. Paid** | **Apple Books via iTunes Search API** | Official public API with no key. Works with `country=NO`, so prices are in NOK and the product URL is the Norwegian storefront. Real catalog hits for Dungeon Crawler Carl 1/2/8, He Who Fights with Monsters 1/6/10 and Murderbot. Gives cover, price, description and a product URL. |
| **2. Paid, genre-specific** | **Audiobook Guild** (Shopify `search/suggest.json`) | Direct LitRPG/GameLit/sci-fi publisher store. DRM-free MP3 via BookFunnel (see the sources doc). Every item in its catalog is an `audiobook` variant. It returns narrators, series and genre in tags, a price, a cover and a handle. It cannot find mainstream titles such as Dungeon Crawler Carl. |
| Library NO | Deichman via Libby (OverDrive "Thunder" API) | JSON with availability, holds and wait days. It is a loan, not a purchase. English catalog only, about 5k audiobooks. |
| Free | LibriVox API | JSON with covers, ZIP and per-chapter MP3 URLs. Public domain only, so no sci-fi/LitRPG. |
| Not viable as JSON | Libro.fm, Podium, GraphicAudio, Soundbooth | See the last section. |

Downpour (Shopify, see below) also works for search, but it lists physical audio CDs next to downloads. A plugin that only maps URL query and field paths cannot filter those out, so it is a poor third choice.

Never present `previewUrl` (Apple) or `sample.href` (Libby) as the audiobook. They are previews.

## 1. Apple Books: iTunes Search API

```
GET https://itunes.apple.com/search?term={query}&media=audiobook&entity=audiobook&country=NO&limit={n}&offset={o}
GET https://itunes.apple.com/lookup?id={collectionId}&country=NO          # detail by id (same shape)
```

Response: `{ "resultCount": n, "results": [ ... ] }`. Verified for `term=dungeon crawler carl` (3 hits), `shirtaloon` (3) and `martha wells` (country US, 3).

Item fields (`wrapperType: "audiobook"`):

| Field | Sample |
| --- | --- |
| `collectionId` | `1553350212` (use as source id) |
| `collectionName` | `Dungeon Crawler Carl: Dungeon Crawler Carl, Book 1 (Unabridged)`. The title and series are combined here. |
| `artistName` | `Matt Dinniman`. It is the author; for HWFWM it is `Shirtaloon & Travis Deverell`. **No narrator field.** |
| `artworkUrl100` | `https://is1-ssl.mzstatic.com/image/thumb/.../100x100bb.jpg` |
| `collectionViewUrl` | `https://books.apple.com/no/audiobook/...id1553350212?uo=4` (product URL) |
| `collectionPrice` and `currency` | `159.0`, `NOK` |
| `releaseDate` | `2026-10-12T07:00:00Z` |
| `description` | HTML with `<br />`, so it needs stripping |
| `primaryGenreName` | `Fiction` or `Sci-Fi & Fantasy` |
| `copyright` | `© 2026 Audible Studios` |
| `previewUrl` | An .m4a **preview**. Never treat it as the full audiobook. |
| `trackCount` | Parts, not chapters. |

Notes:
- The cover size can be changed by rewriting the `/100x100bb.jpg` suffix, for example `600x600bb.jpg`. A template or a string replace is needed, and that is possible with the planned field templates.
- Searches have no duration, narrator or series field. The detail page has these, but not the API.
- The audiobook is DRM-protected and is played in Apple Books. This source supplies the catalog, a price and a **buy-in-Apple-Books link**. It gives no downloadable file.
- `country` controls availability and price. Titles missing in one storefront are missing from that country's results.
- Apple documents about 20 calls per minute per IP. Bursts above that return 403, so the plugin should not search on every keystroke.
- `artistName` and `collectionName` also match authors, so a query can return books by other authors. Match on author.

## 2. Audiobook Guild: Shopify predictive search

```
GET https://audiobookguild.com/search/suggest.json?q={query}&resources[type]=product&resources[limit]={n≤10}
```

Because of the brackets, the plugin must not percent-encode them (or must encode them as `%5B…%5D`; both work in Shopify). Response is `{"resources":{"results":{"products":[...]}}}`. Verified: `ghost` returned 3 hits, `litrpg` 3, `space knight` 2, `how to hunt` 3. The query `dungeon crawler` returned `[]`, so absence means this store does not carry the title.

Product fields:

| Field | Sample |
| --- | --- |
| `id` | `7024669884603`; `handle` is `space-knight-book-01` |
| `title` | `Space Knight` |
| `vendor` | `Michael-Scott Earle` (the author) |
| `type` | `Space Knight` (series name) |
| `price` | `"7.99"` (USD, as a string); `compare_at_price_max` is `"14.99"` |
| `image` and `featured_image.url` | `https://cdn.shopify.com/s/files/.../spaceknight-square.jpg?v=...` |
| `url` | `/products/space-knight-book-01?_pos=1&_psq=...` (prefix `https://audiobookguild.com`, tracking query is harmless) |
| `tags` | A string array: `Author_X`, `Narrator_Alex Perone`, `Series_Space Knight`, `Genre_GameLit/LitRPG`, `Genre_Science Fiction` |
| `body` | HTML description |
| `available` | `true` |
| `variants` | Empty in suggest. Use `/products/{handle}.js` for the full variant. |

Details and limits:
- **Narrator and series need tag parsing** (`Narrator_*`, `Series_*`). A plain JSON path cannot do that, so either the worker adds a "tag with prefix" field template or narrator stays blank.
- Product detail: `GET https://audiobookguild.com/products/{handle}.js` returns `price` in cents (`1395`), `featured_image` (protocol-relative `//cdn...`), `variants[0].title = "audiobook"` and `requires_shipping=false`. All 250 products of the first page of `/products.json?limit=250` had a single `audiobook` variant, so this store has no print items to filter out.
- `/products.json?limit=250&page=N` lists the whole catalog, but it supports no query, so it is not a search endpoint.
- No duration or release date in the product JSON. `published_at` is only the store's listing date.
- Prices are USD. Territory restrictions are not exposed.
- Delivery is DRM-free MP3 via BookFunnel. It is **not** an HTTP file URL, so the plugin should return a product link and not a direct download.

### Same endpoint family: Downpour (not recommended as a plugin)

`https://downpour.com/search/suggest.json?q=...` works the same way, with fields `title`, `vendor`, `price`, `image`, `tags` (narrator is a tag, for example `Heath Miller`), `url` and `handle`. The HWFWM hits are real audiobooks (`/products/book-2irf.js`: variant `Audiobook`, 4000 cents, `requires_shipping=false`). But Dungeon Crawler Carl (`book-zxt7`) has the variant `Audio CD` with `requires_shipping=true`, and suggest does not return variants. Result lists therefore mix CDs with downloads, and the search endpoint cannot tell them apart. Downpour's FAQ also says some titles are restricted to its app.

## 3. Deichman through Libby: OverDrive Thunder (library, Norway)

```
GET https://thunder.api.overdrive.com/v2/libraries/deichman/media?query={q}&mediaTypes=audiobook&perPage={n}&page={p}
GET https://thunder.api.overdrive.com/v2/libraries/deichman/media/{id}       # detail
GET https://thunder.api.overdrive.com/v2/libraries/deichman                  # library info
```

No key or cookie was needed. Response: `{ items: [...], totalItems, links{self,first,last,next}, facets{...} }`. Verified: `martha wells` returned 8 audiobooks, `he who fights with monsters` 2 (both `isAvailable: true`), `dungeon crawler carl` 0, `project hail mary` 0.

Item fields: `id` `"3783062"`, `title`, `sortTitle`, `firstCreatorName` (author), `creators[]{name,role: Author|Narrator}`, `series` `"The Murderbot Diaries"`, `description`, `publishDate`, `starRating`, `edition` `Unabridged`, `publisher.name`, `covers.cover300Wide.href` (also `cover150Wide`/`cover510Wide`; the URL contains braces), `isAvailable`, `availableCopies`, `ownedCopies`, `holdsCount`, `estimatedWaitDays`, `isHoldable`, `type.id` `audiobook`, and `formats[]{id: audiobook-overdrive|audiobook-mp3, duration: "03:17:45", fileSize, identifiers[ISBN]}`. `sample.href` is a **preview**.

- Product URL: `https://libbyapp.com/library/deichman/generic-audiobook-{id}` (200) or `https://share.libbyapp.com/title/{id}` (200). `https://deichman.overdrive.com/media/{id}` also returned 200.
- Borrowing needs a Deichman card, so the plugin can only show availability and open Libby. A loan is not a file or a purchase.
- Narrator needs a role filter on `creators[]`. Duration needs `formats[0].duration` as a string `HH:MM:SS`.
- The catalog is English only for Deichman, with no Norwegian titles. It holds Murderbot and HWFWM but lacks Dungeon Crawler Carl.
- This is OverDrive's undocumented public API for the Libby web app, not the Content API. Another library is a different key: `/v2/libraries/{key}`.

## 4. LibriVox (free)

```
GET https://librivox.org/api/feed/audiobooks?title=^{prefix}&author={last}&format=json&limit={n}&offset={o}&extended=1&coverart=1
```

The `title` filter is a prefix match, and `^` before it means starts with. Without `^`, `title=hobbit` returned `{"error":"Audiobooks could not be found"}`, so searches must use `^`. `author` takes a last name.

Response: `{"books":[...]}`. `Pride and Prejudice` fields: `id`, `title`, `description` (HTML), `url_librivox` (product page), `url_zip_file` (full audiobook ZIP, 64 kbps MP3), `url_rss`, `url_iarchive`, `language`, `totaltime` `"13:06:44"`, `totaltimesecs`, `authors[]{first_name,last_name}`, `coverart_jpg` and `coverart_thumbnail` (with `coverart=1`), `sections[]{title,listen_url,playtime,readers[]}` (with `extended=1`, 37 chapters with MP3 URLs) and `url_text_source`.

This is a complete, free public-domain audiobook. It is the only source here that returns a full audiobook, with direct MP3 chapters. It will not return modern sci-fi or LitRPG.

## Not usable as JSON plugins

| Source | Result |
| --- | --- |
| Libro.fm | `libro.fm`, `/search` and title pages all returned 403 (bot protection) with a normal browser UA. `/api/v10/...` returned 404. No public JSON was found. |
| Podium | Title pages are server-rendered with a schema.org `Audiobook` JSON-LD block (`name`, `image`, `datePublished`, `genre`, `url`, `author`). `/titles?search=monsters` returns an HTML list with `/titles/{id}/{slug}` links, and `/sitemap.xml` exists. No JSON search API (`/api/search` 404). **HTML runtime** suggestion: parse the search page and then the JSON-LD on each title. It is a publisher catalog; the retailer link goes to Audible. |
| GraphicAudio | Magento store (`/search` 404, and `/wp-json` doesn't exist). Magento's catalog search is HTML or GraphQL, which was not probed because it would need a POST body. Treat it as an HTML-runtime candidate. |
| Soundbooth | A Next.js app with no public search API found (`/api/search` 404). |
| Mountaindale Press | Shopify, and `search/suggest.json` works, but the results are Kindle ebooks and print, not audiobooks. Not applicable. |
| Audible | Covered in earlier docs. Not a goal here. |

## Implementation notes for the worker

1. **Result must be catalog entries.** Apple and Audiobook Guild return matching items for realistic queries. Search-URL-only entries are not acceptable.
2. **Needed plugin features:**
   - A URL prefix and a query template: Audiobook Guild's `url` is relative (`/products/...`), the Libby product URL is built from `id`, and Apple's cover needs `100x100bb` rewritten.
   - A "tag with prefix" extraction for AG narrator and series (`Narrator_`, `Series_`).
   - Role filtering on Libby's `creators`.
   - HTML stripping for descriptions (all three).
   - A numeric-to-money template: AG gives a USD string and Apple a number with `currency`.
3. **Detail resolution:** Apple uses `lookup?id=`, AG `/products/{handle}.js`, Libby `/media/{id}`. Search results already carry most fields, so a detail call is optional except for AG variants.
4. **Labelling:** Apple and AG are **purchase** offers (Apple DRM, AG DRM-free MP3 through BookFunnel). Libby is a **loan**. LibriVox is free and full. Apple `previewUrl` and Libby `sample` are previews and must never become playable "full" audiobooks.
5. **Coverage limits:** the iTunes search has no duration or narrator. AG is a genre store, so mainstream books such as Dungeon Crawler Carl are absent, which is the right answer for that provider. Deichman lacks many LitRPG titles but has Murderbot and HWFWM 1–2.
6. **Rate limits:** Apple is about 20 requests per minute. Shopify suggest can be rate-limited if used heavily. Thunder had no observed limit in a handful of calls.
