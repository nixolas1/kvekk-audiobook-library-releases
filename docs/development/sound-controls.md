# Sound controls — 0.6.0

Tap Equalizer in the player for five adjustable bands (Bass, Low mids, Voice, Presence, Treble), pitch and left/right balance. Band gains range from −12 to +12 dB; adjusting a band enables EQ. The EQ switch bypasses only the tone curve. Pitch and balance remain active. Reset returns everything to neutral.

Pitch ranges from −6 to +6 semitones independently of speed. Sleep mode is active only while a sleep timer runs; it multiplies its configured pitch by the normal pitch choice, and cancelling or finishing the timer (or turning sleep mode off) restores normal pitch and speed. Balance attenuates the opposite channel without boosting volume. Mono narration is expanded to stereo so balance works on it too. Settings persist across app/service restarts.

## Audio path

`SoundRenderersFactory` forces decoding through the PCM audio sink: hardware offload, compressed passthrough and float output are disabled. Media3 normalizes PCM before `SoundAudioProcessor`; EQ and balance run in the app, then the platform AudioTrack applies speed and pitch (`setEnableAudioTrackPlaybackParams(true)`). Media3's Sonic path is deliberately avoided: in Media3 1.8.0–1.11.1 its drain on each speed/pitch change could spin forever when pitch ≠ 1. That froze playback and pegged a CPU core when the pitch slider was dragged. See the comment on `SoundRenderersFactory`. This costs more processing than hardware offload and needs broader physical-phone battery testing.

`SoundDsp` uses per-channel double-precision RBJ biquads: 150 Hz low shelf, peaks at 500/1500/4000 Hz, and an 8000 Hz high shelf. Frequencies clamp below Nyquist for low-rate audio. Settings ramp over about 20 ms, with filter state reset on seek/format changes. A shared synchronization boundary prevents a settings update from being lost during an audio flush. Processing does not allocate per sample.

Flat audio is bit-exact; cuts keep unity overall level. Boosts reserve headroom based on the combined curve, so boosted frequencies become louder relative to the rest without simply increasing overall output level. Final samples are clamped to PCM16. Multichannel audio keeps EQ on every channel but does not apply left/right balance because its speaker layout is unknown; ordinary mono/stereo audiobooks are supported.

## Verification

Measured synthetic-tone tests cover bass/treble cuts, each mid band, boosts/headroom, flat identity, stereo isolation, mono balance, smooth changes and reset. Device tests exercise persisted controls through the actual slider UI, normal playback while settings change, speed/pitch/sleep composition and rejection of compressed passthrough. Account-device listening quality and physical headphone output remain user checks; test results establish processing and player integration, not a subjective sound-quality judgement.

At the sound-control checkpoint: 495 JVM tests passed; lint had zero errors and 57 warnings. Five sound-specific device tests passed on emulator-5556, in addition to the 16 chapter/conversion tests earlier in the change. The chapter playback suite also passed after introducing the DSP chain.
