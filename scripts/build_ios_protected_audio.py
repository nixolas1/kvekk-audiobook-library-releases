#!/usr/bin/env python3
"""Build pinned minimal official FFmpeg static Apple libraries; designated build owner only.
No global tool installation. Apple slice packaging follows FFmpegKitNext's device/simulator split,
but its command wrapper, full CLI, network stack and optional external libraries are not built.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import plistlib
import shutil
import subprocess
import tarfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
FFMPEG_COMMIT = "946fcce07b6dcd0331c8cc609192aeff5e1924f8"  # official n9.0.2; also FFmpegKitNext v9.0.1
SOURCE_SHA256 = "0aa2b1de2a5698b20a23e93d539a9a8e82ca0117496c5bdf05d198805f42bb3b"
OPTIONS = ["--disable-autodetect", "--disable-everything", "--disable-network", "--disable-gpl",
           "--disable-nonfree", "--disable-version3", "--disable-programs", "--disable-doc",
           "--enable-static", "--disable-shared", "--enable-pic", "--enable-pthreads",
           "--disable-avdevice", "--disable-avfilter", "--disable-swscale",
           "--enable-avformat", "--enable-avcodec", "--enable-avutil", "--enable-swresample",
           "--enable-demuxer=mov,mpegts,aac,ogg,mp3,flac,matroska", "--enable-muxer=ipod,mp4", "--enable-protocol=file",
           "--enable-decoder=aac,aac_latm,vorbis,mp3,opus,flac", "--enable-parser=aac,vorbis,mpegaudio,opus,flac", "--enable-bsf=aac_adtstoasc", "--enable-encoder=aac"]


def capture(*command):
    return subprocess.check_output(command, text=True).strip()


def run(command, cwd):
    subprocess.run([str(value) for value in command], cwd=cwd, check=True)


def dependency_identity():
    """Everything that selects a library build, independent of its output directory."""
    return {"commit": FFMPEG_COMMIT, "sourceSHA256": SOURCE_SHA256, "options": OPTIONS,
            "deploymentTarget": "26.0", "xcode": capture("xcodebuild", "-version"),
            "sdks": {sdk: {"path": capture("xcrun", "--sdk", sdk, "--show-sdk-path"),
                           "version": capture("xcrun", "--sdk", sdk, "--show-sdk-version"),
                           "build": capture("xcrun", "--sdk", sdk, "--show-sdk-build-version"),
                           "clang": capture("xcrun", "--sdk", sdk, "--find", "clang")}
                     for sdk in ["iphoneos", "iphonesimulator"]}}


def framework_hashes(framework):
    if framework.is_symlink() or not framework.is_dir():
        raise ValueError("Missing or symlinked framework")
    info = plistlib.loads((framework / "Info.plist").read_bytes())
    slices = info.get("AvailableLibraries", [])
    platforms = {(item.get("SupportedPlatform"), item.get("SupportedPlatformVariant", "")) for item in slices}
    if len(slices) != 2 or platforms != {("ios", ""), ("ios", "simulator")} or any(item.get("SupportedArchitectures") != ["arm64"] for item in slices):
        raise ValueError("Unexpected protected-audio slices")
    hashes = {}
    for file in sorted(framework.rglob("*")):
        if file.is_symlink():
            raise ValueError("Symlinked framework contents")
        if file.is_file():
            hashes[str(file.relative_to(framework))] = hashlib.sha256(file.read_bytes()).hexdigest()
    for item in slices:
        library = framework / item["LibraryIdentifier"] / item["LibraryPath"]
        if not library.is_file() or library.stat().st_size <= 0:
            raise ValueError("Missing static library")
    return hashes


def cache_valid(output, identity):
    try:
        manifest = json.loads((output / "build-manifest.json").read_text())
        hashes = framework_hashes(output / "MAFFmpeg.xcframework")
        return manifest.get("identity") == identity and bool(hashes) and manifest.get("frameworkSHA256") == hashes
    except (ValueError, KeyError, OSError):
        return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jobs", type=int, default=4)
    parser.add_argument("--attest-existing", action="store_true", help="enrich the just-built legacy manifest only when all pinned commands match")
    parser.add_argument("--prepare-only", action="store_true", help="verify source only; do not compile")
    args = parser.parse_args()
    if not 1 <= args.jobs <= 32:
        parser.error("--jobs must be between 1 and 32")
    cache = ROOT / "ios/ThirdParty/.build/protected-audio"
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / f"ffmpeg-{FFMPEG_COMMIT}.tar.gz"
    if not archive.exists():
        url = f"https://codeload.github.com/FFmpeg/FFmpeg/tar.gz/{FFMPEG_COMMIT}"
        with urllib.request.urlopen(url) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != SOURCE_SHA256:
            raise SystemExit("Official FFmpeg source checksum mismatch")
        archive.write_bytes(data)
    if hashlib.sha256(archive.read_bytes()).hexdigest() != SOURCE_SHA256:
        raise SystemExit("Cached FFmpeg source checksum mismatch")
    source = cache / f"FFmpeg-{FFMPEG_COMMIT}"
    if not source.exists():
        with tarfile.open(archive) as package:
            package.extractall(cache, filter="data")
    if args.prepare_only:
        print(source)
        return
    for tool in ["xcrun", "xcodebuild", "make", "/usr/bin/libtool"]:
        if not shutil.which(tool):
            raise SystemExit(f"Missing existing build prerequisite: {tool}; no global packages were installed")
    output = ROOT / "ios/ThirdParty/ProtectedAudio"
    output.mkdir(parents=True, exist_ok=True)
    identity = dependency_identity()
    if cache_valid(output, identity):
        print(output)
        return
    slices = []
    commands = []
    configurations = []
    for sdk, triple in [("iphoneos", "arm64-apple-ios26.0"), ("iphonesimulator", "arm64-apple-ios26.0-simulator")]:
        build = cache / sdk
        install = build / "installed"
        build.mkdir(parents=True, exist_ok=True)
        sdk_path = identity["sdks"][sdk]["path"]
        clang = identity["sdks"][sdk]["clang"]
        ar = capture("xcrun", "--sdk", sdk, "--find", "ar")
        ranlib = capture("xcrun", "--sdk", sdk, "--find", "ranlib")
        flags = f"-target {triple} -isysroot {sdk_path} -fPIC"
        command = [source / "configure", "--enable-cross-compile", "--target-os=darwin", "--arch=aarch64",
                   "--cpu=apple-m1", f"--cc={clang}", f"--as={clang}", f"--ar={ar}", f"--ranlib={ranlib}",
                   f"--sysroot={sdk_path}", f"--extra-cflags={flags}", f"--extra-ldflags={flags}",
                   f"--prefix={install}"] + OPTIONS
        commands.append([str(value) for value in command])
        configurations.append((build, install, command))
    if args.attest_existing:
        manifest_path = output / "build-manifest.json"
        manifest = json.loads(manifest_path.read_text())
        if (manifest.get("commit") != FFMPEG_COMMIT or manifest.get("sourceSHA256") != SOURCE_SHA256 or
                manifest.get("options") != OPTIONS or manifest.get("commands") != commands):
            raise SystemExit("Cannot attest an existing artifact built with different source/options/SDK commands")
        manifest["identity"] = identity
        manifest["frameworkSHA256"] = framework_hashes(output / "MAFFmpeg.xcframework")
        manifest["attestation"] = "Explicit build-owner enrichment of the just-built matching artifact; no rebuild"
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n")
        print(output)
        return
    for build, install, command in configurations:
        # A changed toolchain/SDK must not reuse object files from an earlier identity.
        if build.is_symlink():
            raise SystemExit("Refusing a symlinked build cache")
        if build.exists():
            shutil.rmtree(build)
        build.mkdir(parents=True)
        run(command, build)
        run(["make", f"-j{args.jobs}"], build)
        run(["make", "install"], build)
        libraries = [install / "lib" / name for name in ["libavformat.a", "libavcodec.a", "libavutil.a", "libswresample.a"]]
        combined = build / "libMAFFmpeg.a"
        run(["/usr/bin/libtool", "-static", "-o", combined] + libraries, build)
        slices += ["-library", str(combined), "-headers", str(install / "include")]
    framework = output / "MAFFmpeg.xcframework"
    if framework.is_symlink():
        raise SystemExit("Refusing to replace a symlinked build output")
    if framework.exists():
        shutil.rmtree(framework)
    run(["xcodebuild", "-create-xcframework"] + slices + ["-output", framework], ROOT)
    for filename in ["LICENSE.md", "COPYING.LGPLv2.1"]:
        shutil.copy2(source / filename, output / filename)
    manifest = {"upstream": "https://github.com/FFmpeg/FFmpeg", "release": "n9.0.2",
                "commit": FFMPEG_COMMIT, "sourceSHA256": SOURCE_SHA256,
                "options": OPTIONS, "commands": commands, "architectures": ["arm64-device", "arm64-simulator"],
                "deploymentTarget": "26.0", "licenseConfiguration": "LGPL-2.1-or-later; GPL/nonfree/version3 disabled",
                "identity": identity, "frameworkSHA256": framework_hashes(framework)}
    (output / "build-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(output)


if __name__ == "__main__":
    main()
