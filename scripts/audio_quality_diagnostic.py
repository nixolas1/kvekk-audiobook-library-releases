#!/usr/bin/env python3
"""Inspect local, already playable audio without printing paths/tags/account data.

python3 scripts/audio_quality_diagnostic.py book.m4b [reference.m4b]
Requires ffprobe/ffmpeg. No encrypted inputs, keys, account access or network URLs.
Payload equality proves remux preservation, not perceptual playback equivalence.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess


def run(tool, args):
    try:
        result = subprocess.run([tool, '-v', 'error', '-protocol_whitelist', 'file,pipe', *args],
                                capture_output=True, text=True, check=True)
    except (OSError, subprocess.CalledProcessError):
        # Native diagnostics can contain filenames, metadata or signed URLs.
        raise ValueError(f'{tool} could not inspect playable local audio') from None
    return result.stdout


def parse_streamhash(output):
    lines = output.strip().splitlines()
    if lines[:3] == ['#format: stream checksums', '#version: 2', '#hash: SHA256']:
        rows = [line for line in lines if not line.startswith('#')]
        match = re.fullmatch(r'0,\s*[0-9]+,\s*([0-9a-fA-F]{64})', rows[0]) if len(rows) == 1 else None
    else:
        match = re.fullmatch(r'0,a,SHA256=([0-9a-fA-F]{64})', output.strip())
    if match is None:
        raise ValueError('Audio payload hash unavailable')
    return match.group(1).lower()


def inspect(path):
    local = Path(path)
    if not local.is_file():
        raise ValueError('Input must be an existing local audio file')
    local = str(local.resolve())
    probe = json.loads(run('ffprobe', ['-select_streams', 'a:0', '-show_entries',
        'stream=codec_name,profile,sample_rate,channels,channel_layout,bit_rate,duration',
        '-of', 'json', local]))
    streams = probe.get('streams', [])
    if not streams:
        raise ValueError('Input has no audio stream')
    # Stream-copy hashing compares compressed packet payload, ignoring MP4 metadata/timestamps.
    digest = parse_streamhash(run('ffmpeg', ['-i', local, '-map', '0:a:0', '-c:a', 'copy',
        '-f', 'streamhash', '-hash', 'sha256', '-']))
    return {**streams[0], 'compressed_audio_sha256': digest}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('audio')
    parser.add_argument('reference', nargs='?')
    args = parser.parse_args()
    try:
        audio = inspect(args.audio)
        report = {'audio': audio}
        if args.reference:
            reference = inspect(args.reference)
            report.update(reference=reference, same_compressed_audio=(
                audio['compressed_audio_sha256'] == reference['compressed_audio_sha256']))
        print(json.dumps(report, indent=2))
    except (ValueError, json.JSONDecodeError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
