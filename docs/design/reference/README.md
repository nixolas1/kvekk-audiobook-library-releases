# Native design reference provenance

These are **agreed-layout examples, not approved golden images**. They are synthetic Android emulator fixtures captured at normal font scale (1.0), with no paid account or physical playback claim. Their composition illustrates the centered book metadata and compact backup/source direction; the user has not approved every final pixel. Current source and the explicit request outrank stale screenshot details.

## 2 November 2026

All six current images come from **actual app navigation**, including the backup screen and post-restore state. The folder-import sheet opens through Sources. The test harness supplies sample library/provider data and an empty portable backup; no real account is used. Sources includes the debug-only layout selector. Copy may evolve without changing the intended composition.

The [persisted manifest](2026-11-02/manifest.json) records exact PNG hashes, versioned fixture IDs, full-screen scope, readiness labels, device, theme, source and APK identities. Source: uncommitted changes on `ecba442`, source-input SHA-256 `4294ad5550334a99f8c24b4750358649504535bc803dd0b4c1cdb2425663601b`. Environment: `sdk_gphone64_arm64`, Android 36, 1080×2400, isolated `app.mybooks.redesignqa`.

QA app SHA-256: `e8a973263633cfbb7bb08eddd24ec601657947116d611f711186192d181a0b74`; test APK: `3533cdc9cd61a925a65743a12c6fea3c4c394deeaec4ab152a7cbf218857b083`. Original harness output: `/tmp/kvekk-design-harness-stable-20261102/`. These replace the earlier standalone backup examples. Manifest `design_approval: not_assessed` is intentional: successful capture and a reviewable composition do not mean user approval.

[Batch evidence](../../development/verification-2026-11-02-download-choices-copy.md) owns commands, verification and limitations. A subsequent same-source before/after run validates comparison plumbing, not a design change or pixel approval.

## Book-detail spacing follow-up

[Latest scoped reference manifest](2026-11-02-spacing/manifest.json) retains the actual top/lower-source images from `/tmp/kvekk-detail-refinement-final-20261102/`. The original `2026-11-02/` baseline is preserved for before/after comparison. This follow-up removes the visible Book details/X row, keeps native handle/swipe/Back and centered metadata, and applies the explicit spacing/helper/Preferred choices in DESIGN.md. It uses the same synthetic dataset and normal-text device configuration.

QA app SHA-256: `42ecf292a084218ad9c09b0ffd59068912eff156979fd0d63a41529d12d5d87b`; test APK: `6d2624f14d1eb1ba6eb9f8a62e936711e650cfe6ab3b8d2763c25241e1590f3d`; source-input SHA-256: `5735755a19bf1afed98c6668c341f46b2280d79ef2f51597cedce60494519f5f`. Fresh-eye visual review found the requested composition and no within-scope correction; final user pixel approval remains unassessed.

## Final two-gap adjustment

[Incremental reference](2026-11-02-spacing-adjustment/manifest.json) records the subsequent title→contributors increase to 24 dp and metadata→downloads increase to 40 dp. Earlier spacing and baseline snapshots remain intact. Capture source: `/tmp/kvekk-detail-spacing-20261102/`, synthetic full-screen Android fixture at normal text. QA app SHA-256 `c2dfb55a9b71b23053cd2ff89a8c9767474f3f17af2648877d3153da58c81031`; source-input SHA-256 `e3a1c43523df5f7d0e1a59234d05fa18240a56151bbee53a69c51389603d2332`; test APK remains `6d2624f14d1eb1ba6eb9f8a62e936711e650cfe6ab3b8d2763c25241e1590f3d`. No broader design or user pixel approval is implied.
