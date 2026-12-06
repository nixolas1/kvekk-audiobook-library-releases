# Synthetic playback fixtures

`tone.mp3` and `tone.m4b` contain the same original, deterministic three-second
440 Hz mono sine wave at 44,100 Hz. They contain no third-party recordings.
The M4B is an MPEG-4 container with AAC audio; it has no embedded chapters.
Tests consume these checked-in files and need no encoder installed.

Generation on macOS:

```sh
python3 - <<'PY'
import math, struct, wave
with wave.open('/tmp/tone.wav', 'wb') as f:
    f.setparams((1, 2, 44100, 0, 'NONE', 'not compressed'))
    f.writeframes(b''.join(
        struct.pack('<h', round(3276 * math.sin(2 * math.pi * 440 * i / 44100)))
        for i in range(44100 * 3)))
PY
lame --silent -b 64 /tmp/tone.wav tone.mp3
afconvert /tmp/tone.wav tone.m4b -f m4af -d aac -b 64000
```

Generated with LAME 3.100 and macOS `afconvert`. These fixtures establish only
the tested codec/container combinations, not arbitrary MP3/M4B compatibility,
chapter support, long-book seeking, or physical audible output.

`chapters.m4b` adds a disabled original QuickTime text track referenced by the
audio track's `chap` reference. Its two titles are Opening (0–1.5 seconds) and
Finale (1.5–3 seconds). Reproduce with `python3 add_chapters.py`; the source
script links Apple's chapter-list specification. The dedicated chapter test
must verify native AVAsset extraction rather than a custom fixture parser.
