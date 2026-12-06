#!/usr/bin/env python3
"""Builds a synthetic AAXC fixture from original generated audio (no Audible content).

Usage: create-audible-fixture.py FFMPEG_BINARY [OUT_DIR]
Requires pycryptodome (pip install pycryptodome). Deterministic apart from the AAC encoder build.

AAXC = MP4 with major brand 'aaxc' whose audio samples are AES-128-CBC encrypted per packet,
full 16-byte blocks only (tail bytes clear), restarting from the same IV for every packet.
"""
import json, os, struct, subprocess, sys, tempfile
from Crypto.Cipher import AES

KEY = bytes.fromhex("00112233445566778899aabbccddeeff")
IV = bytes.fromhex("0f0e0d0c0b0a09080706050403020100")
WRONG_KEY = bytes.fromhex("ffeeddccbbaa99887766554433221100")
CONTAINERS = {b"moov", b"trak", b"mdia", b"minf", b"stbl"}


def boxes(buf, start, end):
    pos = start
    while pos + 8 <= end:
        size, typ = struct.unpack(">I4s", buf[pos:pos + 8])
        hdr = 8
        if size == 1:
            size = struct.unpack(">Q", buf[pos + 8:pos + 16])[0]
            hdr = 16
        elif size == 0:
            size = end - pos
        yield typ, pos, hdr, size
        pos += size


def audio_sample_ranges(buf):
    """Return (offset, size) of every sample of the first 'soun' track."""
    found = []

    def walk(start, end, tbl):
        for typ, pos, hdr, size in boxes(buf, start, end):
            body = pos + hdr
            if typ in CONTAINERS:
                walk(body, pos + size, tbl if typ != b"trak" else {})
            elif typ == b"hdlr":
                tbl["soun"] = buf[body + 8:body + 12] == b"soun"
            elif typ == b"stsz":
                fixed, n = struct.unpack(">II", buf[body + 4:body + 12])
                tbl["sizes"] = [fixed] * n if fixed else list(struct.unpack(f">{n}I", buf[body + 12:body + 12 + 4 * n]))
            elif typ in (b"stco", b"co64"):
                n = struct.unpack(">I", buf[body + 4:body + 8])[0]
                fmt, w = (">%dI", 4) if typ == b"stco" else (">%dQ", 8)
                tbl["chunks"] = list(struct.unpack(fmt % n, buf[body + 8:body + 8 + w * n]))
            elif typ == b"stsc":
                n = struct.unpack(">I", buf[body + 4:body + 8])[0]
                tbl["stsc"] = [struct.unpack(">3I", buf[body + 8 + 12 * i:body + 20 + 12 * i]) for i in range(n)]
        if tbl.get("soun") and "sizes" in tbl and "chunks" in tbl and "stsc" in tbl and not found:
            idx = 0
            for ci, off in enumerate(tbl["chunks"]):
                per = [s for s in tbl["stsc"] if s[0] <= ci + 1][-1][1]
                for _ in range(per):
                    found.append((off, tbl["sizes"][idx]))
                    off += tbl["sizes"][idx]
                    idx += 1

    walk(0, len(buf), {})
    return found


def encrypt(src, dst):
    buf = bytearray(open(src, "rb").read())
    ranges = audio_sample_ranges(buf)
    assert ranges, "no audio samples found"
    for off, size in ranges:
        full = size & ~15
        if full:
            buf[off:off + full] = AES.new(KEY, AES.MODE_CBC, IV).encrypt(bytes(buf[off:off + full]))
    assert buf[4:8] == b"ftyp"
    buf[8:12] = b"aaxc"
    open(dst, "wb").write(buf)
    return len(ranges)


def main():
    ffmpeg = sys.argv[1]
    out_dir = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "..", "app/src/androidTest/assets/audible-fixture")
    os.makedirs(out_dir, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        meta = os.path.join(tmp, "meta.txt")
        open(meta, "w").write(
            ";FFMETADATA1\ntitle=Synthetic Fixture\nartist=MyBooks Tests\nalbum=Synthetic Fixture\n"
            "[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=3000\ntitle=Chapter 1\n"
            "[CHAPTER]\nTIMEBASE=1/1000\nSTART=3000\nEND=6000\ntitle=Chapter 2\n")
        plain = os.path.join(tmp, "plain.m4a")
        # Original audio: two sine tones with a tremolo, 6 s, stereo-free mono AAC-LC.
        subprocess.run([ffmpeg, "-v", "error", "-y",
                        "-f", "lavfi", "-i", "sine=frequency=330:duration=3:sample_rate=44100",
                        "-f", "lavfi", "-i", "sine=frequency=495:duration=3:sample_rate=44100",
                        "-i", meta, "-filter_complex", "[0][1]concat=n=2:v=0:a=1,tremolo=f=4:d=0.4[a]",
                        "-map", "[a]", "-map_metadata", "2", "-map_chapters", "2",
                        "-c:a", "aac", "-b:a", "64k", "-ac", "1", plain], check=True)
        n = encrypt(plain, os.path.join(out_dir, "fixture.aaxc"))
    json.dump({"key": KEY.hex(), "iv": IV.hex(), "wrongKey": WRONG_KEY.hex(), "packets": n,
               "note": "Synthetic key/IV for generated audio; not an Audible credential."},
              open(os.path.join(out_dir, "fixture.json"), "w"), indent=2)
    print(f"wrote fixture with {n} encrypted packets to {out_dir}")


if __name__ == "__main__":
    main()
