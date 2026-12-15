# Public Android distribution

General signing, version allocation, build gates and tag handoff belong in [phone updates](phone-updates.md) and the [agent workflow](agent-workflow.md#releases). This page owns the additional private-build/public-download boundary.

## Deployment destination and current channel

**An authorized Android “deploy” or “release” request targets the public [Kvekk releases repository](https://github.com/nixolas1/kvekk-audiobook-library-releases).** A private source tag or private CI artifact alone does not complete that deployment. Explicit requests for only a build or CI handoff remain narrower. Keep original application source, private commit/issue links and signing material out of the public repository.

Two GitHub Actions workflows serve distinct roles:

- `.github/workflows/release.yml` runs only on manual `workflow_dispatch` from `main` (gated by the `production` environment) to test and build a signed Android release without publishing to the public channel or touching the website.
- `.github/workflows/deploy.yml` runs on manual `workflow_dispatch` from `main` and builds and retains a signed publication handoff; `ship.py --watch` completes the public Android release and anonymous verification (see [Remote GitHub Actions deployment](#remote-github-actions-deployment) below). The website deploys independently. On a real local machine with local signing credentials, default to the local Mac pipeline (`scripts/deploy.py --execute`) for faster Apple Silicon builds; use `.github/workflows/deploy.yml` on cloud/server environments without local signing keys, or whenever the user explicitly asks to **`deploy ci`** (e.g. to trigger a release and close their Mac).

No token belongs in the app or public notes. The public channel is active; see [the 2026.12.02 release receipt](verification-2026-12-02-public-release.md) (and earlier [2026.11.10.1 verification](verification-2026-11-10-public-release.md)).

## Remote GitHub Actions deployment

`.github/workflows/deploy.yml` runs a production-approved signed Android build and stages immutable publication assets. It does **not** publish a public release. The authenticated local GitHub user completes the protected tag and public publication; this avoids relying on a CI token that cannot create the protected `v*` tags. The website retains its independent `website-release` path.

### One command and resumable handoff

From a clean checkout whose HEAD is the reviewed, merged `origin/main` commit, with GitHub CLI authenticated as the release owner:

```sh
python3 scripts/ship.py --notes 'Reviewed public listener-facing changes.' --watch
```

The command prints the run link and journal path, waits for the production build, downloads the signed handoff, validates it, creates the exact protected tag using the existing GitHub CLI identity, publishes and anonymously verifies the APK release, then creates/checks/merges `Release Kvekk <version>`. Required production approval and PR review remain enforced; if GitHub rejects a merge because review or another requirement remains, it reports the PR link and retains the journal for resume. It does not approve or merge feature branches.

Local publication needs Python, authenticated `gh`, Git, JDK and Android SDK build tools (`aapt` and `apksigner`), but no signing key, Gradle build or stored publication token. The cloud build only needs the existing production Android signing secrets. `PUBLIC_RELEASE_TOKEN` is not used by this flow; do not change repository permissions to accommodate it.

Omit `--watch` to dispatch and return without monitoring or publishing. Finish later with the printed command:

```sh
python3 scripts/ship.py --resume <printed-journal-path> --watch
```

The journal lives in Git's common directory; signed assets live outside the checkout under `~/.local/share/kvekk/release-handoffs/`. Resume recovers an indexed dispatch by its unique request name, never blindly dispatches an uncertain request twice, and revalidates cached asset hashes. A matching already-published release is checked and anonymously downloaded again; its assets are never replaced. A partial draft owned by the same run resumes only its missing assets after checking existing sizes and hashes. A newer public version, a conflicting tag/asset, or an advanced main before initial publication stops the handoff.

For a manual production `workflow_dispatch` run, or to let T3 handle the release PR independently:

```sh
# Build and stage only; owner approval still applies
gh workflow run deploy.yml --ref main -f release_notes='Reviewed listener-facing changes.'
# Complete publication and verification, skipping all PR operations
python3 scripts/ship.py --from-run <successful-run-id> --watch --publish-only
```

Without `--publish-only`, `--from-run ... --watch` also completes the release PR. It accepts only the approved repository's successful `deploy.yml` dispatch on main, with a production handoff artifact from that exact run attempt. Dry runs and preflights have no publication handoff and cannot publish. A failed build cannot publish, even if some receipts survived. The workflow summary always distinguishes build completion from public publication.

### Cloud safety and validation

- Version allocation happens once per Actions run on its frozen requested main SHA, then its `codex/release-run-<run-id>` branch is pushed before building. Reruns reuse only an exact version-only commit with the frozen base as its sole parent.
- The signed handoff artifact retains the staged APKs, notices/source assets, build receipt, frozen notes, CI state and stage receipt for 30 days. Diagnostic evidence remains a separate artifact. Signing secrets are confined to signing steps and the temporary key is removed immediately afterward.
- Before tagging, the local command checks workflow path, event, main branch, source repository, run/attempt, frozen branch and exact Gradle-only version diff; build/stage/notes hashes; package, version, ABI and signing certificate; current default branch/main and public version ordering. It never asks GitHub to force or overwrite a tag.
- Public drafts carry the run marker and exact source commit. Uploaded assets must match the staged sizes and SHA-256 digests before publication. Anonymous verification downloads every asset and checks signatures, versions and checksums again.
- Branch pushes use the ephemeral workflow token via command-scoped credentials. Protected tags, public releases and release PRs use the existing local GitHub CLI identity. No access token is extracted, persisted or printed.
- `run_checks=false` retains the existing packaging-only build when checks passed before push. Set `run_checks=true` for JVM tests and release lint in CI. Preflight and dry-run commands never publish:

```sh
gh workflow run deploy.yml --ref main -f preflight_only=true
gh workflow run deploy.yml --ref main -f dry_run=true
```

## Website deployment via the `website-release` branch

The `kvekk.no` Vercel project builds from the public repository's `website-release` branch (root directory `website`, framework Astro, build command `bun run build`, output `dist`). The website is version-independent, so app releases never redeploy it.

One-time setup in the Vercel dashboard (only the owner can do this):

1. **Add the Git integration**: Vercel project `kvekk-site` → Settings → Git → connect `nixolas1/kvekk-audiobook-library-releases`.
2. **Root Directory**: `website`.
3. **Production Branch**: `website-release` (pushes to `main` then only produce private preview deployments, never production).
4. **Domain**: keep `kvekk.no` attached to the project's production environment.
5. Build settings: install `bun install`, build `bun run build` (the `build` script runs Astro and `backend/generate-discovery.py`; python is available on Vercel builders), output `dist`.

Deployment flow afterwards:

- `.github/workflows/website-release.yml` runs in the `production` environment when a push to `main` changes `website/**`; after owner approval it runs the website tests and build, then fast-forwards `website-release` to `main`, which triggers the Vercel production deployment.
- Verify after a deploy: `python3 scripts/verify_website_release.py` checks the homepage, routes, and that `/api/download` still redirects to the stable `releases/latest/download/Kvekk-latest.apk` asset; add `--output <dir>` for a screenshot and evidence JSON.
- The `production` GitHub environment is restricted to branch `main` and requires the owner's approval before any workflow job that publishes or deploys can run. All signing and release secrets belong in the `production` environment (not repository-level secrets).

## Saved deployment pipeline

A general “deploy Kvekk” request covers the public Android release. The saved defaults are [`scripts/deploy-defaults.json`](../../scripts/deploy-defaults.json); they contain public targets, artifact names and native-source pins, never credentials. Signing stays in its existing private stores. The website is version-independent (it links the stable `releases/latest/download/Kvekk-latest.apk` asset every release uploads) and deploys independently of app releases, so an app update never redeploys the site. An existing explicit deploy instruction authorizes this established flow; do not ask again merely at its publication steps.

Start with the side-effect-free plan from the repository root:

```sh
python3 scripts/deploy.py
```

The plan prints subprocess argument arrays, working directories and the exact stage order without contacting services. To run the complete authorized flow from a clean checkout:

```sh
python3 scripts/deploy.py --execute
```

Add `--skip-checks` when Direct JVM tests and release lint already passed on the exact commit being released (runs `:app:assembleDirectRelease -x lintVitalDirectRelease` plus `apksigner`, ABI, version, and FFmpeg source checks). Add `--notes /absolute/path/public-notes.md` for reviewed public copy. Without it, notes contain only the version and “Android release”; private commit messages are never copied. Optional `--output /outside/checkout/evidence` chooses an initially empty evidence directory. A clean main checkout gets a `codex/release-<version>` branch automatically. Dirty source and detached HEAD are refused.

The command checks private/public destinations, existing signing and service credentials, JDK 17, installed browser and frozen website dependencies before the signed build. It fetches branches/tags, reads the public manifest and reachable default-adb-server installed versions, then allocates one calendar version and a higher code. It commits the release version, runs the existing signed gate once, stages compatible public assets (including the `Kvekk-latest.apk` alias used by the website's stable download URL), pushes the immutable source tag, uploads and inspects an owned public draft, publishes and anonymously verifies the APKs. It then commits the verification evidence onto the same release branch and opens one release PR carrying both commits, so a single CI run gates the landing. When every required check (`android`, `plugins`, `scripts`, `website`) passes the pipeline merges it with `--admin` under the release-PR exception (the base ruleset requires a review), then fast-forwards a clean main checkout. There is no separate evidence PR. It does not deploy the website, monitor private CI or install anything on a device.

The local test/lint gate is skipped automatically when the release commit changes only `versionCode`/`versionName` in `app/build.gradle.kts` and the base commit already has a completed, successful push-event `Tests` run; otherwise (or on any lookup failure) the full gate runs. Android CI checks Direct for all events, including release PRs, pushes to `main`, and manual runs.

An exclusive lock and atomic journal in Git's common directory coordinate every worktree. Evidence defaults to `~/.local/share/kvekk-deploy/run-<id>/`. Rerun the same command after interruption: it keeps the allocated version, notes, source and artifacts, reconciles its owned draft and uploads only missing matching assets. Published assets are never overwritten. Config, notes, source or prepared website changes stop recovery. Routine preparation failures resume from recorded owned changes and completed website steps. Unrecognized edits or a hard interruption before ownership was recorded require review; partial staging is retained in a uniquely named evidence folder. A main advance that differs from the released tree stops before website deployment and reports recovery. A completed unchanged source returns its existing receipt; new source starts a new run. An unfinished journal whose release branch is gone, or whose source no longer matches the checkout, is archived automatically as `kvekk-deployment-<run>-stale.json` once public verification had completed. A journal from the older flow that landed the release before recording evidence is refused; archive it before resuming. Keep the journal and evidence until recovery is complete.

The individual escape hatches remain available: `--step build --execute`, `--step stage --execute`, and `--step verify --execute`. They retain their strict manual receipt guards. Plain `--step` is still an offline plan; stale staging from an older source is ignored by planning, never accepted as a current publication receipt. The manual handoff below remains useful for explicit recovery. Fixture tests verify orchestration without publishing a release.

### Legacy public release history

Early public tags contain release-channel files rather than the Android source that produced their APKs. Migration tags can also point at an older Android version. The offline signed-build gate uses `scripts/public-legacy-release-history.json` only for these known tags, pinning both their public tag object and commit to version values verified from each public `update.json`. Unknown missing-source tags and changed pinned objects fail; ordinary Android source tags still use their own Gradle version. The published versionCode remains a release floor. Historical tags and APKs are never rewritten.

## Manual public handoff

1. Check the exact public tag and latest release, including drafts and assets, before writing. Preserve existing tags and bytes. If the requested tag already has different APK/manifest bytes, stop and use a new version; never `--clobber` published assets.
2. Select the already verified signed universal and arm64 APKs from the integrated source commit, plus the generated canonical public `update.json`. Local signed-gate output is valid when its hashes and source identity are retained; a private CI copy may instead be used after verifying that artifact's provenance. Do not monitor private CI unless the user explicitly requests it. Do not rebuild/version-bump just to transfer existing verified bytes.
3. Stage those files separately from private `dist/` output. Include `OPEN_SOURCE_NOTICES.txt` and the matching FFmpeg corresponding-source archive. Reuse an unchanged public archive only after checking its hash and native/dependency compatibility. Generate a public `SHA256SUMS` covering all staged artifacts; do not modify an existing private or public release asset.
4. Write reviewed public-facing notes to a file. Create a draft with explicit `--repo nixolas1/kvekk-audiobook-library-releases`, `--target <public-repository-commit>`, `--notes-file <file>` and all assets. Never push private source history to create the public tag. Inspect uploaded names/sizes/digests against staging, then publish the complete draft as latest.
5. Verify the public release and anonymous downloads of its manifest, checksums and both APKs. Check package/version/signer, expected APK hashes, canonical public URLs and checksum coverage; verify notices/source hashes as well. Record actual results in dated project evidence, update the owning phone guide if its procedure changed, and commit/push documentation without moving the binary tag. Stop when this requested handoff is complete; do not add unrelated CI monitoring.

## FFmpeg evidence before public binary handoff

The inspected APK includes notices. Both native ABIs report FFmpeg `n6.1.6`, LGPL version 3 or later, shared libraries and `--enable-version3`; their configuration strings omit `--enable-gpl` and `--enable-nonfree`. An inherited `source.txt` mentioning GPL variants does not establish that these binaries contain GPL components. These observations do not prove complete license compliance.

The active dependency is the checked-in `app/libs/ffmpeg-audio-6.0.4.aar`, an audio-focused native variant wrapped in the original `dev.ffmpegkit-maintained:ffmpeg:6.0.4` AAR. Its original Java/resources/consumer rules and FFmpegKit JNI wrappers are unchanged. The source lock pins the parent and custom AAR hashes, preserved parent members, native library inventory and exact recipe. The original source release identifies FFmpeg `n6.1.6`, NDK r27c and two security backports, retained by the custom recipe.

Source assembly verifies all eleven immutable source archive hashes, the custom AAR and the build recipe, then produces a deterministic corresponding-source archive locally. The saved deployment pipeline needs no prepublished archive URL: it fetches missing pinned source inputs and compares the assembled archive SHA-256, lock and native library hashes with the signed APKs. The [source-bundle guide](ffmpeg-source-bundle.md) owns rebuild and replacement instructions. Native compilation, ELF alignment and wrapper symbol compatibility were checked for the initial candidate; byte-for-byte native rebuild reproducibility and modified-APK relinking are not claimed.

Before publishing:

1. Verify the checked-in custom AAR, preserved parent members and build recipe against the source lock. Retain the original parent AAR hash and immutable source revisions.
2. Prepare a corresponding-source archive containing the FFmpeg source actually used, the two backport patches, FFmpegKit wrapper, enabled dependency sources, applicable licenses, pinned versions, build scripts, toolchain requirements and configuration instructions. Resolve exact source provenance rather than substituting an unrelated current upstream snapshot.
3. Publish that archive with the APKs, checksums and notices; link it prominently from public release notes and download pages. Follow [FFmpeg's distributor checklist](https://ffmpeg.org/legal.html) and the applicable LGPL text.
4. Document compatible library replacement and APK repackaging/re-signing; preserve the LGPL-required modification/debugging permissions without disclosing the production signing key. Do not infer that all private application source must be published from the stale GPL wording.
5. Regenerate the notices from the active checked-in AAR and document unresolved native provenance, including libtorrent's bundled versions and LLVM runtime origin. Missing provenance is not itself proof of incompatible licensing.

## Public publisher

Keep tests and signing in the production-approved cloud build. Complete protected tags and publication with the authenticated local handoff described in [remote deployment](#remote-github-actions-deployment); no publication token is needed in CI.

The publishing step must explicitly select `--repo nixolas1/kvekk-audiobook-library-releases`, upload the verified universal and arm64 APKs, `SHA256SUMS`, notices and corresponding-source archive, and use a reviewed `--notes-file`. Do not use generated private-repository notes or publish private commit, issue, comparison or source URLs. Create the public release tag against a public repository commit using `--target`; use `--verify-tag` only if that public tag was deliberately created first. Never push private source history to supply a public release tag. From code76, publish only Kvekk-named universal and arm64 APKs. The generated schema1 manifest uses package `no.nixo.kvekk` and the primary Kvekk universal `apkUrl`; no compatibility aliases or optional branded URL bridge are generated.

From `2026.11.01.5`/code76, the Android application ID is `no.nixo.kvekk`, signed with the established certificate. This is a separate app installation from `app.mybooks`; no automatic library/account/settings migration is provided or claimed. Verify package, signer and version before installation. Never uninstall or clear the former real installation to test the new package.

## Updates and other channels

Public GitHub Releases provide the anonymous Obtainium source and the app's update manifest at `https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest/download/update.json`. The checker validates the schema, package, numeric version ordering and canonical version-pinned release URLs. It uses no private credentials.

The immutable schema1 manifest carries `schemaVersion`, `packageName`, `versionCode`, `versionName`, `releaseUrl` and the universal `apkUrl`, generated from the final build version. New releases also include an `artifacts` array with both `universal` and `arm64-v8a` entries. Each entry contains `abi`, its canonical version-pinned `url`, lowercase SHA-256 `sha256`, and exact byte `size`. The release tooling validates those values against the APK bytes during staging and anonymous verification. Attach the manifest with both APKs, checksums, notices and sources before publishing.

Updater-enabled builds select the supported ABI, stream into a private installation session, verify its size, digest, actual package and promised versionCode, and require explicit Android installation approval. Android enforces signing compatibility. Older installed builds and legacy manifests without artifact metadata retain the browser-download route; use that route once to bootstrap the first updater-enabled build. Listener instructions, permission recovery and isolated upgrade verification live in the [phone guide](phone-updates.md#update-from-kvekk).

Direct is the only default Gradle flavor and the only flavor checked by routine Android CI, the pre-push hook, and the public release build. Play internal testing and F-Droid submission are on hold.

To resume an alternate channel, enable it explicitly with `-PenablePlay=true` or `-PenableFdroid=true` and follow its distribution guide. The Play preparation helper enables the Play flavor automatically. See the [Play internal-test handoff](play-internal-testing.md) and the [F-Droid archive and submission guide](f-droid-distribution.md).
