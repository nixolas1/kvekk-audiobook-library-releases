# Discover series read selection — 24 October 2026

Tested source: integrated main `1071458` plus the feature in the containing commit. Native source/project/test manifest SHA-256 `2535d69dfbacf62edf23fc6b018cad4f5c5a483cc693affe2359a125d9d5ed78`. [Artifact manifests](verification-assets/2026-10-24/series-read/artifacts.json) hash sorted relative paths, NUL, then file bytes. App version remains 0.3.2 (5); this is a source feature handoff, not a versioned device release.

## Behavior

Discover → Next in your series → ellipsis offers **Mark books read…** and **Not interested**. The native sheet merges known same-series/same-author works from the library and enabled source lookup, starts with every book selected, and retains user deselections when new results arrive. Save marks selected existing works finished or adds selected metadata-only works; unchecked books, existing audio, listening position and recording facts remain unchanged. Cancel discards the draft. The next unread known volume remains eligible in Discover, including results retained from earlier series selections. Catalog completeness is explicitly qualified in the sheet.

## Actual verification

Xcode 26.5 (17F42), native SwiftUI/KMP, iOS 26.5 QA simulator `EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C`. Only isolated UUID `-qa-library` databases were used. Review simulator, personal library, accounts and audio were untouched. No uninstall/reset occurred.

- `python3 scripts/build_ios.py test --destination 'platform=iOS Simulator,id=EBBB9165-34C6-4E50-B2C3-DBCD857A6B2C' --only-testing MyAudiobooksTests/SeriesReadSelectionTests --only-testing MyAudiobooksUITests/SeriesReadJourneyTests --result-bundle /tmp/mybooks-series-read/focused-long.xcresult` — exit 0, **5 unit methods and 1 UI journey passed**, zero failures. Unit checks cover order/deduplication, series/author exclusions, late-result deselection retention, selected-only persistence, previously finished unchecked works, saved audio/progress/recording facts, distinct-series title collisions and invalid-batch atomicity. UI checks cover initial selection, other-series exclusion, Select none/disabled Save, Select all, latest-book uncheck, Cancel/reopen, Save/next unread and persistent relaunch.
- `python3 scripts/build_ios.py device-build` — exit 0, unsigned generic iPhone compile succeeded. It did not sign, install or publish an app.
- Argent interactions and screenshots inspected the actual normal-text Discover row/menu and light/dark sheet with a fully wrapped long title. [Frames](verification-assets/2026-10-24/series-read/). An independent fresh-eye visual review passed; no remaining clipping or hierarchy defect was found.

The first compile exposed an overly complex SwiftUI expression; extracting a row view fixed it. The first UI run used an obsolete TabBar selector; the test now targets the custom navigation button. Actual interaction exposed coactivation of the two automatic List-row bulk buttons; explicit borderless styles and 44pt minimum heights corrected it, and both actions passed the final journey. A transient empty Argent accessibility tree recovered after scoped QA service restart/relaunch. Final rendered verification inspected the corrected artifact. Verbose logs/results remain under `/tmp/mybooks-series-read/`.

## Delivery limits

No compatible reachable phone is available: the discovered paired iPhone XS runs iOS 18.7.4, below the app's iOS 26 minimum. The local keychain has no valid code-signing identity. Therefore no physical update, signed artifact, playback claim, release tag or hosted iOS deployment occurred. A newer immutable `ios-v0.4.1-7` exists on a divergent branch; it was inspected, not overwritten or merged. Current remote main was fast-forwarded to `1071458` before final checks, preserving its unrelated changes. Android was not changed by this feature and no Android release was triggered.
