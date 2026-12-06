# Native iOS listener features — 6 November 2026

Status: all five selected additions are implemented. The integrated native run passed 122/122 tests; discovery, related recommendations, Audible retry and standalone Sound UI checks passed. Bookmark automation is partial with its final Edit-focus step verified directly on the same app/store; final source/artifact identities, neutral CPU and cleanup are verified. Earlier [background CPU/UI results](verification-2026-11-06-background-cpu.md) describe their own artifact, not the additions below.

The [implementation plan](../docs/development/ios-implementation-plan-2026-11-06.md#authorized-follow-up--all-five-listener-deltas) records ownership and acceptance. The [parity backlog](../docs/development/ios-parity-backlog.md) owns current feature status. The designated playback/build worker owned builds, tests, simulator interaction, counters and cleanup.

## Exact artifacts

Durable evidence root: `~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/`.

| Identity | SHA-256 / scope |
|---|---|
| Source files | `966e3139d3c7da7379cf5927e70c981c38fa4bf45285f8f71c8981a1a73de0bf`, uncommitted native work on `135f89765f6cfe391068941976a1c17ef0e36b91` |
| Final Debug executable | `7931eb710bc9e00668b8ed987420ae9c56b5734debaec002331947c5e89ec794` |
| Final Release executable | `769316ae3281697fa02eff7cdfdefc3f096b616a75938882c42cd69ea397e69a` |

Full manifests: [source](~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/final-source-identity.json), [Debug](~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/final-debug-identity.json), [Release](~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/final-release-identity.json). The source manifest explicitly records that the future Edit-selector correction was not rebuilt/rerun; app source/binary stayed unchanged for the direct existing-bookmark Edit check.

## Implemented scope

| Delta | Owning native files | Bounded implemented behavior |
|---|---|---|
| 1. Remote controls | `Playback/PlaybackService.swift`, `Playback/PlaybackPreferences.swift` | Next/previous use configured forward/back skips. Begin-seek performs one configured jump; release rearms it without a polling loop. Preserve pause state, progress and history; chapter UI remains separate. |
| 2. Discovery read actions | `UI/DiscoveryBooksView.swift`, `UI/Sources/DiscoverSourcesViews.swift`, `UI/DiscoverFeedProjection.swift`, `UI/DiscoveryProjection.swift`, `UI/SeriesReadSelection.swift`, `Data/LibraryStoreSeriesRead.swift` | Mark finished and series selection use canonical work identity, remove finished editions from retained recommendations, and preserve audio/progress instead of duplicating library entries. |
| 3. Bookmark entry and labels | `UI/BookmarksView.swift` | Name focus on editor entry, retained input, and chapter-relative position labels only for known chapter ranges; otherwise truthful file/time fallback. Saving/editing does not seek. |
| 4. Portable Audible estimate | `Accounts/Audible/{AudibleAPI,AudibleAccountService,AudibleDownloadInfo}.swift`, `UI/AudibleDownloadEstimate.swift`, `UI/BookDetailView.swift`, `UI/BookDetailMetadata.swift`, `UI/Sources/SourceViews.swift` | Signed High/Adrm metadata GET only, one compact estimate/unknown/retry state, recording/account/market-scoped cache and cancellation/stale-result guards. Encoded source bytes are not final prepared M4B bytes. No cross-recording persistence or new download/licence path. |
| 5. Compact sound controls | `UI/PlayerSettingsSheets.swift`, `Playback/{PlaybackService,PlaybackPreferences,AttenuationBalanceAudioUnit,SpeakerLoudness}.swift` | Bass/Treble first, saved advanced bands available, default-off five-level loudness. Apply only to positively identified built-in-speaker outputs, with bounded/ramped processing and bypass for unknown/external outputs. |

## Native gates

| Gate | Status |
|---|---|
| Frozen source manifest, base commit and artifact hashes | Recorded above; Release executable matches the CPU record |
| Integrated native compile/tests | 122/122 native tests passed; raw logs under the durable `logs/` directory |
| Remote skip/seek and pause/history checks | Included in the passing integrated native gate; physical headset behavior unverified |
| Canonical recommendation/series-read regression checks | Native gate and Discover/series-selection + related-recommendation UI checks passed |
| Bookmark focus/position presentation and native keyboard checks | New editor auto-focused Name, keyboard/caret and typing observed; note editing/save/chapter row reached. Automated journey later failed on the Edit selector label; direct same-app/store Edit-focus check passed. Future selector corrected but not rerun; no full automated bookmark pass claimed |
| Audible parser and signed-transport/cache tests | Three new parser/seven new service tests included in the passing native gate. Synthetic native known/unknown/retry UI checks passed; no live account proof |
| Speaker route/curve/ramp and sound-service tests | Passing native gate plus standalone Sound UI check; software route fixtures do not establish actual hardware behavior |
| Final default-off/neutral CPU check | 1.103770926% / 1.105122900%, mean 1.10445%; approximately 1.1% retained. Details below |
| Contextual normal-text native screenshots and bounded critique | Fresh critique/correction/recheck completed for supplied normal-light states; screenshot evidence below |

Affected test sources include `RemoteAndSoundServiceTests.swift`, `SpeakerLoudnessTests.swift`, `DiscoveryProjectionTests.swift`, `SeriesReadSelectionTests.swift`, `BookmarkPositionPresentationTests.swift`, `AudibleDownloadInfoTests.swift` and `AudibleAccountServiceTests.swift`. The native count is worker-confirmed. Four automated UI journeys passed across targeted runs: Discover home/series, related recommendations, Sound, and synthetic Audible known/unknown/retry. These were not one all-green combined run; bookmark automation stopped after Save/chapter row at the later Edit-selector mismatch, with its final step verified directly.

## Neutral background CPU

The final Release app used the same AAC fixture as the preceding CPU batch, on simulator `3E16AD9C-66C5-4AF0-B619-6B992FE45282`, with actual Home/background state and two approximately 22-second process-counter windows after warm-up. Persisted preferences were 1×, pitch 0, balance 0, EQ off with five zero gains, and loudness 0.

| Artifact | Window 1 | Window 2 | Mean |
|---|---:|---:|---:|
| Previous optimized CPU batch | 1.067368560% | 1.112028991% | 1.08970% |
| This all-five batch | 1.103770926% | 1.105122900% | 1.10445% |

The mean is about 1.35% higher relative to the preceding mean, but both new windows fall within the previous two-window range. This bounded result retains approximately 1.1% neutral playback CPU; it does not demonstrate a meaningful regression or further saving. The 0.5% target remains unmet.

The final measured PID was 26921. Saved position advanced 333.36161 → 377.55383 seconds with nine checkpoint revisions over 44.0191 seconds of counter windows. The same AAC SHA-256 is `6762913211af6164d72b547ecf0a412c08d7996a35ac6a4a02007c4e9337172a`. No Argent injection or injected performance bundle was present; remote XCTest automation-support libraries remained. This is simulator app-process CPU, not physical iPhone/battery or total media-server cost.

Exact evidence: [neutral CPU, sound preferences and progress](~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/neutral-background.json), [counter JSONL](~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/neutral-background-cpu.jsonl). The [previous CPU report](verification-2026-11-06-background-cpu.md) retains its original baseline, Files comparison and sampled profiles; those traces were not repeated for this feature batch.

## Audible evidence boundaries

The real request contract is signed `GET /1.0/content/{ASIN}/metadata` with `response_groups=content_reference`, `quality=High` and `drm_type=Adrm`. Synthetic transport tests assert the method/query/signature and absence of licence/activation/audio requests. Parser fixtures cover recording identity, portable codec and positive integral bytes. Account-generation/market/ASIN cache isolation, retry, cancellation and logout are service-test responsibilities.

Missing reference ASIN is treated as unknown rather than an invalid-response/download failure. This follows the existing Android parser's explicit identity boundary; no native fixture establishes identity-less size as safe. Unsupported or protected-HQ codecs never supply an estimate. Known size lives only in an account-scoped memory cache and is never written to recording metadata.

A DEBUG-only native presentation fixture requires a valid isolated `-qa-library UUID` plus `-audible-estimate-preview known|unknown|retry`. It displays an explicit **Synthetic Audible estimate preview** label in actual Book details using the same compact helper and format explanation. It needs no account credentials or network and is compiled out of Release behavior. Its screenshots prove presentation only, not signed API/account integration. The retry preview starts unavailable and becomes known after Retry; real HTTP error/retry and account switches require the separate synthetic service tests. No live paid-account or download action is required for these checks.

## Visual review

Durable native captures: `~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/captures/`. All inspected states are full-screen, normal-text, light simulator fixtures.

| Capture/state | Review result |
|---|---|
| `fixture-sound-primary-off.png`, `fixture-sound-speaker-level3.png` | Clear Bass/Treble first, More Bands disclosure, default Off and selected Level 3 with route-specific explanatory text. No physical routing/audibility claim. |
| `fixture-sound-expanded-bands.png`, `fixture-sound-advanced-three-bands.png` | Together show low mids, voice and presence controls reachable by normal scroll; labels/values remain aligned without clipping. |
| Discovery/related completion menus, series selection and next-unfinished captures | Actions readable with native wrapping; long series title fits its row, selected checks and Save/Cancel are clear, next unfinished candidate visible. |
| Synthetic Audible known/unknown/unavailable/retried captures | Honest synthetic label, source/download estimate wording and one compact state alongside existing help/actions. Unknown/error does not claim a size. |
| `fixture-bookmark-focused-chapter-editor.png` | Full keyboard and Name caret visible; listening-position chapter context, Save and Note remain clear. This proves observed simulator focus, not physical Mac keyboard behavior. |
| `fixture-bookmark-saved-chapter-row.png` | Saved title, note and chapter-relative label visible with distinct Edit/Delete actions. |
| `fixture-bookmark-edit-focused-manual.png` | Direct same-artifact, same-QA-store Edit check: Name caret/full software keyboard, existing note unchanged and `Finale, 0:00` chapter context visible. |

The single concrete critique finding was Retry inheriting the unavailable caption's secondary gray, making the action look disabled. The correction explicitly uses the theme primary color and retains its 44pt target. Final `synthetic-audible-unknown-estimate.png` was inspected and shows the readable brown Retry action. No further layout changes were adopted. Existing native menu multiline wrapping and expanded-form scrolling were accepted; no redesign or enlarged-text matrix was run.

Functional verdict: 122 native tests and the stated UI checks passed; the automated bookmark journey reached Save/chapter row then failed on the known Edit selector mismatch. Its final Edit-focus step passed direct same-app/store verification; the future selector was corrected but not rerun. No all-automated-UI pass is claimed. Visual verdict: changed supplied states passed the bounded final recheck. Request adherence: all five additions have bounded native evidence, with final identities/neutral CPU recorded and the stated automation, simulator, hardware and live-provider limits retained.

## Limits

No physical-phone installation, live paid-provider authentication/download, publication or release is authorized by these gates. Speaker classification/shape tests can prove software policy and bounded output, not actual speaker routing, sound quality or loudness. Simulator remote-command and keyboard automation likewise do not establish physical headset or Mac keyboard behavior.

Existing exclusions remain: new backup recovery/mutations, Audiobookshelf, protected-HQ acquisition, Android/website changes and hosted iOS distribution. Broad Android parity and the 0.5% CPU target are not established by this source batch.

Cleanup is verified in [cleanup.json](~/Documents/Codex/2026-11-06/kvekk-ios-listener-features/cleanup.json): task-owned playback stopped, the exact original DYLD environment restored, light appearance restored, no other simulators touched, no physical devices used and nothing published.
