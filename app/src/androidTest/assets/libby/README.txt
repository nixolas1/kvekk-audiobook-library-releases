Synthetic audio fixtures generated locally for LibbyConversionPlaybackTest.
No provider audio or account data is included. Each MP3 contains two seconds
of a sine wave (part-1: 440 Hz; part-2: 660 Hz), mono 44.1 kHz at 96 kbps.

Generated from 16-bit PCM WAV using host LAME 3.100:
lame --quiet -b 96 /tmp/libby-fixture-1.wav part-1.mp3
lame --quiet -b 96 /tmp/libby-fixture-2.wav part-2.mp3

Alternatively regenerate with a working host FFmpeg (replace N/FREQUENCY with 1/440 or 2/660):
ffmpeg -hide_banner -loglevel error -y -f lavfi -i sine=frequency=FREQUENCY:duration=2 -c:a libmp3lame -b:a 96k part-N.mp3

Generation happens on the host; the Android FFmpeg bundle does not need
lavfi or the libmp3lame encoder to execute the test.
