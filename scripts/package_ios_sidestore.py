#!/usr/bin/env python3
"""Package a local, unsigned Kvekk iPhone build. Never sign, install or publish."""
import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import plistlib
import re
import shutil
import stat
import struct
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
DEFAULTS = json.loads((ROOT / "scripts/deploy-defaults.json").read_text())
REPO = DEFAULTS["publicRepository"]
SITE = DEFAULTS["website"]["url"]
MARKER = "KvekkSideStore.json"
CHUNK = 1024 * 1024


def project_identity():
    # These settings are plain scalars in the XcodeGen spec. Fail on ambiguity.
    project = (ROOT / "ios/project.yml").read_text()
    app = project.split("\n  MyAudiobooks:\n", 1)[1].split("\n  MyAudiobooksTests:", 1)[0]

    def scalar(block, key):
        values = re.findall(rf"^ +{key}: ['\"]?([a-zA-Z0-9.]+)['\"]? *$", block, re.M)
        if len(values) != 1:
            raise ValueError(f"Expected a single {key} in ios/project.yml")
        return values[0]

    return {
        "CFBundleDisplayName": scalar(app, "CFBundleDisplayName"),
        "CFBundleIdentifier": scalar(app, "PRODUCT_BUNDLE_IDENTIFIER"),
        "CFBundleShortVersionString": scalar(project, "MARKETING_VERSION"),
        "CFBundleVersion": scalar(project, "CURRENT_PROJECT_VERSION"),
        "MinimumOSVersion": scalar(project, "IPHONEOS_DEPLOYMENT_TARGET"),
    }


def validate_executable(path):
    """Check the actual thin arm64 executable, including its Apple target platform."""
    if not path.is_file() or path.is_symlink() or not path.stat().st_mode & 0o111:
        raise ValueError("Missing executable or execute permission")
    with path.open("rb") as binary:
        header = binary.read(32)
        if len(header) != 32:
            raise ValueError("Truncated Mach-O header")
        magic, cpu, _, kind, count, size, _, _ = struct.unpack("<8I", header)
        if (magic, cpu, kind) != (0xFEEDFACF, 0x0100000C, 2) or size > 16 * CHUNK:
            raise ValueError("Expected an arm64 Mach-O executable")
        commands = binary.read(size)
    platform = None
    offset = 0
    for _ in range(count):
        if offset + 8 > len(commands):
            raise ValueError("Truncated Mach-O load command")
        command, length = struct.unpack_from("<II", commands, offset)
        if length < 8 or offset + length > len(commands):
            raise ValueError("Invalid Mach-O load command")
        if command == 0x1D:  # LC_CODE_SIGNATURE
            raise ValueError("Build an unsigned app with CODE_SIGNING_ALLOWED=NO")
        if command == 0x32:  # LC_BUILD_VERSION
            if length < 24 or platform is not None:
                raise ValueError("Invalid Mach-O build version")
            platform = struct.unpack_from("<I", commands, offset + 8)[0]
        offset += length
    if offset != size or platform != 2:  # PLATFORM_IOS (simulator is 7)
        raise ValueError("Expected a physical iOS executable")


def inspect_app(app):
    if app.name != "MyAudiobooks.app" or app.parent.name != "Release-iphoneos" or app.is_symlink():
        raise ValueError("Use the original Release-iphoneos/MyAudiobooks.app")
    if (app / "_CodeSignature").exists() or (app / MARKER).exists():
        raise ValueError("Use the unmodified unsigned build")
    plist = app / "Info.plist"
    if plist.is_symlink():
        raise ValueError("Unexpected Info.plist link")
    info = plistlib.loads(plist.read_bytes())
    expected = {
        **project_identity(),
        "CFBundleExecutable": "MyAudiobooks", "CFBundlePackageType": "APPL",
        "DTPlatformName": "iphoneos", "CFBundleSupportedPlatforms": ["iPhoneOS"],
        "UIDeviceFamily": [1],
    }
    for key, value in expected.items():
        if info.get(key) != value:
            raise ValueError(f"{key} must match {value!r}")
    validate_executable(app / info["CFBundleExecutable"])
    privacy = {key: value for key, value in info.items() if key.endswith("UsageDescription")}
    if not privacy.get("NSLocalNetworkUsageDescription") or not all(
            isinstance(value, str) and value.strip() for value in privacy.values()):
        raise ValueError("Missing privacy usage description")
    version = info["CFBundleShortVersionString"]
    build = info["CFBundleVersion"]
    if not re.fullmatch(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}", version) or not re.fullmatch(r"[1-9][0-9]*", build):
        raise ValueError("Expected stable numeric iOS version and build")
    return {
        "name": info["CFBundleDisplayName"], "bundleIdentifier": info["CFBundleIdentifier"],
        "version": version, "build": build, "minOSVersion": info["MinimumOSVersion"],
        "appPermissions": {"entitlements": [], "privacy": privacy},
        "filename": f"Kvekk-iOS-{version}-{build}.ipa",
    }


def encoded(value):
    return (json.dumps(value, sort_keys=True, indent=2, ensure_ascii=False) + "\n").encode()


