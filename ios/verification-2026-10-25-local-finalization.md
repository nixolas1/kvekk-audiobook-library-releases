# Automatic local completion — 0.4.10 (16)

The reported transfer was paused with all selected bytes present, before audio had been validated and saved to Library. Metadata recording size was not evidence that the book was playable.

Eligible interrupted/background-ended full downloads now automatically finish on launch or foreground return. New native completion records durable verified-payload proof before local validation. Legacy full counters require a fresh native piece-hash check: the verifier disables peer transports, listeners, discovery, trackers and web seeds, clears resume have-bits, and does not fetch replacement bytes. Only validated audio attached to the exact saved record enables Play. Manual/cancelled/incomplete work is not automatically restarted; failed verification does not retry in a loop.

Book Details shows exact-record transfer state and labels metadata size “Recording Size.” It exposes Play for actual managed audio. A failed save retains its failure message and Retry Saving/See Progress controls rather than appearing complete. The corrected corrupt-state screenshot was recaptured after the copy-only incremental compile.

Validation: native XCFramework and app rebuilt. 65 selected cases: 64 passes, one simulator file-protection capability skip, zero failures. The actual isolated legacy fixture had nil proof and full counters; launch alone produced paused→checking→verified proof→saving→ready in 5.7s. No Finish action or peers were used. Its saved WAV is 352,844 bytes, exact original SHA-256 `3ebb3ca9d13506ffc7770c9134bebd21245df8d95f335c18b1b1de180aa7b57a`, with 352,800 decoded PCM bytes / 4s. Book Details then exposed Play and Files.

A one-byte-corrupt clone instead became failed in 3.2s, attached no tracks and exposed no Play. Relaunch preserved its failed generation/error without another automatic attempt. These are constructed task-only legacy states using original generated audio and real torrent metadata, not a player presentation fixture or the user’s files.

[Checks](verification-assets/2026-10-25/local-finalization/checks.json), [valid state transitions](verification-assets/2026-10-25/local-finalization/states.json), [corrupt transitions](verification-assets/2026-10-25/local-finalization/states-corrupt.json), [attached audio](verification-assets/2026-10-25/local-finalization/attached-audio.json), [corrupt relaunch](verification-assets/2026-10-25/local-finalization/corrupt-relaunch.json), [actual Play screenshot](verification-assets/2026-10-25/local-finalization/automatic-ready-detail.png), [failed verification screenshot](verification-assets/2026-10-25/local-finalization/corrupt-detail.png).

Limits: phone tunnel/DDI remained unavailable. No physical installation, speaker output, VoiceOver speech or uninterrupted background guarantee is claimed. The actual simulator playback engine was not retried because its known RemoteIO RPC failure is unrelated to verified file attachment.

Artifact: exact source `62f4c04e21daa36b068a7e5a98d330698a0b6388`, signed optimized Release IPA 12,545,167 bytes, SHA-256 `b6d40724311255bbb2fabf6be5374d0d3421c3d99fc0b153efae5ba65acbf9ab`. Strict signature, registered-device profile, icon, monolithic executable and final ZIP Info.plist (`audio`, `processing`, permitted wildcard) verified. [Artifact receipt](verification-assets/2026-10-25/local-finalization/artifact.json).
