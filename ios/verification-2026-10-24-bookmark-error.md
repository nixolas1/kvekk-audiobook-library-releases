# Bookmark save-error recovery — 24 October 2026

BookmarkEditor now presents a native “Bookmark Couldn’t Be Saved” alert when its save callback throws. The localized failure and retry guidance are visible through the system alert. Dismissing the alert clears only the error; the editor dismisses only after a successful save.

The affected app compiled successfully. Twelve focused bookmark/history/player-care native cases passed. A separate scratch SwiftUI app hosted the exact production private editor and draft text unchanged, with only location/clock/palette value stubs and an injected first-save failure. Its separate app/data namespace did not touch the user’s library. This component fixture is not a claim about production theme rendering or VoiceOver speech.

Actual keyboard input changed both fields. The first callback received `EditedBo` and `EditedNote` and failed; the native alert appeared. After OK, both fields retained those exact values. Retrying saved the exact pair once and dismissed the editor: [receipt](verification-assets/2026-10-24/bookmark-error/verified-save-result.json), [first failure inputs](verification-assets/2026-10-24/bookmark-error/first-failure-keyboard-inputs.json), [editor source provenance](verification-assets/2026-10-24/bookmark-error/source-receipt.json). The earlier AX-only multiline input did not commit into the callback; it was excluded from the passing gate and replaced by actual keyboard entry.

Version0.4.4(10) contains this single production correction;0.4.3 remains immutable. No hardware-audio, actual VoiceOver announcement or hosted accessibility-audit execution is claimed.

## Signed release and remote delivery

[GitHub release0.4.4(10)](https://github.com/nixolas1/myaudiobooks/releases/tag/ios-v0.4.4-10) targets exact source `a803ceb9317032d8489ddf162751e7c0d402b916`. Optimized signed Release compilation passed; strict deep signature, monolithic executable, bundle/version, registered-device development profile and compiled icon were verified. IPA SHA-256 is `c1c7ee03ccf69ffc74159cd914b28f7b4399600ecf5de9eb23ba8026c90d3610`,12,182,769bytes. [Artifact receipt](verification-assets/2026-10-24/bookmark-error/artifact-0.4.4-10.json) and [GitHub digest](verification-assets/2026-10-24/bookmark-error/github-release-0.4.4-10.json) match.

The separate versioned HTTPS installer passed anonymous manifest and full-IPA digest verification; the link was sent before main publication. [Sanitized installer receipt](verification-assets/2026-10-24/bookmark-error/anonymous-installer-0.4.4-10.json) contains no capability URL. Older versioned installers remain intact. No0.4.4 phone installation, actual VoiceOver speech or hardware audio is asserted. Later evidence-only commits do not rebuild or replace this immutable binary.
