# Public update repository rename — 2026-11-01

Candidate `2026.11.01.3` / code74, package `app.mybooks`, source commit `c085778`, based on `a5830fd`. The previous immutable code73 release remains unchanged.

## Failure and fix

The old public update endpoint now redirects with HTTP301 to the renamed repository's `releases/latest/download/update.json`, then HTTP302 to its versioned asset and GitHub's release CDN. Code73 rejected the first redirect because it permitted only a versioned manifest path in the old repository. The immutable code73 manifest also contains the old repository's release/APK URLs.

The policy now uses `nixolas1/kvekk-audiobook-library-releases` as its canonical configuration, permits only the exact known old/current repository latest and versioned manifest paths, and retains HTTPS/host/port/credential/query/fragment checks. Exact paired old manifest URLs remain supported; offered release/APK URLs are normalized to the canonical repository. Other repositories, hosts, schemes, asset paths and mismatched release/APK pairs remain rejected.

## Actual checks

- Focused updater suite: 11 tests passed. Regression exercises the production redirect loop with canonical and legacy HTTP response chains through the CDN, and verifies unsafe redirects are rejected before a second request. Numeric version ordering, immutable legacy manifests, malformed metadata, network/status outcomes and cancellation remain covered.
- `scripts/build_release.py`: exit0 in1m20s; 1,027 JVM tests, zero failures/errors, two skipped; release lint; signed universal and arm64 APK package/version/certificate/architecture checks. No duplicate full JVM/lint gate was run before this release build.
- Disposable `Pixel_6_API_34_B`, rediscovered as `emulator-5554`, initially without the app; font1.0. Installed established signed73, skipped welcome and reproduced its actual About update-check error after the repository rename. Installed the exact signed74 arm64 APK in place without uninstalling. Completed welcome persisted. Manual update check then fetched the live canonical endpoint and accepted the existing immutable73 manifest, correctly showing “No newer public version is available.”
- Normal-text visual check: existing About layout remains readable and the same manual action reaches its successful result; no interface redesign or layout correction was necessary.
- Existing production signing certificate preserved: SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`.

Universal APK SHA-256: `da56cce92344dd2befc63396c0e0e02d134a3820b1d6a34148d45e13ca577045`.
Arm64 APK SHA-256: `1aea1f020810973ffb81332d180d516c667be4bbffaa9334ef3f2cb114b9639e`.

Logs and before/after screenshots: `/tmp/kvekk-update-fix-2026-11-01/`. Physical phone, populated-library/account migration and installing a subsequent newer release were not exercised. The available-newer-version action is covered by tests. Code73 users need Obtainium or a direct APK update once because their existing checker cannot traverse the rename redirect.

## Hosted handoff

Source commit `c085778` and private tag `v2026.11.01.3` were pushed successfully; private CI was handed off without monitoring. The verified local APKs were published separately at [public2026.11.01.3](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.11.01.3), whose public tag targets public repository commit `1d3f0f33ea3b29c6657e0f694e6ab4174ae13abd`. All five uploaded asset SHA-256 digests match the local files. Anonymous HEAD returned HTTP200 for both APKs with expected sizes; anonymous GET of the canonical latest update manifest returned schema1/code74 and canonical release/APK URLs. Hosted APKs were not downloaded again; GitHub's recorded digests matched local bytes.

The installed signed74 app was checked once after publication and again correctly reported no newer public version, now against its own canonical74 manifest. Before/after screenshots are saved in the task evidence directory. The task-owned app/session and disposable emulator were cleaned up afterward. No further broad QA or dependency work was performed.
