# Original native codec validation fixtures

Original deterministic three-second 440 Hz mono tone from the existing Playback fixture recipe. No third-party recording. `opus.opus` is Ogg Opus; `vorbis.ogg` is the deliberately unsupported Ogg Vorbis negative case. The designated build owner generated these using the checked-in recipe and pinned host encoder documented in PROVENANCE.json. Private accounts, URLs and keys are absent.

The isolated iOS26 AVAudioFile probe decoded Opus completely (144000 frames,48000 Hz,mono,3 seconds); Vorbis returned CoreAudio1685348671. These short fixtures do not establish long-book seeking, chapters or physical output. Tests need no installed encoder. Regeneration: `python3 generate_fixtures.py --ffmpeg /path/to/ffmpeg --output /tmp/NativeCodecProbe`; copy only these two original outputs with their provenance after verification.
