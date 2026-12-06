#!/usr/bin/env python3
"""Generate original one-second audio fixtures for every supported folder import format."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]
FORMATS = {
    "mp3": ("libmp3lame", "mp3"), "m4b": ("aac", "ipod"),
    "m4a": ("aac", "ipod"), "aac": ("aac", "adts"),
    "ogg": ("vorbis", "ogg"), "opus": ("libopus", "opus"),
    "flac": ("flac", "flac"), "wav": ("pcm_s16le", "wav"),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--output", type=Path, default=ROOT / "app/src/androidTest/assets/audio-formats")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    manifest = {"purpose": "Original generated tones; no purchased media or account material.",
                "ffmpeg": subprocess.check_output([args.ffmpeg, "-version"], text=True).splitlines()[0],
                "files": {}}
    for suffix, (codec, muxer) in FORMATS.items():
        target = args.output / ("tone." + suffix)
        command = [args.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i",
                   "sine=frequency=440:sample_rate=48000:duration=1", "-map_metadata", "-1",
                   "-ac", "2" if codec == "vorbis" else "1", "-strict", "experimental",
                   "-c:a", codec, "-f", muxer, str(target)]
        subprocess.run(command, check=True)
        manifest["files"][target.name] = {"codec": codec, "muxer": muxer,
            "sha256": hashlib.sha256(target.read_bytes()).hexdigest(), "bytes": target.stat().st_size}
    # Embedded JPEGs are common in audiobooks. Probing/remuxing their audio must
    # continue to work when the Android build omits video decoders.
    for suffix, codec in [("mp3", "libmp3lame"), ("m4b", "aac")]:
        target = args.output / ("tone-with-cover." + suffix)
        command = [args.ffmpeg, "-v", "error", "-y", "-i", str(args.output / "tone.wav"),
                   "-i", str(ROOT / "app/src/androidTest/assets/website-fixtures/cover-3.jpg"),
                   "-map", "0:a:0", "-map", "1:v:0", "-map_metadata", "-1",
                   "-c:a", codec, "-c:v", "copy", "-disposition:v:0", "attached_pic", str(target)]
        subprocess.run(command, check=True)
        manifest["files"][target.name] = {"codec": codec, "attachedPicture": "cover-3.jpg",
            "sha256": hashlib.sha256(target.read_bytes()).hexdigest(), "bytes": target.stat().st_size}
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print("Generated eight original format fixtures and two embedded-cover variants in " + str(args.output))


if __name__ == "__main__":
    main()
