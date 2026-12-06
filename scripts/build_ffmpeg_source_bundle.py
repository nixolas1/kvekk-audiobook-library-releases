#!/usr/bin/env python3
"""Package pinned FFmpegKit corresponding sources; never builds Android or publishes.

Use --fetch to populate the cache; subsequent runs verify every archive offline.
The lock records the parent and custom AAR hashes, build recipe and upstream source commits.
"""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import tarfile
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent.parent
LOCK = ROOT / "scripts/ffmpeg-source-lock.json"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verified_download(path, url, expected, fetch):
    if not path.exists():
        if not fetch:
            raise ValueError(f"Missing {path.name}; populate cache with --fetch")
        path.parent.mkdir(parents=True, exist_ok=True)
        temporary = path.with_suffix(path.suffix + ".partial")
        try:
            urllib.request.urlretrieve(url, temporary)
            if digest(temporary) != expected:
                raise ValueError(f"SHA-256 mismatch: {path.name}")
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)
    if digest(path) != expected:
        raise ValueError(f"SHA-256 mismatch: {path.name}")
    return path


def native_manifest(aar):
    with zipfile.ZipFile(aar) as archive:
        return {
            name: hashlib.sha256(archive.read(name)).hexdigest()
            for name in sorted(archive.namelist())
            if name.startswith("jni/") and name.endswith(".so")
        }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--aar", type=Path, help="Checked-in custom AAR, defaults to the active source lock")
    parser.add_argument("--output", type=Path, default=ROOT / "dist/FFmpegKit-6.0.4-kvekk-audio-corresponding-source.tar.gz")
    parser.add_argument("--fetch", action="store_true")
    args = parser.parse_args()
    build_bundle(args.cache, args.aar, args.output, args.fetch)


def verified_aar(lock, aar=None):
    aar = aar or ROOT / lock["aarPath"]
    if digest(aar) != lock["aarSha256"]:
        raise ValueError("Custom FFmpeg AAR differs from the source lock")
    if native_manifest(aar) != lock["nativeSha256"]:
        raise ValueError("Custom FFmpeg native inventory differs from the source lock")
    with zipfile.ZipFile(aar) as archive:
        replaced = {f"lib{x}.so" for x in ("avcodec", "avdevice", "avfilter", "avformat", "avutil", "swresample", "swscale")}
        preserved = {n: hashlib.sha256(archive.read(n)).hexdigest() for n in archive.namelist()
                     if not (n.startswith("jni/") and Path(n).name in replaced)}
        if preserved != lock["parentMembersSha256"]:
            raise ValueError("Custom FFmpeg preserved parent members differ from source lock")
    recipe = ROOT / lock["recipePath"]
    if digest(recipe) != lock["recipeSha256"]:
        raise ValueError("Custom FFmpeg recipe differs from the source lock")
    return aar


def deterministic_tar(folder, output):
    """Stable source archive identity across checkout paths, users and timestamps."""
    with output.open("wb") as target, gzip.GzipFile(filename="", fileobj=target, mode="wb", mtime=0) as compressed:
        with tarfile.open(fileobj=compressed, mode="w", format=tarfile.PAX_FORMAT) as archive:
            for path in [folder, *sorted(folder.rglob("*"))]:
                info = archive.gettarinfo(str(path), arcname=str(Path(folder.name) / path.relative_to(folder)))
                info.uid = info.gid = 0
                info.uname = info.gname = ""
                info.mtime = 0
                info.mode = 0o755 if path.is_dir() else 0o644
                info.pax_headers = {}
                if path.is_file():
                    with path.open("rb") as source:
                        archive.addfile(info, source)
                else:
                    archive.addfile(info)


def build_bundle(cache, aar, output, fetch=False):
    lock = json.loads(LOCK.read_text())
    aar = verified_aar(lock, aar)
    archives = []
    for name, source in lock["sources"].items():
        url = f'https://codeload.github.com/{source["repository"]}/tar.gz/{source["commit"]}'
        path = verified_download(cache / source["archive"], url, source["sha256"], fetch)
        archives.append(path)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="kvekk-ffmpeg-sources-") as temporary:
        bundle = Path(temporary) / "FFmpegKit-6.0.4-kvekk-audio-corresponding-source"
        bundle.mkdir()
        source_dir = bundle / "archives"
        source_dir.mkdir()
        for archive in archives:
            shutil.copyfile(archive, source_dir / archive.name)
        shutil.copyfile(LOCK, bundle / "source-lock.json")
        (bundle / "scripts").mkdir()
        shutil.copyfile(ROOT / lock["recipePath"], bundle / "scripts/build_ffmpeg_audio_candidate.py")
        shutil.copyfile(Path(__file__), bundle / "scripts/build_ffmpeg_source_bundle.py")
        shutil.copyfile(ROOT / "docs/development/ffmpeg-source-bundle.md", bundle / "README.md")
        shutil.copyfile(ROOT / "app/src/main/assets/notices/FFMPEG-DISTRIBUTION.txt", bundle / "FFMPEG-DISTRIBUTION.txt")
        shutil.copytree(ROOT / "app/src/main/assets/notices/licenses", bundle / "licenses")
        (bundle / "native-sha256.json").write_text(json.dumps(native_manifest(aar), indent=2) + "\n")
        deterministic_tar(bundle, output)
    print(f"{output.name}: {output.stat().st_size} bytes; SHA256 {digest(output)}")
    print(f"Verified {len(archives)} pinned source archives, custom AAR and build recipe")
    return output


if __name__ == "__main__":
    main()
