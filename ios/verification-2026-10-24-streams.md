# Finite native stream acquisition — 24 October 2026

Base: `8859591`. This containing commit adds a bounded follow-up to the [verified parity repair](verification-2026-10-24-followup.md); prior tests and artifacts retain their original scope. It does not claim full Android parity.

Manual Audio URL now accepts finite, unencrypted AAC in fragmented MP4: HLS media playlists with one MAP and ENDLIST, or static DASH with one audio SegmentList and explicit URLs. It assembles validated parts into one saved audio file through the existing guarded download queue. Private entered URLs stay in Keychain, with opaque locator IDs in the queue. Cold retry refreshes the manifest and resets staged parts when its ordered identity changes. Targets, cancellation, allowed-network policy, redirect bases and size limits remain checked. Internal fragment names are hidden in the queue. Bookmark notes/location now use semantic secondary text, and invalid manual URL wording is clearer.

Unsupported forms fail explicitly: HLS master/live/encrypted/TS/ranges/discontinuities; DASH BaseURL/templates/DRM/ranges or multiple recordings. Use the final manifest URL: redirects that change its base are rejected. Limits include512KiB manifests,10000media parts,4MiB initialization,128MiB each media part and16GiB aggregate. Built-in providers do not yet emit these manifests; this path is manual entry.

## Actual checks

| Check | Result |
|---|---|
| Focused native gate | **73 unit methods passed**: parser9, finite download10, actual finite playback2, manual5, DownloadStore18, general network5, PlaybackService21, protected download3. |
| Player UI | **1 journey passed**: named bookmark/edit/delete confirmation and three time labels; adopted semantic note/location contrast rendered and independently approved. |
| Persistent stream fixture | **1 additional integration test passed**: original init+4media parts through injected transfer events, validation/assembly and persisted Ready queue; native app relaunch observed one saved file, Play opened native player and natural completion followed. |
| Decode/playback | Both original HLS/DASH fixtures fully decoded133056frames at44100Hz. Native PlaybackService advanced beyond0.25s, sought1.5s and advanced beyond1.8s, then paused. This is actual engine evidence rather than a callback-only claim. |
| Generic iPhone | Unsigned device build succeeded; no hardware installation. |
| Preservation-safe Review update | Matching bundle/ad-hoc identity checked; in-place Xcode host update and pure CatalogRules1 passed. Actual312-book Dark library and Lobsters paused0:57 retained. No uninstall, account refresh, license or payload request. |

Tests used QA `EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C`, iOS26.5, UUID namespaces. Review `064DF880-903C-44BA-AD92-EFD8C06717D8` data stayed intact. Physical XS remains unsupported/unverified. No Android version/tag/release or CI monitoring.

Logs/results: `/tmp/myaudiobooks-ios-parity-20261024/remaining-parity/stream-{gate,queue-fixture,review-upgrade}.{log,xcresult}` and `stream-device-build.log`. An isolated macOS AVAssetWriter proof preceded implementation; app fixtures are original generated tones with bundled provenance. Queue transport is injected, not real external stream HTTP; no paid/external payload was downloaded. The existing guarded transport and network tests establish separate request-policy behavior.

## Tested identities and rendered review

Source manifest SHA-256: `85dfc0672189f1207677b2a1c07c0805f50989f7139c8582357394fd655840d8`. Complete simulator app-bundle manifest: `d4d2ada85456184509c45b5691dab5984f2323cd41a457c8081dd4fe13f745b4`; unsigned iPhone: `a26568c4ec357c28647d8e57c0adedbfc01803f760eae31932b72395ea4f2fa1`. Manifests include the debug dylib and all bundle files, under the same scratch directory. Products: `ios/DerivedData/Build/Products/Debug-{iphonesimulator,iphoneos}/MyAudiobooks.app`.

Root independently inspected `stream-format-selector.png`, `stream-queue-ready.png`, `stream-ready-play.png`, `stream-captures/named-bookmark.png` and `stream-form-scrolled.png`. Format choices, one-file Ready state, Play/Delete and semantic bookmark metadata are readable without clipping. A requested recheck confirmed Download audio scrolls fully above the mini-player (button bottom0.818, mini top0.844). `stream-review312-preserved.png` records the retained library; the post-launch accessibility tree retained paused0:57. No broader visual/performance/hardware claim is made.

Only the two simulator services used were stopped after saving evidence; apps and data remain installed. Remaining formats, broader providers, external destinations, continuous folder watching, motion/performance and physical lifecycle/output need separate work.
