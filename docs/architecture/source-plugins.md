# Source integrations, core transfers, and storage

Android supports data-only installable manifests and app-compiled native adapters. The declarative runtime began in version 0.5.0 (16 October 2026); native adapter capabilities are a separate app-source boundary, not a new manifest runtime. Neither requires an app-owned backend. The catalog and all packages are published together in the separate `nixolas1/myaudiobooks-sources` repository; an identical snapshot is bundled in the app.

## Boundary

A source supplies search, source metadata, optional details, supported source-scoped authentication, and acquisition information. The app owns the library, HTTP execution, encrypted session storage, transfer queue, folders, torrent/TorBox, HTTP/chapter-file sets, HLS/DASH, and playback. A plugin does not download files itself or execute arbitrary code.

`SourceStore` loads installed manifests through a runtime factory. `SourceRegistry` connects discovery, accounts and acquisition. AudiobookBay is installed as `audiobookbay.source.json` and runs through `HtmlCatalogSource`; there is no ABB dispatch in registry search/resolution. Audible remains a native client because its device registration/licensing protocol is not represented by these runtimes. Audiobookshelf also requires app-compiled account/media/progress behavior. AudiobookDB remains a built-in catalog. The [native extension guide below](#native-source-extensions) owns the compiled-adapter path; it does not grant those features to installable manifests.

| Runtime | Implemented capabilities | Examples |
| --- | --- | --- |
| `declarative-json` | JSON-path search, safe URL templates, structured field extraction, details, external product/loan links, ordered HTTP-file resolution | LibriVox/Archive, Open Library, Deichman/Libby |
| `declarative-html` | Bounded CSS extraction and transforms, form authentication, verified cookie sessions, book-detail torrent/infohash resolution | AudiobookBay; a differently shaped synthetic site proves the runtime is independent of ABB |

See the [JSON guide](../development/declarative-plugins.md), [HTML guide](../development/html-source-plugins.md), and [marketplace README](../../marketplace/README.md) for authoring and installation.

## Discovery and book identities

Discover searches all installed sources by default, with up to four concurrent requests, per-source timeouts, incremental results and isolated failures. A source chip narrows the query. Search is explicit rather than sending every keystroke to every provider.

Matching normalized title and author share one card. Different titles, authors and unknown-author results stay separate; only an explicit `(Unabridged)` or `(Audiobook)` suffix is removed for matching. This intentionally misses some equivalent editions instead of collapsing sequels. The source chooser preserves each offer's narrator, duration, release date, price and availability. Cover/description fallback can use another matching offer. Missing audio is not inferred from an ebook metadata match.

Work grouping is a presentation aid, not permission to merge private-server accounts or recordings. A native server adapter must map its endpoint/connection/account/library/item namespace to a stable local book and preserve that identity independently of title/author grouping.

Saving or acquiring an ordinary matched public-catalog work can reuse an existing library record. The chosen transfer reference is kept for redownload, while history remains on the original local record. This is conservative work matching, not a complete ISBN/ASIN/edition identity graph. Existing local follow-based ranking is retained; curated recommendation feeds and richer series matching remain future work.

## Downloads and files

Acquisition plans return HTTP files, torrents, supported stream manifests, protected native audio references, external actions, pending status or unavailability. The core handles the plan. The bundled Libby source has a library picker under Profile → Sources. Public name/city search uses `locate.libbyapp.com/autocomplete/{query}`; selecting one result resolves its canonical Thunder `preferredKey` before saving it. The adapter applies only to the unchanged bundled package and leaves its installed bytes intact. Deichman remains the default. Each result keeps `libraryKey:titleId`, its library attribution, and a library-specific title route even after the selection changes; legacy numeric IDs remain Deichman. Discovery caches include the selected library. The core targets the installed Libby Android app first, with an HTTPS fallback when the app cannot handle the intent. Borrowing uses the Libby app’s existing library cards; this does not import loans or authenticate a browser session.

`HTTP_SET` jobs persist a source/book reference and re-resolve links on every run. They download every chapter, validate audio and any supplied size/hash, stage privately, then publish the full set to the selected folder as one audiobook. Declared playlist order takes precedence over alphabetical chapter titles. Positional filenames preserve order after rescanning. The staged checkpoint stores descriptors and completion data, never resolved URLs. A changed descriptor invalidates earlier staging; unchanged names/sizes/hashes cannot detect an upstream replacement with identical descriptors, so providers should supply stable identities and integrity data where available.

Torrent and TorBox file pickers and natural disc/chapter ordering remain in core. HTTP and torrent audio become ordinary files in the user's chosen folder. HLS/DASH offline packages remain clearly identified as app-managed packages. Finished/emptied library entries survive audio removal and source removal.

## Accounts and installation

Marketplace browsing is local or a bounded HTTPS catalog fetch. Each listing includes version, purpose, package URL and SHA-256. The fetched manifest must match the checksum, ID and version before installation review. The review shows domains and capabilities, including external cover-image permission. A custom catalog's checksum protects consistency, not publisher identity.

Only declared source domains are used for plugin requests. Form credentials are used for sign-in and discarded; verified cookies are encrypted under the plugin ID. Stored sessions are bound to their cookie hosts. The previous native ABB cookie format is migrated only for its exact former source ID and origin. A plugin with changed account boundaries cannot inherit the old account. Removal signs out and keeps the library/downloads. Previewing a manifest does not instantiate an account client or modify saved sessions.

Bundled packages install once. Uninstalled packages do not silently reappear. Updates are explicit reinstalls through the same review. Packages and catalogs may be served unchanged by raw GitHub, GitHub Pages, or a custom HTTPS host. A private GitHub repository is an archive, not an anonymous URL the app can fetch; the included marketplace works without GitHub credentials.

## Native source extensions

Use a manifest when the existing JSON/HTML runtime can honestly express the provider. Use a reviewed app-compiled adapter when a protocol needs unsupported authentication, authenticated media, private account identity, licensing or synchronization. A native adapter is Kotlin shipped with the app; catalogs cannot install it, execute arbitrary code or introduce API-key/header support into a manifest. A missing manifest capability remains unsupported until a separately scoped runtime change is implemented and verified.

### Register capabilities, not provider checks

The core contract is [`NativeSourceIntegration`](../../app/src/main/java/app/mybooks/sources/NativeSourceIntegration.kt), dispatched by `NativeSourceRegistry`. Each integration declares a stable `sourceId` and only the optional capabilities it implements:

| Capability | Adapter responsibility | Core responsibility |
| --- | --- | --- |
| `catalog: CatalogSource?` | Query the provider and return truthful recording-specific metadata. | Existing discovery aggregation, source selection and result presentation. |
| `catalogImport: NativeCatalogImport?` | Import an offer using the provider's exact recording/account identity; return its stable local `Book`. | Route the action without a provider-ID special case. Ordinary stateless catalog fallback remains separate. |
| `downloads: NativeDownloadCapability?` | `enqueue`, `resolveFiles` and `attachDownloaded`: create an opaque source reference, re-resolve fresh media and attach the completed result to the intended existing book. | Durable queue, staging, ordered file validation, SAF publication and normal transfer states. |
| `playback: NativePlaybackCapability?` | Prepare an explicit resume, supply optional chapters and record captured playback events. | Player/service lifecycle, output readiness, actual playback and event capture. |
| `lifecycle: NativeSourceLifecycle?` | Start bounded provider recovery/sync work and honor connection/account cancellation. | Supply the application scope once; `start(scope)` returns failed source IDs so one provider's startup failure does not prevent others from starting. |
| `playbackDataSources` | Register factories for unique provider media schemes with scoped identity/authentication. | Scheme dispatch and the existing ordinary-media fallback. |

The application composition in `AudiobookApp` builds the integration registry and supplies native catalogs to `SourceRegistry`. Register a new provider there, with its own adapter files; do not add `if (sourceId == …)` branches to shared App actions, `HttpFileInput`, transfer engines or player/service code. Source IDs and playback schemes must be valid and unique; provider schemes must not replace core HTTP/file/content or protected-media schemes, and a native catalog ID must match its integration ID. The paired UI and integration registration must use the same source ID. An absent optional capability is not a reason to call another provider or silently reinterpret a registered native locator through the generic resolver. Registered download locators use `sourceId:payload`; their payload is opaque, bounded and non-secret.

Compiled UI is an optional, separate [`NativeSourceUi`](../../app/src/main/java/app/mybooks/ui/sources/NativeSourceUi.kt) binding. `card()` returns `SourceCardPresentation`; `Management` supplies the provider screen; `BookActions` and `artwork` extend book controls and Coil registration where needed. A catalog/download-only adapter can omit the UI binding entirely. Shared Sources cards and generic navigation consume these hooks only when supplied; `SourcePresentation.kt` remains the existing provider-presentation fallback rather than a reason to add each new native adapter to that file. Keep status reactive to the real connection, keep transient UI/coroutine lifetime keyed to the book, and show actions only when supported. A catalog capability controls participation in discovery; core registration alone does not invent a public catalog or an authenticated account.

### Keep authenticated transport ephemeral

[`ScopedHttpTransport`](../../app/src/main/java/app/mybooks/downloads/ScopedHttpTransport.kt) is a trusted native transport seam, not a headers field in a manifest or durable job. `HttpFileInput.transport` lives only in the current resolution/download call. The adapter implements `validate(url)` and `open(url, headers)`, restricting requests and redirects to the approved origin/path boundary and resolving current credentials privately. Core headers such as Range/If-Range remain transfer inputs; bearer tokens, cookies and signed/private URLs must not be written to job checkpoints, Room audio URLs, diagnostics or portable backups.

`ScopedHttpResponse` separates request cancellation from response ownership: cancel the underlying request when the operation is cancelled, and let the caller close its response. Do not race a buffered response-body close from another coroutine. Preserve the generic downloader's validation/resume behavior when no native transport is supplied. Stable file identities/revisions must invalidate incompatible partial staging without persisting resolved credentials.

### Preserve identity and listening meaning

- Namespace remote state and caches by the validated endpoint, connection/account and remote library/item identity. Verify account identity before reusing retained mappings; never relink by title, hostname similarity or the greater position.
- Capture `NativePlaybackEvent` on the playback looper. Listening intervals require actual output advancement; buffering or a play request is not listening. `eventAt`, actual first `startTrack`/`startPosition`, elapsed listening and completion/seek intent have different meanings. A seek distance or playback speed cannot be substituted for elapsed listening time, and later sync time cannot replace event time.
- Persist provider outbox/baseline/conflict/uncertain state before sending it. Account/generation checks apply after suspension and before local commit as well as before requests. Cancellation must close the old scoped client; old work must never acquire a new account's client halfway through a write. Pull remote resume only at an explicit idle boundary or after an explicit active-playback choice.
- Keep original local assets and completed downloads through disconnect; removing a local entry must not invoke a server media delete. Optional artwork failure must not block import/listening; private caches need scope/generation guards before cache hits and commits. A local file URI is not evidence of a network-disabled test.
- Upload eligibility, ingest confirmation and receipts remain provider policy, not an automatic generic “upload then link” promise. Require explicit intent, retain originals, distinguish accepted bytes from scanned media, preserve ambiguous receipts and prevent blind replay/overwrite. A provider lacking conditional writes still has a concurrent-write race; no larger-position rule resolves it safely.

### Prove the seam with a second native fixture

A reusable contract needs a second synthetic native adapter, not just a renamed Audiobookshelf test. Give it another source ID, locator and media scheme; register it through the same `NativeSourceRegistry`; and exercise catalog import, download resolution/attachment, playback preparation/chapters/events and lifecycle/scheme dispatch through generic callers. The fixture must work without editing provider conditionals in shared UI, transfer models or playback. `NativeSourceUiTest` supplies the separate fake-provider card/management-route proof; core registry and transport fixtures supply dispatch/HTTP proof. None of those names alone imply the tests were run. Core proof lives in `NativeSourceIntegrationTest` and `ScopedHttpTransportTest`; use the generic `NativeDataSourceFactory` and `ConfirmedOutputClock` boundaries rather than provider-named core helpers. Test unsupported optional capabilities and unregistered fallback separately, including malformed/duplicate IDs, mismatched catalog IDs, reserved schemes, immutable registration snapshots and isolated lifecycle failure.

Transport fixtures must prove scoped authorization, redirect rejection, cancellation and ordinary-source fallback without leaking credentials or weakening generic HTTPS policy. Identity/event fixtures must cover stale generations, another account, detached/deleted books, seek/backward/completion semantics and preserved original assets. Use actual output-backed player fixtures for output claims and app/SAF journeys for queue/publication claims; unit dispatch tests alone do not establish either. Record the exact contract/test names and results in the existing dated verification document rather than copying a permanent test-count claim here.

This extension guide is a boundary and contribution contract, not a claim that every optional combination, provider upload flow, process-kill case or native client has been verified. The current extraction leaves Audible licensing/protected playback and serialized reference formats unchanged; it does not introduce a generic licensing engine, new transfer formats or a dynamically loadable plugin ABI. The [Audiobookshelf scope/evidence](../future-plans/audiobookshelf.md) records that adapter's actual capabilities and remaining limits. The declarative restrictions below remain unchanged.

## Current limits

- No arbitrary JS, WASM, dynamic Android code, OAuth interpreter or generic signed-request engine. Unsupported manifest capabilities fail at install.
- HTML acquisition currently resolves torrents; JSON acquisition supports files and external actions. Basic JSON `audioUrl` mapping can hand HTTP/HLS/DASH/magnets to existing core transports.
- Manifests still have no generic authenticated HTTP headers in acquisition plans. `ScopedHttpTransport` is compiled native app code only; protected protocols still need an explicit reviewed adapter/core extension.
- Deichman borrowing happens with the provider. The plugin supplies real metadata and exact links, not account import or full-book preview downloads.
- Public upstream APIs/HTML can change. Failed sources do not suppress the remaining global results.
- Marketplace indexes have no cryptographic publisher-signature or automatic-update mechanism yet.
