# Output equalizer verification — v0.11.2

Tested on 21 October 2026. Source is the commit tagged `v0.11.2`, versionCode 26. Application/test sources were built before the documentation/commit step. Current behavior and backup boundaries live in [library care](library-care.md).

## Change and design

The existing Equalizer sheet gains an optional, initially off **Remember equalizer per output** switch and a current-output label. Each identified output remembers its EQ enabled state and five bands, seeded initially from global defaults. Turning the switch off restores global EQ; pitch/balance stay global. Unknown output disables EQ editing rather than writing to the wrong profile. Shared outputs are explicitly identified.

Actual Media3 AudioTrack routing drives profile selection, including background playback. Track replacement and service teardown invalidate old callbacks and remove listeners. Bluetooth identity keys hash an available address rather than persisting transient Android port IDs. API 31+ identification is gated on optional BLUETOOTH_CONNECT permission; no scanning is performed. Android may retain anonymized audio-port metadata after a permission grant, so the UI advises reconnection if identification is still unavailable. Android 8, unidentified Bluetooth, wired ports and same-name USB accessories use shared profiles. Device keys/profiles are excluded from portable backups; global sound defaults are exported instead.

## Verified

- All 685 JVM tests passed. Fourteen new tests cover profiles across two outputs and persistence/reconnect, legacy global defaults, disabled mode, global pitch/balance, reset/restore scope, unknown-route writes, corrupt profile data and Bluetooth/shared identity handling (including anonymized addresses).
- All eight targeted Android tests passed in `OutputEqualizerTest`, `SoundControlsUiTest`, `SoundControlsDeviceTest` and `SoundPlaybackIntegrationTest`.
- The new UI test denies and then grants the actual Android Nearby devices dialog, checks unknown-output safeguards and verifies global pitch remains editable.
- The real Media3 fixture advances playback, reports the emulator's actual built-in speaker through the new AudioTrack provider hook, edits that profile, reconstructs settings from SharedPreferences, restores global EQ when toggled off, and resumes playback with its saved profile.
- Existing tests verify sound/pitch/speed/sleep composition, rapid pitch changes without stalled playback, PCM processing and rejection of compressed passthrough. Two existing sleep assertions were corrected to start a timer, matching the previously implemented rule that Sleep mode only changes sound while its timer is active. No production sleep behavior was changed.
- Visual inspection covered the active profile in walnut theme and the default-off option opened from Now playing in light theme.
- All 24 Python release-tool tests passed. `scripts/build_release.py` passed JVM tests and release lint and verified both signed APK variants, package/version, architectures and the established signing certificate.
- QA used only `app.mybooks.redesignqa` and its test package on API 36 arm64 `MyAudiobooks_API36` / `emulator-5554`. Both QA packages were removed and scoped Argent services stopped afterward. The real `app.mybooks` installation remains installed and was not modified.

Task-local evidence: `/tmp/myaudiobooks-device-eq/` contains build/release logs, `device-tests-final.log`, `device-equalizer-walnut.png`, Python results, the Sonnet test brief/report and upstream API source references. Temporary evidence may be removed later.

Local signed SHA-256:

```text
a1ba6f0f4b564c40c6fbebde7d0fd34a1a5b90e41a549b2bebfc0456695a258a  MyAudiobooks-v0.11.2.apk
62afa0c8ae1fd0cb94288c16126562bdf550efe5f803f40b378eacbb2c57d8a7  MyAudiobooks-v0.11.2-arm64-v8a.apk
```

CI APKs may differ byte-for-byte; verify their published checksums and established certificate. [Release](https://github.com/nixolas1/myaudiobooks/releases/tag/v0.11.2).

## Limits

Physical Bluetooth hardware switching and vendor-specific route/identity behavior were not tested. The emulator verifies actual speaker routing and permission interaction; distinct Bluetooth devices are covered by deterministic identity/profile tests. Shared fallback and the reconnect instruction remain necessary when Android cannot expose an individual device. No physical phone upgrade or paid-provider download claim is made by this run.
