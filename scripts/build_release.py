#!/usr/bin/env python3
"""Build, check and package a signed APK for GitHub Releases / Obtainium.

Signing values come from the environment (CI) or private local release.json.
Never prints signing credentials. Run with JDK 17 and Android SDK 36 available.
"""
from datetime import date
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NAMES = ("RELEASE_KEYSTORE_PATH", "RELEASE_KEYSTORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")


STABLE_TAG = re.compile(r"v\d+\.\d+\.\d+(?:\.[1-9]\d*)?")


def android_version(source, label):
    """Read the literal Android version declarations; fail rather than guess."""
    source = re.sub(r"/\*.*?\*/|//[^\n]*", "", source, flags=re.DOTALL)
    codes = re.findall(r"^\s*versionCode\s*=\s*([1-9]\d*)\s*$", source, re.MULTILINE)
    names = re.findall(r'^\s*versionName\s*=\s*"(\d+\.\d+\.\d+(?:\.[1-9]\d*)?)"\s*$', source, re.MULTILINE)
    if len(codes) != 1 or len(names) != 1:
        raise ValueError(f"Cannot read one literal stable Android versionName/versionCode from {label}.")
    name = names[0]
    parts = name.split(".")
    if len(parts[0]) == 4:
        try:
            date(*(int(part) for part in parts[:3]))
        except ValueError as error:
            raise ValueError(f"Invalid calendar Android version in {label}.") from error
        if len(parts[1]) != 2 or len(parts[2]) != 2:
            raise ValueError(f"Calendar Android version must use yyyy.MM.dd in {label}.")
    elif len(parts) != 3:
        raise ValueError(f"Only calendar Android versions allow a same-day suffix in {label}.")
    return name, int(codes[0])


def validate_version_history(candidate, head, releases):
    """Releases are (tag, commit, (versionName, versionCode)) from local refs."""
    name, code = candidate
    for tag, commit, version in releases:
        if not STABLE_TAG.fullmatch(tag):
            continue
        if tag != "v" + version[0]:
            raise ValueError(f"Android tag {tag} disagrees with its source version {version[0]}.")
        if tag == "v" + name:
            if commit != head:
                raise ValueError(f"Android version {name} is already tagged at another commit; choose a new version.")
            if version != candidate:
                raise ValueError(f"Android version {name} differs from its immutable tag; choose a new version.")
            continue  # Exact tagged HEAD can be rebuilt for verification and its original CI run.
        if code <= version[1]:
            raise ValueError(f"Android versionCode {code} must exceed {tag}'s versionCode {version[1]}.")


