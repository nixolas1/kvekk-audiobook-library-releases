# Public Android distribution

General signing, version allocation, build gates and tag handoff belong in [phone updates](phone-updates.md) and the [agent workflow](agent-workflow.md#releases). This page owns the additional private-build/public-download boundary.

## Deployment destination and current channel

**An authorized Android “deploy” or “release” request targets the public [Kvekk releases repository](https://github.com/nixolas1/kvekk-audiobook-library-releases).** A private source tag or private CI artifact alone does not complete that deployment. Explicit requests for only a build or CI handoff remain narrower. Keep original application source, private commit/issue links and signing material out of the public repository.

Two GitHub Actions workflows serve distinct roles:

- `.github/workflows/release.yml` runs on `v*` tag pushes (or cache-warming manual runs) and publishes **only** inside the private source repository; it does not copy assets to the public channel or deploy the website.
- `.github/workflows/deploy.yml` runs on manual `workflow_dispatch` from `main` and performs the full public Android release, anonymous asset verification, and `https://kvekk.no` website deployment (see [Remote GitHub Actions deployment](#remote-github-actions-deployment) below). On a real local machine with local signing credentials, default to the local Mac pipeline (`scripts/deploy.py --execute`) for faster Apple Silicon builds; use `.github/workflows/deploy.yml` on cloud/server environments without local signing keys, or whenever the user explicitly asks to **`deploy ci`** (e.g. to trigger a release and close their Mac).

No token belongs in the app or public notes. The public channel is active; see [the 2026.12.02 release receipt](verification-2026-12-02-public-release.md) (and earlier [2026.11.10.1 verification](verification-2026-11-10-public-release.md)).

## Remote GitHub Actions deployment

`.github/workflows/deploy.yml` (backed by `scripts/deploy_ci.py`) runs the full public Android release and `https://kvekk.no` website deployment remotely on GitHub Actions via `workflow_dispatch` on `main`.

### Required Actions secrets

In addition to the existing Android signing secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`), configure two repository Actions secrets in `nixolas1/kvekk-audiobook-library`:

| Secret | Required scope | Purpose |
|---|---|---|
| `PUBLIC_RELEASE_TOKEN` | Fine-grained PAT restricted **only** to `nixolas1/kvekk-audiobook-library-releases` with **Contents: read/write** | Creates, inspects, and publishes the public GitHub release and its assets |
| `VERCEL_TOKEN` | Vercel access token scoped to project `kvekk-site` (recommended least-privilege `vcp_` token) or team `nico-eltonapps-projects` | Verifies project access and deploys staged `website/dist` to `https://kvekk.no` using pinned `VERCEL_ORG_ID` and `VERCEL_PROJECT_ID` |

Set them from an authenticated GitHub CLI session:

```sh
gh secret set PUBLIC_RELEASE_TOKEN
gh secret set VERCEL_TOKEN
```

Or add them in GitHub under **Settings → Secrets and variables → Actions → New repository secret**.

### Secret isolation and safety guarantees

- **Strict step-level secret isolation:** signing credentials are exposed only to the Android signing step (and removed immediately afterward), `PUBLIC_RELEASE_TOKEN` is exposed only to the public release publishing step, and `VERCEL_TOKEN` is exposed only to the Vercel deployment step.
- **Fast-forward `main` updates:** version allocation and release metadata commits fast-forward `main` without force-pushing; if `main` advances concurrently, the run fails safely rather than overwriting history.
- **Fast preflight & split checks:** tests and lint run before push via `.githooks/pre-push` (`git config core.hooksPath .githooks`), so `deploy.yml` defaults to `run_checks=false` (passing `--skip-checks` to `scripts/build_release.py`, running `:app:assembleRelease -x lintVitalRelease` plus full `apksigner`/ABI/version verification) for ~5–6 minute remote deploys. Pass `-f run_checks=true` to re-run JVM unit tests and `:app:lintRelease` on CI.
- **Fast preflight-only validation:** pass `-f preflight_only=true` to validate branch, all required Actions secrets (`RELEASE_KEYSTORE_*`, `PUBLIC_RELEASE_TOKEN`, `VERCEL_TOKEN`), FFmpeg AAR/corresponding-source archive match, headless Chrome preflight, version allocation, and website tests/build in under 1 minute without running Gradle or publishing.
- **Full dry-run validation:** pass `-f dry_run=true` to also run the signed Android build and public asset staging without pushing tags, publishing a public release, or deploying to Vercel.

### Triggering a remote deploy

From the GitHub UI, open the **Actions** tab, select the `.github/workflows/deploy.yml` workflow, and choose **Run workflow** on `main` (with optional `release_notes`, `preflight_only`, `dry_run`, and `run_checks`), or trigger via CLI:

```sh
# Fast preflight check (~30-60s: tokens, FFmpeg archive, Chrome preflight, website build/tests)
gh workflow run deploy.yml --ref main -f preflight_only=true

# Full dry run (includes signed Android build & staging; no public release or live website deploy)
gh workflow run deploy.yml --ref main -f dry_run=true

# Full authorized public APK + kvekk.no deploy (default: packaging only; checks ran before push)
gh workflow run deploy.yml --ref main -f release_notes="Public listener-facing summary of this release."

# Full deploy with CI re-running JVM tests and release lint
gh workflow run deploy.yml --ref main -f run_checks=true -f release_notes="Public listener-facing summary of this release."
```

## Saved deployment pipeline

A general “deploy Kvekk” request covers the full public Android release followed by the production website. The saved defaults are [`scripts/deploy-defaults.json`](../../scripts/deploy-defaults.json); they contain public targets, artifact names, native-source pins and Vercel project/team identifiers, never credentials. Signing and service authentication stay in their existing private stores. An existing explicit deploy instruction authorizes this established flow; do not ask again merely at its publication steps.

Start with the side-effect-free plan from the repository root:

```sh
python3 scripts/deploy.py
```

The plan prints subprocess argument arrays, working directories and the exact stage order without contacting services. To run the complete authorized flow from a clean checkout:

```sh
python3 scripts/deploy.py --execute
```

Add `--skip-checks` when JVM tests and lint already passed on the exact commit being released (runs `:app:assembleRelease -x lintVitalRelease` plus `apksigner`, ABI, version, and FFmpeg source checks). Add `--notes /absolute/path/public-notes.md` for reviewed public copy. Without it, notes contain only the version and “Android release”; private commit messages are never copied. Optional `--output /outside/checkout/evidence` chooses an initially empty evidence directory. A clean main checkout gets a `codex/release-<version>` branch automatically. Dirty source and detached HEAD are refused.

The command checks private/public destinations, existing signing and service credentials, JDK 17, installed browser and frozen website dependencies before the signed build. It fetches branches/tags, reads the public manifest and reachable default-adb-server installed versions, then allocates one calendar version and a higher code. It prepares/checks the website, commits the release changes, runs the existing signed gate once, stages compatible public assets, pushes the immutable private-source tag, uploads and inspects an owned public draft, publishes and anonymously verifies the APKs. It then pushes/lands the source PR, fast-forwards a clean main checkout, explicitly links the prepared website to the saved project, removes generated environment files, deploys the same dist, checks the live site and captures its actual homepage. A final evidence PR records completion and syncs main. It does not monitor private CI or install anything on a device.

An exclusive lock and atomic journal in Git's common directory coordinate every worktree. Evidence defaults to `~/.local/share/kvekk-deploy/run-<id>/`. Rerun the same command after interruption: it keeps the allocated version, notes, source and artifacts, reconciles its owned draft and uploads only missing matching assets. Published assets are never overwritten. Config, notes, source or prepared website changes stop recovery. Routine preparation failures resume from recorded owned changes and completed website steps. Unrecognized edits or a hard interruption before ownership was recorded require review; partial staging is retained in a uniquely named evidence folder. A main advance that differs from the released tree stops before website deployment and reports recovery. A completed unchanged source returns its existing receipt; new source starts a new run. Keep the journal and evidence until recovery is complete.

The individual escape hatches remain available: `--step sync --execute`, `--step build --execute`, `--step stage --execute`, and `--step verify --execute`. They retain their strict manual receipt guards. Plain `--step` is still an offline plan; stale staging from an older source is ignored by planning, never accepted as a current publication receipt. The manual handoff below remains useful for explicit recovery. Fixture tests verify orchestration without publishing a release.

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

Keep build, tests and signing in private CI. After the source evidence above is resolved, configure a fine-grained credential restricted to **only `nixolas1/kvekk-audiobook-library-releases`**, with **Contents: read/write**, stored as the private Actions secret `PUBLIC_RELEASE_TOKEN`; a similarly scoped GitHub App installation token is an alternative. Give the ordinary workflow token only the access needed for the private build, and expose the public credential only to its publishing step.

The publishing step must explicitly select `--repo nixolas1/kvekk-audiobook-library-releases`, upload the verified universal and arm64 APKs, `SHA256SUMS`, notices and corresponding-source archive, and use a reviewed `--notes-file`. Do not use generated private-repository notes or publish private commit, issue, comparison or source URLs. Create the public release tag against a public repository commit using `--target`; use `--verify-tag` only if that public tag was deliberately created first. Never push private source history to supply a public release tag. From code76, publish only Kvekk-named universal and arm64 APKs. The generated schema1 manifest uses package `no.nixo.kvekk` and the primary Kvekk universal `apkUrl`; no compatibility aliases or optional branded URL bridge are generated.

From `2026.11.01.5`/code76, the Android application ID is `no.nixo.kvekk`, signed with the established certificate. This is a separate app installation from `app.mybooks`; no automatic library/account/settings migration is provided or claimed. Verify package, signer and version before installation. Never uninstall or clear the former real installation to test the new package.

## Updates and other channels

Public GitHub Releases provide the anonymous Obtainium source and the app's update manifest at `https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest/download/update.json`. The checker validates the schema, package, numeric version ordering and canonical version-pinned release URLs. It uses no private credentials.

The immutable schema1 manifest carries `schemaVersion`, `packageName`, `versionCode`, `versionName`, `releaseUrl` and the universal `apkUrl`, generated from the final build version. New releases also include an `artifacts` array with both `universal` and `arm64-v8a` entries. Each entry contains `abi`, its canonical version-pinned `url`, lowercase SHA-256 `sha256`, and exact byte `size`. The release tooling validates those values against the APK bytes during staging and anonymous verification. Attach the manifest with both APKs, checksums, notices and sources before publishing.

Updater-enabled builds select the supported ABI, stream into a private installation session, verify its size, digest, actual package and promised versionCode, and require explicit Android installation approval. Android enforces signing compatibility. Older installed builds and legacy manifests without artifact metadata retain the browser-download route; use that route once to bootstrap the first updater-enabled build. Listener instructions, permission recovery and isolated upgrade verification live in the [phone guide](phone-updates.md#update-from-kvekk).

Google Play is a separate distribution decision with its own signing, packaging and policy review. Public GitHub availability does not establish Play eligibility or authorize a Play submission.

For an explicitly requested Play internal test, follow the [manual Console handoff](play-internal-testing.md), including existing-key import, tester opt-in and a physical-car check with Unknown sources off. This does not publish or change the GitHub/website channel.
