# Native parity branch integration — 24 October 2026

Integrated main `f7cbfb7` with `feat/ios-listening-parity` `923dbae`. This record describes the merged tree, separately from either branch's historical device evidence.

## Resolution decisions

- Kept the feature listener presentation, catalog deadlines/cached grouping, source acquisition and broader offline preparation. Preserved main private manual-link storage/retry, bounded finite stream pipeline, bookmark capacity, history journal migration, time choices and additional library sorts.
- Both internal stream formats share the queue, with separate validated acquisition authorities. Corrupt mixed manual/provider-stream ledgers and mixed manual/direct enqueue are rejected.
- Centralized install-link validation on the stricter router and kept one install sheet. Main Root owns observable natural-completion presentation and consumes each completion once; App only marks the completed book finished. The attempted duplicate App presentation path failed actual playback and was removed.
- Bookmark titles trim and blank titles fall back to their captured time. Existing note bytes and 10,000/100,000 character storage bounds remain intact.
- Fixed duplicate Swift source basenames, split a compiler-heavy Series picks key, restored descriptive Library Play labels, and put the active retained tab above hidden tabs with child accessibility isolation.

## Checks

- Android and shared source/configuration diff from premerge main is empty. `:app:compileDebugKotlin :shared-core:allTests` succeeded using existing Gradle outputs; this is compile/test compatibility evidence, not Android runtime verification.
- Protected-audio Python tooling: 2 tests passed.
- Native simulator build and selected unit gate: 102 methods executed, 101 passed, 1 explicitly skipped, 0 failures. Skip: `PlaybackParityHostedAudioTests.testPreparedMultipartStreamActuallyPlaysAndSeeksAcrossBoundary` requires a UIApplication audio host. Both original finite HLS and DASH native playback advancement/seek tests passed; broader provider stream decode/remux, manual/direct retry, discovery/catalog deadlines, bookmark/history/time settings and strict install-link tests passed.
- QA used only simulator `EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C` with isolated UUID library namespaces. Review's real library and physical devices were untouched. No Android/iOS release, physical installation or tag was requested or performed.

- Final `FinishedBookJourneyTests.testNaturalFinalAudioOpensFinishedDetailsAndListenAgainStartsAtBeginning` passed: original audio naturally finishes, Finished details open, audio-deletion confirmation dismisses without deleting, Listen again starts near zero and pauses. The custom progress control replaced the old UIKit-slider test API; the journey uses current forward controls. Confirmation cancellation uses accessibility frame geometry above the popover, rather than the center of its full-screen dismissal region. One final UI method passed; intermediate failed runs are not counted as passing evidence.
- Final native source manifest SHA-256: `9c0e36e5ed403001f7365f7c92588af6fb28fefd807708672bf580b8c14276e8`. Simulator app bundle manifest SHA-256: `02901f15b6f5e52ccd219fb355fc6c7980c9124108db4135256fa5f1980f67aa`. Manifests hash sorted relative paths, NUL, then each file's bytes. The unit gate precedes the final App/Root completion-only correction; the final UI gate compiles that final product tree and exercises the corrected path. No unsigned device build was repeated for this integration.

## Rendered review

Actual normal-text light frames and interactions were inspected on the isolated QA namespace. Root fresh-eye review passed Library/player, Discover empty recommendations, Profile, manual link entry, seeded Ready downloads, Finished details and the deletion popover. Primary playback/restart controls remain clear, labels/readability/spacing are coherent, and main three-time-label presentation remains visible. Captures: [integration frames](verification-assets/2026-10-24/integration/).

Adopted corrections: Library icon-only play controls gained descriptive labels; active retained navigation stacks gained stacking order and child accessibility hiding; completion presentation uses the proven observable Root owner. Rechecks established actual hittability, natural completion and Listen again. No new visual redesign was introduced by integration.

Nonblocking recommendations/limits: Library's `1 books` grammar remains; inactive custom top-bar headings and search labels can still appear in the accessibility snapshot despite hidden tab content actions being excluded. Full accessibility isolation is not claimed. Dark mode, broad provider compatibility and physical output/background behavior were not rerun. The Ready queue frame is seeded presentation evidence, not a new network download.

Logs and result bundles: `/tmp/myaudiobooks-parity-merge-20261024`.
