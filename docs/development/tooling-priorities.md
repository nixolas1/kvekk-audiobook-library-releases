# Make routine development one command

Status: proposed command interface, not implemented. Policy reconciled on 2026-10-21 after the [session review](workflow-review-2026-10-21.md). The existing release workflow runs on `v*` tag pushes or explicit manual dispatch, not ordinary main pushes. Operational rules, including batched deployment handoff without monitoring, live in [agent workflow](agent-workflow.md). Historical timings in [phone updates](phone-updates.md) are measurements for their stated commits.

Focus on actions repeated every session: build, install, test on a device, release. Extend the existing Python/Gradle tooling with one small entry point, rather than introducing another framework. The command names below describe a proposed interface; they do not run yet.

## Proposed interface

| Routine | Proposed command | What it should do |
|---|---|---|
| Build and check | `python3 scripts/dev.py build` | Selected checks for the change class; reuse Gradle/release gates and report one verdict plus log/artifact paths. |
| Open a testable app | `python3 scripts/dev.py install --device SERIAL` | Build the isolated QA variant if stale, validate package/signature, install with data preserved, launch and report the exact artifact. |
| Verify a listener journey | `python3 scripts/dev.py test-device --device SERIAL --suite listener` | Build/install QA and its test APK, run deterministic instrumentation, collect results/screenshots/logcat, and remove only its own fixtures. |
| Publish a version | `python3 scripts/dev.py release VERSION --notes FILE` | Validate the source/version/notes, prepare the version change, commit the intended release changes, tag/push once for the integrated batch, and return a deployment-handoff receipt without monitoring. |

The release command is explicitly publishing; normal build/install/test commands never publish. Existing user authorization is sufficient; avoid redundant confirmation prompts. Release preparation must refuse unrelated dirty changes rather than include them. Support a preparation-only mode for reviewing the version diff and notes without committing or publishing.

## 1. Install and device testing first

This session repeatedly needed package inspection, a temporary QA application-ID override, manual APK installation, instrumentation selection and evidence collection. Replace those steps with a first-class QA variant (an isolated package with its own test package; current listener fixtures expect `app.mybooks.redesignqa`) and the two device commands above. Keep upgrade checks for the real signed app as an explicit `install --release` mode, using the existing signed build script and `adb install -r`.

Resolve the Android SDK from the same sources as the current release script. Require a serial when multiple devices are connected; auto-select only a single eligible device and print it. Check the actual built APK's package, version and certificate before installing. A signature mismatch ends with a useful explanation; it never falls back to uninstalling or clearing data. No default connected-test task may target the user's real package.

Claim a device for the task/worktree using an atomic lock outside the checkout, release it on exit, and make stale-claim recovery explicit and testable. Track the device's stable AVD identity as well as its current serial. Do not boot extra emulators, kill unrelated inspection services or take over another session silently. Keep one Gradle process per checkout.

Use the existing Compose instrumentation and local audio/MockWebServer fixtures. Start with the existing listener, downloads, marketplace and playback tests; then join discovery → source comparison → multi-file download → saving → Play → restart/resume → removal into one fixture-driven journey. A passing journey must verify Media3 progress, not just a click callback. Live paid-provider/account tests remain a separate explicit suite.

Acceptance: one command works on a fresh disposable emulator and on a QA package beside a populated release app; test success and failure both preserve that real app and report an evidence directory. Wrong package, signing mismatch, occupied device and interrupted cleanup have automated harness tests. Hardware keyboard configuration is reported separately from physical typing verification.

## 2. One build/check implementation, locally and in CI

Have the wrapper reuse Gradle and `scripts/build_release.py`; do not copy signing logic. Run independent checks to completion even if an earlier check fails, then return nonzero with each failed check and its rerun command. Keep Gradle tasks sequential within the checkout. Save full logs under ignored `dist/verification/<run>/`; print compact progress and the final verdict.

If later warranted, add PR CI using that same check entry point without release credentials. Main can run a manually dispatched build for cache warming; it does not build automatically. Reuse shared checks when adding the wrapper. Add deterministic emulator testing as a separate main/on-demand job initially; expand its trigger only after measuring reliability and runtime. Only superseded PR runs should cancel automatically; preserve a result for each main commit and release tag.

Write a small machine-generated result file with source commit, dirty state, commands, exit codes, elapsed times and APK hash/package/version. Reuse an existing artifact only when its build inputs match; otherwise let Gradle rebuild incrementally. Never accept an old APK solely because its filename contains the right version. Harness tests must catch an empty test selection or missing result files rather than report a false pass.

Acceptance: local and CI entry points run the same named checks; a failed check does not hide independent failures; output identifies the exact code and APK tested. Do not rebuild an unchanged artifact just to install it or reread full passing logs.

## 3. Release without manual bookkeeping

Keep the tag-triggered workflow as the only publisher. Automate versionCode/versionName updates, release-note selection, intended-file staging, tag collision checks and push around it. Return after successful dispatch by default; an explicitly requested verification mode may inspect an existing matching run. On ambiguous delivery, inspect the specific remote ref before retrying; never move a published tag or race the workflow with a second `gh release create`.

A future notes-file option can commit notes before tagging and teach CI to consume them; today CI generates release notes. A future CI-produced manifest can include source SHA, package, version, certificate fingerprint and verification results. Downloaded-asset verification belongs to an explicitly requested verification mode, not the default handoff. CI and local builds need not have identical hashes; a requested hosted verification must inspect the artifact actually published.

Acceptance: one authorized release invocation finishes with the pushed tag/source commit and an explicit unverified-hosted-status handoff, or a failed delivery stage and safe resume instruction. Only an explicitly requested verification mode waits and reports verified hosted assets. A network interruption does not create a second release. Tag/version mismatch, unrelated dirty files, reused versionCode, wrong certificate and existing-tag conflicts fail before publication.

## Patterns adapted from Uno-X

Inspected the sibling `unox-expo-app` repository as a reference, without changing it:

- `docs/guidelines/documentation.md`: one owner per topic and a small root entry point. Applied in `AGENTS.md`, the docs index and the agent workflow.
- `scripts/device-claim.ts`: explicit device ownership and observing runtime state on every invocation. Adapt for Android serials/AVDs and atomic acquisition; do not copy its documented expired-claim race.
- `scripts/ci-gates.ts` and `.github/workflows/gates.yml`: all-checks reporting and local/CI parity. Use Python/Gradle here; Expo, Bun, Metro and simulator commands do not apply.
- `scripts/review-receipt.ts` and `docs/overview/README.md`: evidence tied to the source/diff it describes. Keep a small generated verification manifest; review-count gates and a full interactive app map are unnecessary for these routines.

Measure whether this helps using command elapsed time, repeated builds, manual recovery steps and flaky reruns. Add machinery only when it eliminates a recurring step or catches a demonstrated failure. No scheduled automation is needed for this proposal; repository CI and explicit commands cover these workflows.
