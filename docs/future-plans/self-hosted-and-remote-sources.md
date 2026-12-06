# Self-Hosted Libraries, OPDS, and Remote HTTP Providers

Proposal for expanding Kvekk's Play-compatible **"Gather all your audiobook sources in one app"** direction without adding executable plugin code or invasive app permissions. This is a planning document, not a shipped feature.

## 1. Self-Hosted Server Adapters (Needs Real-Server Testers & Feedback)

- **Plex** (audiobook libraries and collection/series metadata)
- **Jellyfin** (audiobook libraries, user auth, playback reporting)
- **WebDAV** (generic directory browsing over HTTPS with Basic/Bearer auth for NAS boxes, Nextcloud, and personal servers)

### Important prerequisite before building
Unlike Audiobookshelf, Kvekk's maintainer does not run every Plex, Jellyfin, or WebDAV layout full-time. Building these integrations *well*—handling multi-disc folder quirks, chapter tags vs cue files, cover discovery, transcoding fallbacks, and bidirectional resume sync without corrupting server state—requires **active community testers with real self-hosted libraries and concrete bug/layout feedback** (following the native capability & scoped transport contracts in [source-plugins.md](../architecture/source-plugins.md#native-source-extensions)).

## 2. OPDS (Open Publication Distribution System)

Saved for future consideration alongside user demand validation (prioritize only if listeners/testers actively request OPDS catalogs over self-hosted media servers or Remote HTTP providers).

### Data Flow (One-Way Pull Only)

```text
OPDS Server (Calibre-Web, Kavita, Komga, BookLore, Standard Ebooks, IA...)
   │  1. GET catalog feed (Atom XML for OPDS 1.2, JSON for OPDS 2.0)
   │     ← optional HTTP Basic / Bearer auth (ephemeral via ScopedHttpTransport)
   ▼
Kvekk OPDS Adapter
   │  2. Browse navigation feeds (New, Authors, Series, Shelves) & pagination (rel="next")
   │  3. Global Discover search via OpenSearch template (rel="search")
   │  4. Download playable audio acquisition (M4B / MP3 / multi-track / ZIP)
   ▼
Kvekk DownloadCoordinator → User's SAF Folder → Media3 Player (progress stays local)
```

*Standard OPDS does not report playback progress back to the server; listening position, bookmarks, and finished state remain local in Kvekk.*

### Implementation Requirements

- **OPDS 1.2 (Atom/XML) & OPDS 2.0 (JSON):** Parse OPDS 1.2 feeds using Android's built-in `XmlPullParser` (no new parser library) and OPDS 2.0 `application/opds+json` / `readingOrder` audio manifests.
- **Strict audiobook filtering:** Most OPDS feeds mix EPUB/PDF ebooks with audiobooks; filter entries to playable audio links (`audio/mp4`, `audio/mpeg`, `audio/ogg`, `audio/x-m4b`, `application/audiobook+zip`, or OPDS 2.0 audio manifests).
- **Acquisition paths:** Route single files via `HttpDownloader`, multi-track manifests via `HttpSetEngine`, and `.zip` / `.audiobook` archives through bounded zip-slip-safe extraction validating audio entries before publishing to SAF.
- **OpenSearch & pagination:** Auto-discover `rel="search"` (`application/opensearchdescription+xml`) for global Discover queries and follow `rel="next"` links on demand.
- **Auth, covers & multi-catalog UI:** Reuse `ScopedHttpTransport` + `AndroidSecretStore` for Basic/Bearer auth (never persisting secrets in Room/backups), an authenticated Coil cover fetcher, and a multi-catalog "Add OPDS Catalog" `NativeSourceUi` screen with connection/audio-count preview.
- **Play & App Store safety:** Read-only HTTPS standard feed parsing with zero executable plugin code.

## 3. Stremio-Style Remote HTTP Provider Protocol

Extend the plugin ecosystem beyond static JSON/HTML manifests by defining a stateless **Remote HTTP Provider Protocol (v2)**:
- A community plugin is an HTTPS endpoint (`GET /manifest.json`, `/search`, `/book/{id}`, `/resolve/{id}`) hosted by the addon author (e.g. Cloudflare Worker / home Docker) that returns standardized Kvekk JSON metadata and direct/HLS/DASH audio links.
- **Play Store & iOS compliant:** Kvekk never downloads or executes third-party JS/DEX/WASM code; the app remains a strict HTTP JSON client.
- **Zero Kvekk-operated server cost:** Addon authors or self-hosters operate their own endpoints; Kvekk only specifies and validates the HTTPS contract.
