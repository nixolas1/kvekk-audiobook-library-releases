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

## 3. Optional remote HTTP providers and catalog results service

A future direct-APK protocol could let addon authors host `/manifest.json`, `/search`, `/book/{id}` and `/resolve/{id}` endpoints that return Kvekk JSON metadata and audio links. Authors or service operators would cover hosting costs, and listeners would not need to run a server.
Play could consider a fixed, audited catalog results service using only pre-reviewed provider endpoints. Provider adapters would run on the server, while Kvekk would consume validated JSON results without downloading executable plugin code.
A separate direct-APK option is opt-in GitHub repository discovery by topic. Authors could publish source JSON and an existing `marketplace.json` manifest with checksums, consumed by Kvekk's declarative client. This would require no listener-run or operator-run server. Play could retain reviewed or bundled sources. Arbitrary GitHub search would neither restore torrent functionality nor resolve content rights. This discovery proposal is not implemented.

No such service is implemented. Play currently uses bundled source definitions and connects directly to providers, while the direct APK also supports installed source plugins.
Moving adapters to a server does not establish Google Play or iOS compliance. Catalog rights, acquisition behavior and presentation still matter under [Google Play's intellectual property policy](https://support.google.com/googleplay/android-developer/answer/9888072?hl=en), which prohibits infringement and apps that encourage it.
