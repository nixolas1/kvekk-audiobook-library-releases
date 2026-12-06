# Audiobook sources and Android components

Checked 15 October 2026. This is a development shortlist, not a claim that every integration works end to end.

Evidence consists of official documentation, public catalogs, GitHub source, and anonymous AudiobookDB API requests. No purchases, library loans, private account API requests, or audio transfers were made. Availability, territorial rights, source terms, and API behavior can change.

## Decisions from the requirements

Build for Android in Kotlin and Compose. Media3, native torrent bindings, foreground playback, motion sensors, audio effects, Android storage, and long-running transfers are central features. React Native could host the UI, but much of this application would still require native Android modules and a custom build. Expo Go would not cover that stack. Android-only removes the principal reason to pay that integration cost.

No app-owned backend is necessary for a useful first version. Keep the library, follows, preferences, ranking, downloaded files, and jobs on the phone. External catalog APIs and optional TorBox remain external services; TorBox itself downloads on its servers, not on the phone. Periodic release checks on Android are best effort, not guaranteed exact-time push notifications.

Source plugins must be installable, but **torrent, HTTP, and streaming transfer engines belong to the core**. Plugins discover and resolve content. The core performs transfers, chooses files, handles retries, and stores results. TorBox is an optional acquisition route alongside the on-device torrent engine.

The storage destination is a user-selected folder. Preserve a source's M4B/MP3 files where possible. Streaming downloads may need packaging into a portable file; saving a Media3 cache does not by itself satisfy the file-export requirement. See the [architecture draft](../architecture/source-plugins.md).

## Paid sources outside Amazon