def repair_ci_checkout_tag(env, root):
    """Rehydrate checkout's lightweight tag only when origin and HEAD agree."""
    tag = env.get("GITHUB_REF_NAME", "")
    if env.get("GITHUB_REF_TYPE") != "tag" or not STABLE_TAG.fullmatch(tag):
        return
    ref = "refs/tags/" + tag
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=root, text=True,
                                       stderr=subprocess.PIPE).strip()
    if git("cat-file", "-t", ref) != "commit":
        return  # Full-history checkout already has the real annotated tag object.
    old = git("rev-parse", ref)
    fetched = "refs/ci-release-history/" + tag
    subprocess.run(["git", "fetch", "--no-tags", "origin", ref + ":" + fetched],
                   cwd=root, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    # Never overwrite a genuinely different release target, even in local refs.
    if git("rev-parse", fetched + "^{commit}") != old or git("rev-parse", "HEAD") != old:
        raise ValueError("CI checkout tag differs from origin or HEAD; refusing to replace it.")
    git("update-ref", ref, git("rev-parse", fetched), old)


def prepare_ci_version_history(env, root=ROOT):
    """Only GitHub Actions refreshes refs here; ordinary local builds stay offline."""
    if env.get("GITHUB_ACTIONS") != "true":
        return
    try:
        shallow = subprocess.check_output(
            ["git", "rev-parse", "--is-shallow-repository"], cwd=root, text=True,
            stderr=subprocess.PIPE).strip()
        if shallow not in {"true", "false"}:
            raise ValueError("Cannot determine whether CI Git history is shallow.")
        repair_ci_checkout_tag(env, root)
        # Full checkouts can still lack tags created since checkout; refresh that inventory too.
        command = ["git", "fetch"] + (["--unshallow"] if shallow == "true" else []) + ["--tags", "origin"]
        subprocess.run(command, cwd=root, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    except (OSError, subprocess.CalledProcessError) as error:
        # Do not echo Git diagnostics: an authenticated remote may contain credentials.
        raise ValueError("Cannot prepare CI Android release history; Git history/tag fetch failed.") from error
    print("Refreshed full Git history and Android release tag inventory in GitHub Actions.")


def public_legacy_release_history(path):
    """Offline versions from public manifests, pinned to immutable public Git objects."""
    data = json.loads(Path(path).read_text())
    repository = "nixolas1/kvekk-audiobook-library-releases"
    if data.get("schemaVersion") != 1 or data.get("repository") != repository or not isinstance(data.get("releases"), list):
        raise ValueError("Invalid public legacy release history.")
    result = {}
    for release in data["releases"]:
        tag = release.get("tag", "")
        name, code = release.get("versionName"), release.get("versionCode")
        if (not STABLE_TAG.fullmatch(tag) or tag != "v" + str(name) or type(code) is not int or code <= 0 or
                not all(re.fullmatch(r"[0-9a-f]{40}", release.get(key, "")) for key in ("tagObject", "commit")) or
                release.get("manifestUrl") != f"https://github.com/{repository}/releases/download/{tag}/update.json" or tag in result):
            raise ValueError("Invalid or duplicate public legacy release record.")
        android_version(f'versionName = "{name}"\nversionCode = {code}\n', tag)
        result[tag] = release
    return result


def check_local_version_history(root=ROOT, legacy_history_file=None):
    """Offline only: callers fetch remote Android tags before publication."""
    def git(*args):
        try:
            return subprocess.check_output(["git", *args], cwd=root, text=True, stderr=subprocess.PIPE).strip()
        except (OSError, subprocess.CalledProcessError) as error:
            raise ValueError(f"Cannot inspect local Android release history (git {' '.join(args)} failed).") from error

    if git("rev-parse", "--is-shallow-repository") != "false":
        raise ValueError("Android version safety requires full Git history; fetch with --unshallow and --tags before release.")
    try:
        candidate = android_version((root / "app/build.gradle.kts").read_text(), "app/build.gradle.kts")
    except OSError as error:
        raise ValueError("Cannot read app/build.gradle.kts for Android version safety.") from error
    head = git("rev-parse", "HEAD")
    legacy = public_legacy_release_history(legacy_history_file or ROOT / "scripts/public-legacy-release-history.json")
    releases = []
    for tag in git("tag", "--list", "v*").splitlines():
        if STABLE_TAG.fullmatch(tag):
            commit = git("rev-parse", f"refs/tags/{tag}^{{commit}}")
            source_error = None
            try:
                version = android_version(git("show", f"refs/tags/{tag}:app/build.gradle.kts"), tag)
            except ValueError as error:
                source_error = error
                version = None
            # Early public releases were asset-only, and migration tags can point
            # at an older Android tree. Only the pinned public manifest record may
            # supply their version; unknown missing or malformed history still fails.
            if version is None or tag != "v" + version[0]:
                record = legacy.get(tag)
                if record is None:
                    if source_error is not None: raise source_error
                    raise ValueError(f"Android tag {tag} disagrees with its source version {version[0]}.")
                if record["commit"] != commit or record["tagObject"] != git("rev-parse", f"refs/tags/{tag}"):
                    raise ValueError(f"Legacy public Android tag {tag} differs from its pinned Git objects.")
                version = record["versionName"], record["versionCode"]
            releases.append((tag, commit, version))
    validate_version_history(candidate, head, releases)
    print(f"Android version safety passed against {len(releases)} locally available stable tags only (no remote fetch).")
    return candidate


def verify_output_version(info, candidate):
    if (info["versionName"], info["versionCode"]) != candidate:
        raise ValueError("Built APK version does not match app/build.gradle.kts checked by Android version safety.")


def certificate_matches(verification, expected):
    # Signer prefixes vary by tool version and scheme. Check every certificate,
    # not public-key digests, so an unfamiliar prefix cannot hide another signer.
    fingerprints = re.findall(
        r"^[^\r\n]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$",
        verification, re.MULTILINE,
    )
    return bool(fingerprints) and all(value.lower() == expected.lower() for value in fingerprints)


def release_outputs(metadata):
    """Select the universal and phone APKs by ABI, never by output order."""
    if metadata["applicationId"] != "no.nixo.kvekk":
        raise ValueError("Expected APKs for no.nixo.kvekk.")
    outputs = {}
    for info in metadata["elements"]:
        filters = info["filters"]
        if not filters:
            abi = "universal"
        elif len(filters) == 1 and filters[0]["filterType"] == "ABI":
            abi = filters[0]["value"]
        else:
            raise ValueError("Unexpected APK filters.")
        if abi not in {"universal", "arm64-v8a", "x86_64"} or abi in outputs:
            raise ValueError("Unexpected or duplicate APK architecture.")
        outputs[abi] = info
    if not {"universal", "arm64-v8a"}.issubset(outputs):
        raise ValueError("Expected both universal and arm64-v8a APKs.")
    if len({(i["versionName"], i["versionCode"]) for i in outputs.values()}) != 1:
        raise ValueError("APK versions must match.")
    return [(abi, outputs[abi]) for abi in ("universal", "arm64-v8a")]


def verify_apk_abis(apk, abi):
    with zipfile.ZipFile(apk) as archive:
        actual = {name.split('/')[1] for name in archive.namelist()
                  if name.startswith('lib/') and name.endswith('.so')}
    expected = {"arm64-v8a", "x86_64"} if abi == "universal" else {abi}
    if actual != expected:
        raise ValueError(f"Wrong native architectures in {apk.name}: {sorted(actual)}")



def release_asset_names(version, abi):
    if not STABLE_TAG.fullmatch("v" + version) or abi not in {"universal", "arm64-v8a"}:
        raise ValueError("Expected a stable version and a supported release architecture.")
    suffix = "" if abi == "universal" else "-arm64-v8a"
    return (f"Kvekk-v{version}{suffix}.apk",)


def public_update_manifest(version, code, artifacts=None):
    repository = "nixolas1/kvekk-audiobook-library-releases"
    base = f"https://github.com/{repository}/releases"
    (filename,) = release_asset_names(version, "universal")
    return dict(schemaVersion=1, packageName="no.nixo.kvekk", versionCode=code, versionName=version,
                releaseUrl=f"{base}/tag/v{version}", apkUrl=f"{base}/download/v{version}/{filename}",
                artifacts=artifacts or [])


def validate_update_manifest(manifest, version, code, folder=None):
    artifacts = manifest.get("artifacts", [])
    expected = public_update_manifest(version, code, artifacts)
    if "artifacts" not in manifest:
        expected.pop("artifacts")  # Published legacy metadata remains usable.
    if manifest != expected:
        raise ValueError("Noncanonical update manifest.")
    if not isinstance(artifacts, list):
        raise ValueError("Invalid update artifacts.")
    seen = set()
    for artifact in artifacts:
        abi = artifact.get("abi")
        if abi not in {"universal", "arm64-v8a"} or abi in seen:
            raise ValueError("Invalid update architecture.")
        seen.add(abi)
        filename = release_asset_names(version, abi)[0]
        url = f"https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v{version}/{filename}"
        if (set(artifact) != {"abi", "url", "sha256", "size"} or artifact["url"] != url or
                not re.fullmatch(r"[0-9a-f]{64}", artifact["sha256"]) or
                type(artifact["size"]) is not int or not 0 < artifact["size"] <= 512 * 1024 * 1024):
            raise ValueError("Invalid update artifact metadata.")
        if folder is not None:
            path = Path(folder) / filename
            if path.stat().st_size != artifact["size"] or hashlib.sha256(path.read_bytes()).hexdigest() != artifact["sha256"]:
                raise ValueError("Update artifact bytes differ from manifest.")
    if artifacts and seen != {"universal", "arm64-v8a"}:
        raise ValueError("Missing release update architecture.")


def gradle_command(root=ROOT, skip_checks=False):
    """Build the Gradle invocation for signed release packaging."""
    cmd = [str(root / "gradlew"), "--no-daemon", "-PreleaseApkSplits=true"]
    if skip_checks:
        cmd.extend([":app:assembleDirectRelease", "-x", "lintVitalDirectRelease"])
    else:
        cmd.extend([":app:testDirectDebugUnitTest", ":app:testPlayDebugUnitTest", ":app:testFdroidDebugUnitTest", ":app:lintDirectRelease", ":app:lintPlayRelease", ":app:lintFdroidRelease", ":app:assembleDirectRelease"])
    return cmd


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--skip-checks",
        action="store_true",
        help="Skip JVM unit tests and release lint during packaging (use when checks already ran on this commit).",
    )
    args = parser.parse_args(argv)
    from build_ffmpeg_source_bundle import verified_aar
    verified_aar(json.loads((ROOT / "scripts/ffmpeg-source-lock.json").read_text()))
    env = dict(os.environ)
    try:
        prepare_ci_version_history(env)
        candidate = check_local_version_history()
    except ValueError as error:
        raise SystemExit(str(error)) from None
    if not all(env.get(name) for name in NAMES):
        config = Path(env.get("MYAUDIOBOOKS_SIGNING_CONFIG", str(Path.home() / ".local/share/myaudiobooks/signing/release.json")))
        if config.is_file():
            saved = json.loads(config.read_text())
            for name in NAMES:
                if not env.get(name):
                    env[name] = saved.get(name, "")
    if not all(env.get(name) for name in NAMES):
        raise SystemExit("Release signing is missing. See docs/development/phone-updates.md.")
    if not Path(env["RELEASE_KEYSTORE_PATH"]).is_file():
        raise SystemExit("Release keystore file is missing.")
    subprocess.run(gradle_command(ROOT, skip_checks=args.skip_checks), cwd=ROOT, env=env, check=True)
    output = ROOT / "app/build/outputs/apk/direct/release"
    metadata = json.loads((output / "output-metadata.json").read_text())
    outputs = release_outputs(metadata)
    for _, info in outputs:
        verify_output_version(info, candidate)
    version = outputs[0][1]["versionName"]
    if not STABLE_TAG.fullmatch("v" + version):
        raise SystemExit("Expected a stable numeric release version.")
    if env.get("GITHUB_REF_TYPE") == "tag" and env.get("GITHUB_REF_NAME") != "v" + version:
        raise SystemExit("Git tag does not match the APK version.")
    sdk = Path(env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT") or str(Path.home() / "Library/Android/sdk"))
    candidates = [p for p in (sdk / "build-tools").glob("*/apksigner") if re.fullmatch(r"\d+\.\d+\.\d+", p.parent.name)]
    if not candidates:
        raise SystemExit("Android SDK apksigner was not found.")
    signer = max(candidates, key=lambda p: tuple(map(int, p.parent.name.split("."))))
    expected = (ROOT / "docs/development/release-signing.sha256").read_text().strip().lower()
    # Validate all outputs before packaging either one for publication.
    for abi, info in outputs:
        apk = output / info["outputFile"]
        verify_apk_abis(apk, abi)
        verification = subprocess.check_output([str(signer), "verify", "--verbose", "--print-certs", str(apk)], env=env, text=True)
        if not certificate_matches(verification, expected):
            print(verification)  # Public certificate diagnostics only.
            raise SystemExit("APK signing identity differs from the established release certificate.")
    dest = ROOT / "dist"
    dest.mkdir(exist_ok=True)
    checksums = []
    artifacts = []
    for abi, info in outputs:
        checksum = hashlib.sha256((output / info["outputFile"]).read_bytes()).hexdigest()
        for filename in release_asset_names(version, abi):
            target = dest / filename
            shutil.copyfile(output / info["outputFile"], target)
            checksums.append(f"{checksum}  {target.name}\n")
            artifacts.append(dict(abi=abi, url=f"https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v{version}/{filename}", sha256=checksum, size=target.stat().st_size))
            print(f"Verified signed APK: {target} (versionCode {info['versionCode']}, {abi})")
    manifest = dest / "update.json"
    manifest.write_text(json.dumps(public_update_manifest(version, candidate[1], artifacts), indent=2) + "\n")
    checksums.append(f"{hashlib.sha256(manifest.read_bytes()).hexdigest()}  {manifest.name}\n")
    (dest / "SHA256SUMS").write_text("".join(checksums))


if __name__ == "__main__":
    main()
