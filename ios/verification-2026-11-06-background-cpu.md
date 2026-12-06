# Native iOS background CPU verification — 6 November 2026

Final optimized simulator playback averaged **1.0897% process CPU**, down **47.5%** from the original 2.0769% mean. The requested **0.5% target was not reached**. Final profiler exports and process-counter results are complete; their different measurement scopes are reported separately.

The [implementation plan](../docs/development/ios-implementation-plan-2026-11-06.md) records scope. The [parity backlog](../docs/development/ios-parity-backlog.md) owns feature status. This follow-up preserves the separate [earlier catch-up evidence](verification-2026-11-06-catchup.md).

## Exact artifacts and evidence

Durable evidence root: `~/Documents/Codex/2026-11-06/kvekk-ios-cpu/`. Raw logs remain there.

| Artifact | Identity |
|---|---|
| Source | Uncommitted native changes on `135f89765f6cfe391068941976a1c17ef0e36b91`; source-files SHA-256 `863ff2b2ede0b475605cefc4904ea8c9c4b7a9102382a28d812c1d3b11c7d99e` |
| Final Release executable | SHA-256 `2eeb8fc5335d838bd0c4685a7ff0b43a5c29cbd3103c21e2424d4785ae3b027f` |
| Final Debug executable | SHA-256 `d401513fb760329add932b10b48afaa2e1332236117f03de5554b724754b4746` |

Full file/bundle hashes: [source manifest](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/final-source-identity.json), [Release identity](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/final-release-identity.json), [Debug identity](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/final-debug-identity.json). The intermediate native-only artifact retains separate pre-gate identities; its metrics are not attributed to the final executable.

## Playback changes and checks

Neutral local 1× playback uses native `AVAudioPlayer`. Non-neutral effects retain a lazily created DSP engine graph. Playback/effect transitions preserve listening state. Presentation observation gates stop unnecessary background collection updates and refresh the retained Library on foreground return.

| Gate | Verified result |
|---|---|
| Final focused native run | 42 passed, including three new observation tests |
| Final native UI check | One foreground-return/default-B/cannon journey passed; returning from Home retained the collection and fixture without a stranded loading state |
| Earlier focused runs | Initial 54 tests: 53 passed and one assertion failed; corrected-helper rerun: 14 passed (five helper, three service, six maintenance). These overlapping runs are not summed into a unique final count |
| Background playback | Final PID 70169; saved position advanced 21.8124 → 65.9982 seconds with nine checkpoint revisions across two counter windows totaling 44.0201 seconds |
| Final profiler trace/export | Completed; sample weights and interpretation below remain separate from the counter CPU percentages |

Foreground XCTest candidate diagnostics measured AVPlayer at 1.612% / 1.589%, versus the engine at 2.113% / 2.066%. Those diagnostics are not the final AVAudioPlayer measurements.

## True-background CPU results

The worker used the same AAC fixture and simulator audio route, 1× playback, a 10-second warm-up and two calibrated process-counter windows of about 22 seconds. Home was actually observed. The test runner had exited during the counters. The final app had neither an injected performance test nor Argent injection; remote XCTest automation-support libraries remained present as in the baseline.

Simulator: `3E16AD9C-66C5-4AF0-B619-6B992FE45282`. Exact audio SHA-256: `6762913211af6164d72b547ecf0a412c08d7996a35ac6a4a02007c4e9337172a`.

| Stage/process scope | Window 1 | Window 2 | Mean |
|---|---:|---:|---:|
| Original Kvekk app process | 2.050402331% | 2.103306490% | 2.0769% |
| Native playback before presentation gates | 1.464926733% | 1.348279126% | 1.4066% |
| Final native playback + presentation gates | 1.067368560% | 1.112028991% | 1.0897% |
| Files host | 0.024317207% | 0.024048324% | 0.0242% |
| Files QuickLook audio extension | 2.950849687% | 2.988643636% | 2.9697% |
| Files + QuickLook combined | 2.975166894% | 3.012691960% | 2.9939% |

The intermediate native-only stage reduced the original mean by 32.3%; the final stage reduced it by 47.5%. Counter CPU is accumulated process CPU time divided by elapsed time, multiplied by 100.

Exact evidence: [original counters](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/normal-app-baseline.json), [intermediate native-only counters](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/normal-app-native-final.json), [final counters and saved progress](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/normal-app-presentation-final.json), [final counter JSONL](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/normal-app-presentation-final-cpu.jsonl), [Files comparator](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/files-comparator.json).

Files used the identical audio, route and Home conditions. Its file descriptor identified the AAC file, background samples showed active output/mixer/resampler stacks, and Pause appeared on return. Files exposed no accessible numeric source clock, so no numeric position advance is claimed. Music was not installed; no Safari comparison was needed.

## Final sampled profile

The final app trace contains 272ms of sample weight over about 57.7 seconds: AAC conversion 112ms, audio I/O 82ms and main thread 45ms. `LibraryStore.checkpoint(bookID:trackIndex:position:)` accounts for 42ms inclusive on the main thread, largely SwiftData/Core Data persistence.

The earlier native-only true-background trace had 162ms of main-thread sample weight over about 48.8 seconds, including 108ms in `AG::Graph::UpdateStack::update()`. That graph-update symbol was absent from the worker's queried final app stacks after presentation observation gates. These traces have different durations and use instrumented sampling; sample weights are not whole-process CPU percentages or a second counter comparison. Remaining main-thread activity was checkpoint persistence; no further avoidable hot path justified another change.

Evidence: [final profiler report](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/final-profile/native-profiler-20261106-155216-report.md), [raw CPU export](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/final-profile/native-profiler-20261106-155216_raw_cpu.xml), [final sample weights](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/final-profile/sampled-thread-weights.json), [earlier native-only sample weights](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/native-pre-presentation-profile/sampled-thread-weights.json).

## Native UI evidence

The user chose Library B after viewing both native alternatives. B is now the production default; A and the DEBUG variant switch are removed. Captures use an isolated one-book fixture at normal text size.

| Capture under the durable `captures/` directory | Light visual result |
|---|---|
| `fixture-library-selected-B-light.png` | Passed: stronger collection heading, one correct `1 book` count, readable current sort and compact source/display controls |
| `fixture-profile-centered-frog-light.png` | Passed: one visible centered branded frog below settings, no woodland scene or tab overlap |
| `fixture-profile-cannon-pressed-light.png` | Passed: frog remains visible and a separate emitted `Kvekk!` word appears to its left |

The Profile mark uses normal SwiftUI images with diagonal jaw masks; Canvas draws emitted words only. The still captures establish visible artwork and one emission, not full jaw motion or rapid-shot behavior. Corrected dark rendering remains unverified. The companion game was not tested in this follow-up.

## Limits

- These are simulator whole-process measurements, not physical iPhone CPU, battery, audible quality or routing results.
- Files requires both its host and QuickLook audio process in the comparison. Shared media-server CPU is excluded for both apps; the table is not total system cost.
- Automation-support libraries can affect scheduling and CPU. Their presence in both baseline and final app is explicit; these measurements do not represent an unattached physical production installation.
- The 0.5% target remains open. No release or physical-phone installation is claimed.

Cleanup is complete: task-owned playback stopped, the exact original DYLD environment was restored, and simulator appearance is light. No other simulator or physical device was used, and nothing was published. See [cleanup record](~/Documents/Codex/2026-11-06/kvekk-ios-cpu/cleanup.json).