| Source | Relevance | Verified delivery behavior | Integration recommendation |
| --- | --- | --- | --- |
| [Libro.fm](https://libro.fm/listen) | Broad catalog, independent bookstore support, sci-fi and fantasy discovery | Official instructions explicitly support DRM-free MP3 ZIP or M4B downloads for other players | First broad paid source. Start with purchase links and file import; a general public customer-library/download API was not established. Check Norwegian availability per title. |
| [Audiobook Guild](https://audiobookguild.com/) | Strong direct LitRPG/GameLit, fantasy, and sci-fi fit | [BookFunnel instructions](https://audiobookguild.com/pages/using-bookfunnel-to-listen-to-audiobooks) explicitly permit DRM-free MP3 downloads, as well as its app/browser | First genre-focused direct source. Catalog discovery and purchase links first, followed by a tested account/import flow. NOK appeared among storefront currencies; this does not prove every title's territorial availability. |
| [GraphicAudio International](https://www.graphicaudiointernational.net/download-info) | Full-cast fantasy and sci-fi, including series catalogs | Download options include MP3, M4B, and FLAC ZIPs. The base “Listen with Access App and Browser Player” option does **not** include a downloadable ZIP | Good direct source if the user selects a downloadable format. Keep dramatizations separate from conventional narration in the catalog. Re-download access can require support after expiry. |
| [Soundbooth](https://soundbooth.app/faq) | Especially relevant to LitRPG and cinematic/full-cast productions | Its FAQ says downloads are currently supported only within the Soundbooth app; no external MP3 download | Useful recommendations, purchases, and external playback. Do not present it as an importable-file source. |
| [Downpour](https://downpour.com/pages/faq) / Blackstone | Broad independent paid catalog | Current FAQ says much content is DRM-free but some publisher content is restricted to its app | Conditional candidate. Verify a real current product's external file-download flow before promising app integration; older descriptions of the store are insufficient. |
| [Podium Entertainment](https://www.podiumentertainment.com/) | Excellent sci-fi, fantasy, and LitRPG publisher metadata | Examined title pages have structured human-readable series, narrator, duration, and audio release details, with retailer links | Prioritize for discovery and release tracking. Do not assume Podium is a direct downloadable store. |

### Podium example

The page for [He Who Fights with Monsters 13](https://www.podiumentertainment.com/titles/164529/he-who-fights-with-monsters-13-a-litrpg-adventure) lists the series position, Travis Deverell/Shirtaloon, narrator Heath Miller, an audio release of 6 October 2026, and a duration of 22 hours 22 minutes. Its audiobook retailer link was Audible. This is useful publisher metadata, but not evidence of an alternative place to buy that recording.

Publishers and authors may have distribution exclusives on particular recordings. Prefer independent offers where they exist, while retaining a clear “only found at Audible” result when that is what the evidence shows. A new full-cast adaptation is a different recording, not necessarily a duplicate offer for the original narration.

[Mountaindale Press](https://www.mountaindalepress.store/) is another relevant LitRPG/GameLit publisher for a discovery watchlist. Its public catalog was checked, but a general downloadable audiobook purchase flow was not verified. BookFunnel is a delivery mechanism used by authors and stores; its author-facing integrations should not be mistaken for a general customer audiobook-search API.

## Norway: Deichman, Libby, and Biblio

### Deichman through Libby

[Deichman's Libby information](https://deichman.no/vi-tilbyr/libby_0bd224e6-f01c-453b-8f7a-8f13652f270c) confirms English ebooks and audiobooks and requires a Deichman library card. The published limit is five simultaneous books with a 21-day loan period.

The public [Deichman Libby catalog](https://libbyapp.com/library/deichman) was browsed without signing in. The search interface showed 5,171 audiobook items on the research date. This is a catalog snapshot, not the number immediately available to borrow.

A [Martha Wells search](https://libbyapp.com/search/deichman/search/query-Martha%20Wells/page-1) showed eight audiobooks, including Murderbot titles. Rogue Protocol and Platform Decay were marked available to borrow; other titles had holds. This makes Deichman a concrete English sci-fi source for this app, rather than a theoretical integration.

The [OverDrive developer portal](https://developer.overdrive.com/) documents discovery, metadata, availability, and circulation APIs. Access requires developer credentials/access arrangements; a patron library card is not itself permission to use all developer APIs. Start with catalog discovery and book/borrow/hold links. Playback should open Libby until a supported third-party playback integration is established.

### Biblio replaced BookBites

Deichman moved from BookBites to **Biblio in spring 2026**. Do not design a new integration around the old name or assume an old BookBites connector still works.

Sources: [Deichman Biblio service](https://deichman.no/vi-tilbyr/lc3a5n20e-bc3b8ker20og20lydbc3b8ker_Mw8vsKPLbc), [official Biblio FAQ](https://deichman.no/aktuelt/Ofte%20stilte%20sp%C3%B8rsm%C3%A5l%20om%20Biblio_idpugpX3LR), and [Biblio browser app](https://biblio.app/library).

The FAQ describes primarily Norwegian content and says Deichman's Biblio service is intended for Oslo residents. People in other municipalities should check their home library. It gives limits of five simultaneous ebooks, two simultaneous audiobooks, and five audiobook loans per month. The audiobook selection is constrained by licensing costs. Offline listening is supported in Biblio, but an official third-party file-download/playback API was not established.

Library integration must represent temporary loans. After finishing a loan, retain the reading record and source identity, but offer **borrow again** rather than promise a permanent re-download. Availability and waiting time belong to an offer, with a timestamp, not to the underlying book.

## Structured metadata and recommendation inputs

### Hardcover: recommendation and reading-graph candidate

[Hardcover's API documentation](https://github.com/hardcoverapp/hardcover-docs) is the most promising starting point for reader-oriented metadata, series, lists, and related books. Its GraphQL API supports personal authentication; documentation describes the API as beta.

Relevant documented fields include genres and tags, series membership, audio-edition duration and release data, narrator contributions, and cached related-book IDs. See the [Book schema](https://github.com/hardcoverapp/hardcover-docs/blob/main/src/content/docs/api/GraphQL/Schemas/Books.mdx) and [API introduction](https://github.com/hardcoverapp/hardcover-docs/blob/main/src/content/docs/api/Getting-Started.mdx).

Use related books and selected public lists to generate candidates, then rank locally. Do not assume Hardcover's user ratings are ratings of a particular narrator or recording. Series positions can include partial books, collections, and non-integer positions.

No authenticated Hardcover query was executed in this research. Its API data terms and attribution requirements are separate from the source-code license of the documentation. Reassess permitted use before expanding from a personal app to a public product.

### AudiobookDB: promising audio-specific catalog, with observed quality problems

[AudiobookDB](https://audiobookdb.org/) offers a [documented public API](https://audiobookdb.org/docs) and [OpenAPI description](https://audiobookdb.org/openapi-public.json). Its model separates books from audio releases, including narrators, publishers, duration, language, series, and external identifiers. This is much closer to the app's needs than treating an Audible product page as the only book identity.

The [Audnexus project](https://github.com/laxamentumtech/audnexus) recommends AudiobookDB for new projects while stating that Audnexus remains maintained. Audnexus can still be a fallback, but a structured API backed by Audible-derived metadata does not eliminate dependence on Audible coverage.

Five illustrative title searches and one normalization follow-up were made against AudiobookDB's public API. See the [saved observations](catalog-probe-2026-10-15.json). These were not a representative coverage benchmark.

- Dungeon Crawler Carl, He Who Fights with Monsters, Unsouled, and Defiance of the Fall returned relevant hits.
- “We Are Legion (We Are Bob)” returned no results; “We Are Legion” found Dennis E. Taylor's book. Normalize titles before declaring a miss.
- “Unsouled” returned books by both Neal Shusterman and Will Wight. Match authors and recording details, not just title text.
- A He Who Fights with Monsters 13 description contained generated refusal text instead of a book description. Dungeon Crawler Carl carried a questionable “Contemporary Romance” tag. Do not blindly turn these fields into recommendation embeddings.
- Dungeon Crawler Carl had two release records. A detail request showed near-identical durations and the same narrator, with different dates. This is not proof that the catalog distinguishes the cinematic adaptation.

Recommendation: use AudiobookDB for audio identity and metadata enrichment, with provenance, validation, and publisher fallbacks. Do not make it the sole authority for taste or release announcements.

Anonymous access is documented, with rate limits and a daily cost-unit budget rather than unlimited free search. Its terms describe a personal, noncommercial, revocable data license and attribution obligations; an open API is not an openly redistributable catalog. Do not bundle a catalog dump into the app. Covers and publisher descriptions can have separate rights.

### Additional inputs

- Publisher pages: authoritative candidates for audio release announcements, narrators, and series details. Distinguish announced dates from confirmed publication and preserve region/language.
- Libro.fm bookseller picks and genre lists: useful editorial discovery, subject to an available integration method.
- Audiobook Guild and other direct genre publishers: useful new releases and niche tags.
- Open Library and Google Books: fallback book identity and bibliographic enrichment; do not use print/ebook dates as audio release dates.
- User follows, ratings, finishes, abandons, and explicit “not interested” feedback: the most useful personal ranking signals. Sleep-time listening and accidental timer overruns should not be treated as positive engagement.

There is no single verified source here that provides every audiobook, every retailer offer, and a high-quality recommendation graph. The app should combine sources and preserve which source supplied each field.

## Recommendation engine: local first

Separate two decisions: **what the user might enjoy** and **where to obtain that particular recording**. A preference against Amazon should influence offers without erasing the existence of a desired book or alternative future editions.

1. Generate candidates from followed authors, the next unread entry in a series, Hardcover related books/lists, publisher releases, and selected editorial shelves.
2. Match and deduplicate at book level, retaining distinct recordings. Require stronger matches before merging different narrators, languages, abridgments, or dramatizations.
3. Apply explicit constraints such as language, duration range, release age, standalone/completed-series preference, or a minimum review count. Treat unknown values as unknown, not zero.
4. Rank using genre/trope preferences, author/narrator affinity, series continuity, ratings with review-count confidence, and novelty. Normalize rating scales and preserve their source. A rating based on thousands of reviews is a different signal from one based on two; avoid turning popularity into the only ranking signal.
5. Blend the feeds so one publisher or a long series cannot occupy every recommendation. Offer some controlled exploration outside the user's strongest patterns.
6. Explain suggestions: “next unread in your followed series,” “similar to books you rated highly,” or “new full-cast recording.” Keep commercial/source preference explanations separate.

For the user's previous-book review-count preference, compute that feature from the actual previous main-series entry, using the same rating source where possible. Do not substitute the current book's reviews or sum unrelated editions without disclosure. An “upcoming book 7” should not be penalized for having no reviews yet.

Begin with explicit rules and a small local scoring model. An LLM backend is unnecessary. Embeddings are optional later, after checking descriptions and tags for quality. Evaluate the initial system on a hand-reviewed set of genre books: exact identity matches, correct series-next choices, release-date accuracy, duplicate rate, and whether users keep or dismiss suggestions.

## TorBox and acquisition search

The [official TorBox API](https://api-docs.torbox.app/) supports torrent submission, cache lookup, remote job status, file lists, and generation of file download links. The [API service documentation](https://api.torbox.app/docs) is another official entry point.

Relevant main-API operations include:

- `torrents/createtorrent`: submit a magnet or torrent file, including an option to add only if cached.
- `torrents/checkcached`: look up hashes and optionally return file information.
- `torrents/mylist`: job/file state. Use the documented readiness flags, rather than assuming one status string implies downloadable data.
- `torrents/requestdl`: generate a temporary file URL.

The plugin can create or resume a remote job, expose its status to the core, and resolve chosen files to HTTPS. The core then downloads those files to the selected folder. Native torrent transfer remains available in the core; TorBox is a user-selectable alternative, not a prerequisite.

Do not store temporary download URLs as the permanent re-download reference. Store the provider item/file IDs, hash where relevant, and enough context to resolve again. The documentation contains inconsistent URL lifetime descriptions, so refresh on expiry rather than hard-code a lifetime. Keep token-bearing URLs out of logs and exported metadata.

TorBox's cached file list supports selecting what to fetch onto the phone. This does not establish that a remote torrent job downloads only those selected files from the swarm. Those are separate controls.

A current general-purpose audiobook search API from TorBox was **not verified**. An older search endpoint referenced in public integrations was unavailable during research. The official [hash-search support article](https://support.torbox.app/en/articles/13681109-technical-getting-hashes-for-searches) explains hash use, not a curated audiobook catalog. Build source discovery separately from cache checks and transfer execution.

For torrent-index sources, match results against known book/recording metadata and show a smart picker: author, title, series position, narrator if available, language, duration, format, size, files, and completeness. Indexer titles are weak evidence. A bundle may contain several books; select the appropriate files and preserve the full source reference. Do not choose an arbitrary largest file.

## GitHub and package shortlist

Repository activity was inspected as context, not proof of correctness or Android compatibility. Licenses below describe the named project; dependencies and copied files still need their own notices.

### Build dependencies and close Android references

| Project | Role | Decision |
| --- | --- | --- |
| [AndroidX Media3](https://github.com/androidx/media) — Apache-2.0 | Player, media session, background playback, progressive/HLS/DASH support, offline streaming downloads | Core dependency. [PlaybackParameters](https://developer.android.com/reference/androidx/media3/common/PlaybackParameters) supports separate speed and pitch. Use [DownloadService/DownloadManager](https://developer.android.com/media/media3/exoplayer/downloading-media) for supported offline stream jobs. |
| [libtorrent4j](https://github.com/aldenml/libtorrent4j) — MIT wrapper, native libtorrent and dependency notices also apply | On-device torrent engine | Core torrent candidate. README documents Android ABIs, magnets, selective files, queueing, priorities, sequential download, and resume. Needs a device smoke test and current native binary compatibility checks before version selection. |
| [LibreTorrent](https://github.com/proninyaroslav/libretorrent) — GPL-3.0 | Full Android torrent client using libtorrent4j | Strong reference for lifecycle, resume, selection, network/battery policy, and storage. GitHub is a mirror of the GitLab project. Not necessary to fork the whole app. |
| [Voice](https://github.com/PaulWoitaschek/Voice) — GPL-3.0 | Native audiobook player | Closest player reference. Existing Kotlin/Compose/Media3 code includes automatic nighttime sleep timers, shake reset, fading, and listening-history recovery. Its local-file library model would still need substantial catalog/source work. |
| [Apollo Kotlin](https://github.com/apollographql/apollo-kotlin) — MIT | Typed GraphQL client | Candidate for Hardcover. Use the current schema and tested operations, not scraped UI internals. |
| [Readium Kotlin Toolkit](https://github.com/readium/kotlin-toolkit) — BSD-3-Clause | OPDS, audiobook publications, supported LCP workflows | Useful for standardized catalog/import adapters. LCP support does not automatically enable playback of Libby or Biblio loans. |
| [TorBox Java SDK](https://github.com/TorBox-App/torbox-sdk-java) — MIT | Official API wrapper | Java/Kotlin reference. Repository last push observed in April 2025; compare it with current API documentation. A small coroutine-based HTTP client may be easier to maintain than adopting all generated SDK types. Android operation was not tested. |
| [utac](https://github.com/ech0devv/utac) — MIT | Kotlin multiplatform TorBox app | Additional Kotlin API and picker reference; observed activity was older than the current API docs. |

Voice's [sleep-timer product notes](https://github.com/PaulWoitaschek/Voice/blob/main/product/sleep-timer.md) describe automatic activation in a configurable nighttime window, shake reset near expiry, a final fade, and history recovery. This is unusually close to the requested behavior. Inspect and adapt its tested behavior rather than treating shaking as a new sensor problem.

For sleep mode, change playback parameters without rewriting the audio file. Start with independently configurable speed and pitch, a volume fade, and predictable restoration when the timer is snoozed or cancelled. Equalizer support should be tested on real devices and Bluetooth outputs; Android audio effects and playback processing combinations vary.

Using GPL code in a distributed derivative affects the resulting app's licensing. Merely studying an implementation does not require adopting its code. No project license has been selected or dependency code copied in this research.

### Source/plugin and catalog architecture references

| Project | Useful idea | Boundary |
| --- | --- | --- |
| [Stremio add-on SDK](https://github.com/Stremio/stremio-addon-sdk) — MIT | Installable manifest, declared capabilities, normalized catalog/meta/stream responses | The [protocol](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md) describes hosted HTTP add-ons. The Node SDK is not an on-phone Android plugin runtime. Existing Stremio add-ons are not automatically compatible with an audiobook-specific contract. |
| [Mihon](https://github.com/mihonapp/mihon) — Apache-2.0 | On-device source extensions, install/update flows, source identity | APK/dynamically loaded source code is an explicit trust decision. A signature identifies a publisher; it does not sandbox the extension. |
| [Aniyomi](https://github.com/aniyomiorg/aniyomi) — Apache-2.0 | Media-oriented extension ecosystem | Another source/player separation reference; avoid inheriting unrelated anime/manga domain assumptions. |
| [Audiobookshelf](https://github.com/advplyr/audiobookshelf) — GPL-3.0 | Audiobook metadata, series, scanning, chapters, library behavior | Server product; use ideas or compatible contracts rather than require a home server. Its custom metadata provider specification is narrower than the proposed book/recording/offer model. |
| [Shelfmark](https://github.com/calibrain/shelfmark) — MIT | Separate metadata search, acquisition providers, and download clients | Self-hosted Python application, not an Android library. Useful reference for the smart result picker and provider responsibilities. |
| [Audnexus](https://github.com/laxamentumtech/audnexus) — GPL-3.0 | Existing audio metadata service | Maintained fallback; recommends AudiobookDB for new projects. Do not deploy its database/server stack on the phone. |
| [abs-audiobookdb](https://github.com/H2OKing89/abs-audiobookdb) — MIT | Small example of AudiobookDB metadata mapping | Early Audiobookshelf adapter, not a mobile dependency. |

### Audible and lower-priority references

| Project | Assessment |
| --- | --- |
| [BookLibConnect](https://github.com/audiamus/BookLibConnect) — GPL-3.0 | Useful starting reference supplied by the user, but a C#/.NET desktop implementation, not a ready Android package. Observed repository activity and latest release were much older than several alternatives below. |
| [AAXClean](https://github.com/Mbucari/AAXClean) — GPL-3.0 | More focused, actively maintained C# implementation for AAX/AAXC and related formats. Demonstrates lossless processing/remuxing; do not assume every book requires CPU-heavy re-encoding. Still needs an Android implementation strategy. |
| [AudibleApi](https://github.com/rmcrackan/AudibleApi) — AGPL-3.0 | Current C# account/protocol reference. Unofficial integration; actual account flow must be tested. |
| [mkb79/Audible](https://github.com/mkb79/Audible) — AGPL-3.0 | Python reference for Audible's unofficial API. Embedding Python is not the default Android plan. |
| [Libation](https://github.com/rmcrackan/Libation) — GPL-3.0 | Mature desktop library/download workflow reference; not a drop-in phone library. |
| [audiobookbay-automated](https://github.com/JamesRy96/audiobookbay-automated) — MIT | Example of a source-specific search adapter. Treat such HTML/indexer integrations as replaceable; do not make them the canonical book catalog or put their transfer logic into plugins. |
| [Readarr](https://github.com/Readarr/Readarr) — GPL-3.0 | Retired and archived. Its README describes broken metadata and a stalled migration. Do not start a new core on it. |
| [odmpy](https://github.com/ping/odmpy) and [libby-calibre-plugin](https://github.com/ping/libby-calibre-plugin) — GPL-3.0 | Older protocol/workflow references. Current loan download compatibility was not verified; they are not evidence that modern Libby loans can be imported into this player. |
| [FFmpegKit](https://github.com/arthenica/ffmpeg-kit) | Archived. Do not select the old package merely because older Android conversion examples use it. Evaluate maintained packaging or Media3 capabilities against the actual required conversion formats. |

## Transfer and storage implementation notes

Use one core queue and user-facing state model, with separate adapters for native torrent transfers, resumable HTTP files, and Media3 streaming downloads. The queue should represent both remote preparation and local transfer. Distinguish downloading, packaging, copying into the chosen folder, and ready to play offline.

HTTP resume requires server support and unchanged content validators. Torrent resume requires persisted engine state and available partial data. Streaming download state requires both the manifest selection and cached segments. A generic “resume supported” flag must not hide these differences.

On Android, [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) lets the user grant access to a folder and persist that grant. Store document URIs, not invented filesystem paths. Native libraries cannot necessarily write to arbitrary document-provider URIs. Use app-controlled staging when needed, then publish verified files into the selected folder; account for temporary double storage use.

Media3's offline downloader writes its cache format. For a single portable audio file, separately validate a remux/packaging path for the actual stream/container/codec. Preserve chapters and audio quality where possible. [Media3 Transformer](https://developer.android.com/media/media3/transformer/supported-formats) is a candidate to evaluate, not an already-proven universal stream-to-M4B exporter.

Handle modern [foreground-service time limits](https://developer.android.com/develop/background-work/services/fgs/timeout). On Android 15+ the documented background `dataSync` budget is not an unlimited all-day torrent service. Persist and recover work, use the appropriate user-initiated transfer mechanisms where supported, and test long downloads under current target-SDK rules. Playback and downloading have different lifecycle requirements.

## Build order and proof points

1. Define the source contract, book/recording/offer identities, and persistent library states. Keep it small enough to implement two real sources without a general-purpose framework.
2. Prove the core on an Android device: Media3 playback and speed/pitch, an HTTP audio file into a chosen folder, a selected-file torrent with kill/restart recovery, and a supported VOD stream saved offline. Separately prove portable stream export.
3. Add the local library, chapters, sleep timer/shake behavior, history, and “remove audio / keep record.” Verify revoked folder access and missing files do not erase listening history.
4. Integrate AudiobookDB and authenticated Hardcover, with field provenance and defensive matching. Add local follows and explainable recommendations.
5. Add TorBox resolution through the existing core HTTP engine, along with source-independent search/result picking. Implement expiring-URL refresh and remote-job recovery.
6. Add independent-store/publisher discovery and purchase/import flows, plus Deichman/Libby and Biblio availability or external links where access permits.
7. Ship an installable source format and a small example plugin. Keep the same transfer contract used by built-in adapters. Expand execution options only when real providers require them.
8. Investigate the Audible account/download/format path after the library and all three core transport paths are proven. Desktop reference repositories do not remove the Android porting work.

The near-term uncertainty is provider access and data quality, not whether Kotlin can play audiobooks. The riskiest technical prototype is reliable background transfer plus ordinary-folder storage across native torrents and segmented streams.