def write_archive(app, target):
    # Default ZipInfo time is fixed (1980-01-01). No Finder metadata or host paths.
    prefix = "Payload/" + app.name + "/"
    with zipfile.ZipFile(target, "w") as archive:
        def entry(name, mode):
            item = zipfile.ZipInfo(prefix + name)
            item.create_system = 3
            item.external_attr = mode << 16
            item.compress_type = zipfile.ZIP_DEFLATED
            return item

        # Only the packaged copy opts in to the SideStore settings and update channel.
        archive.writestr(entry(MARKER, stat.S_IFREG | 0o644), encoded({"channel": "sidestore"}))
        for path in sorted(app.rglob("*")):
            name = path.relative_to(app).as_posix()
            if path.name == ".DS_Store" or path.name.startswith("._"):
                continue
            if path.suffix in {".mobileprovision", ".entitlements", ".appex", ".app", ".xctest", ".p12"}:
                raise ValueError(f"Unexpected signing material or nested target: {name}")
            if path.is_symlink():
                raise ValueError(f"Unexpected link in iPhone bundle: {name}")
            if path.is_dir():
                archive.writestr(entry(name + "/", stat.S_IFDIR | 0o755), b"")
            elif path.is_file():
                mode = 0o755 if path.stat().st_mode & 0o111 else 0o644
                with path.open("rb") as source, archive.open(entry(name, stat.S_IFREG | mode), "w") as dest:
                    shutil.copyfileobj(source, dest, CHUNK)
            else:
                raise ValueError(f"Unexpected special file: {name}")


def digest(stream, limit):
    sha = hashlib.sha256()
    size = 0
    while chunk := stream.read(CHUNK):
        size += len(chunk)
        if size > limit:
            raise ValueError("IPA exceeds expected size")
        sha.update(chunk)
    if size != limit:
        raise ValueError("IPA size mismatch")
    return sha.hexdigest()


def package(app, output):
    record = inspect_app(app)
    if output.resolve().is_relative_to(app.resolve()):
        raise ValueError("Output must be outside the app")
    output.mkdir(parents=True, exist_ok=True)
    ipa = output / record["filename"]
    with tempfile.TemporaryDirectory(dir=output) as scratch:
        temp = Path(scratch) / ipa.name
        write_archive(app, temp)
        with zipfile.ZipFile(temp) as archive:
            if archive.testzip() is not None:
                raise ValueError("Corrupt IPA")
        record["size"] = temp.stat().st_size
        with temp.open("rb") as stream:
            record["sha256"] = digest(stream, record["size"])
        temp.replace(ipa)
    (output / "SHA256SUMS").write_text(f"{record['sha256']}  {ipa.name}\n")
    (output / "ios-app.json").write_bytes(encoded(record))
    return record


def anonymous(url):
    request = urllib.request.Request(url, headers={"User-Agent": "Kvekk-iOS-release-verification"})
    return urllib.request.urlopen(request, timeout=60)


def verified_source(record):
    """Derive public metadata only from the matching published release and actual bytes."""
    version = record["version"]
    tag = f"ios-v{version}"
    api = f"https://api.github.com/repos/{REPO}/releases"
    url = f"https://github.com/{REPO}/releases/download/{tag}/{record['filename']}"
    with anonymous(f"{api}/tags/{tag}") as response:
        release = json.loads(response.read(CHUNK))
    if release.get("tag_name") != tag or release.get("draft") is not False or release.get("prerelease") is not False:
        raise ValueError("Expected a published stable iOS release")
    with anonymous(f"{api}/latest") as response:
        latest = json.loads(response.read(CHUNK))
    if not latest.get("tag_name", "").startswith("v"):
        raise ValueError("Keep the Android release as GitHub Latest")
    published = release["published_at"]
    if dt.datetime.strptime(published, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc) > dt.datetime.now(dt.timezone.utc):
        raise ValueError("Release is in the future")
    notes = (release.get("body") or "").strip()
    if not notes or len(notes.encode()) > 4096:
        raise ValueError("Expected public iOS notes of 1–4096 bytes")
    matches = [asset for asset in release["assets"] if asset["name"] == record["filename"]]
    if len(matches) != 1 or matches[0].get("state") != "uploaded" or matches[0].get("browser_download_url") != url:
        raise ValueError("Missing version-pinned public IPA")
    asset = matches[0]
    if asset.get("size") != record["size"] or asset.get("digest") not in (None, "sha256:" + record["sha256"]):
        raise ValueError("Public IPA metadata mismatch")
    with anonymous(url) as response:
        if digest(response, record["size"]) != record["sha256"]:
            raise ValueError("Public IPA checksum mismatch")
    # SideStore treats marketplaceID and buildVersion as notarization fields.
    item = {key: record[key] for key in ("version", "size", "sha256", "minOSVersion")}
    item.update(date=published, localizedDescription=notes, downloadURL=url)
    app = {key: record[key] for key in ("name", "bundleIdentifier", "appPermissions")}
    app.update(developerName="Nixo", iconURL=SITE + "/ios/kvekk.png",
               localizedDescription="Find, download and listen to audiobooks on your iPhone.",
               versions=[item])
    source = {"name": "Kvekk", "identifier": "no.kvekk.sidestore",
              "sourceURL": SITE + "/ios/source.json", "apps": [app]}
    if len(encoded(source)) > 64 * 1024:
        raise ValueError("Oversized SideStore source")
    return source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["package", "verify-hosted"])
    parser.add_argument("--app", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path, help="Scratch directory outside the website")
    args = parser.parse_args()
    if args.output.resolve().is_relative_to(ROOT / "website"):
        parser.error("Write to scratch, never directly to the website")
    try:
        record = package(args.app, args.output)
        print(args.output / record["filename"], record["size"], "bytes", record["sha256"])
        if args.action == "verify-hosted":
            source = verified_source(record)
            (args.output / "source.json").write_bytes(encoded(source))
            print("Verified public bytes. Review", args.output / "source.json")
    except (KeyError, OSError, ValueError, plistlib.InvalidFileException, zipfile.BadZipFile) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
