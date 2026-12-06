# Libby lending rows verification — 6 December 2026

## Artifact and scope

Android production source: `1dd7c53`; final fixture and assertions: `18cff15`. The isolated debug app was `app.mybooks.libbydesignqa`, version `2026.12.03.2`, code `111`. App APK SHA-256: `080286636afa015b17b4ae9aad3510afb0bafde1df09022bc89301801072b00f`. Test APK SHA-256: `3f9d2466478a05092ac017eee07b10945034102da4a6c46e44bec61851bfedbe`.

Verification used a newly created Pixel 6 API 36 AVD, `Kvekk_Libby_Dec06_QA`, at normal text size. Its app, library, accounts, circulation responses and transfers were synthetic. No real installation or account was cleared or replaced. This AVD was shut down after its captures were copied.

## Results

| Check | Actual result |
|---|---|
| Focused JVM: `*Libby*`, `*BookDetail*`, `*DiagnosticsTest` | Passed before the final Compose state propagation change |
| Final ordinary pre-push JVM gate | 1,718 tests, zero failures, two skipped live Goodreads tests |
| Final ordinary pre-push `:app:lintDebug` | Passed |
| `LibbyEditionRowsTest`, `LibbyManagementScreenTest`, `BookDetailSourceJourneyTest` | 33 passed in one run, 58.699 seconds |
| Complete `WebsiteGalleryCaptureTest` | Passed in one run, 69.749 seconds; 22 full-window captures |

The row checks cover two libraries sharing one recording card, light/dark presentation, mixed availability, a confirmed loan, signed-out connection, unknown availability, hold success/refusal, card choice, stale Hold-to-Borrow availability, and the exact confirmed loan handed to the download callback once. Borrowing was intercepted; a callback is not evidence of downloaded or playable audio.

Management checks cover signed-out setup, delayed initial sync/resume, title-scoped borrowed loans, persisted Play and in-progress Downloads actions, lending refusal/recovery, and rejection of missing or mismatched loan confirmations. The journey checks retain the actual detail sheet and its independent provider actions.

The final UI passes each collected immutable lending step into its library row. A fast circulation response can therefore update the visible result even when Compose does not render an intermediate busy frame. Hold assertions wait for the visible result rather than the mock request counter.

## Visual review

The actual detail header and Sources section were inspected together in light and dark themes. The contextual fixture preserves the centered cover/title, recording metadata, two distinct library rows, and the bottom Add to library / Interested actions. Both library names and their actions remain visible at normal text size. A separate review accepted those complete-screen captures.

The gallery uses current native source registry/adapters, staged Libby connection counts, current navigation artwork, a cloud-library badge, the native list selector, and the native cover editor dialog. The editor capture shows the original artwork and controls; it does not verify a completed cutout. [Screenshot provenance](../../website/screenshot-provenance.md) owns public image hashes, fixture identity and encoding details.

## Evidence and limits

Task evidence is outside Git at `/tmp/kvekk-libby-dec06-verify/`: `immutable-instrumentation.log`, `gallery-immutable-final.log`, `push-final.log`, `gallery-immutable-manifest.json`, `immutable-design-captures/` and `gallery-immutable-captures/`.

These deterministic checks do not prove live provider borrowing, holds, downloads or playback. Live account verification is separate and must not reuse this instrumentation fixture or its cleanup.
