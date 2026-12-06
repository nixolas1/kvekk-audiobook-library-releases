# Multi-download local completion — 0.4.11 (17)

A later user screenshot progressed from Queued to Checking downloaded pieces, so a permanent hang was not established. Review nevertheless found concrete queue paths that could delay local completion or unnecessarily route a full payload through network work.

Full queued payloads now enter the offline finalization path. Disk-only completion is driven before unrelated network restrictions or waiting admission claims, does not wait for metadata-only activity, and wakes the next candidate after success or error. Obsolete unowned priority is cleared. Existing manual/cancel/incomplete exclusions remain.

The integrated app compiled and 46 selected cases produced 45 passes, one established simulator protection-capability skip, zero failures. Two discriminating regressions cover a full recovery queued behind another metadata/waiting claim and two complete local candidates under blocked-network policy; both require zero payload download calls and attached audio.

Actual task-only app validation used two original-tone full legacy payloads with nil proof and no peer/tracker running. Launch alone verified and attached both exact saved records by 7s. Managed WAV hashes matched originals: A 264,644 bytes/3s and B 352,844 bytes/4s. Both Library Play controls appeared. The fresh namespace preserved original QA/user data. Startup normalization means this image proves actual serial local completion, while tests establish the specific live wakeup/policy paths.

[Checks](verification-assets/2026-10-25/local-queue/checks.json), [state transitions](verification-assets/2026-10-25/local-queue/states.json), [attached audio hashes](verification-assets/2026-10-25/local-queue/attached.json), [both Play controls](verification-assets/2026-10-25/local-queue/both-play.png).

No physical installation, speaker output, uninterrupted phone background execution or reproduced permanent user hang is claimed. No simulator audio-engine or hosted-audit retry was performed. Prior releases remain immutable.

Artifact: exact source `32d1fd0c93a52fdba0cd6a13ddf7a7c5b8c8eac9`, signed optimized Release IPA 12,545,463 bytes, SHA-256 `aa988333a38e675dfb9522469b1bdb02c844b441ec10aaa6951cdd682747b921`. Strict signature, registered-device profile, icon, monolithic executable and final ZIP version/background modes were verified. [Artifact receipt](verification-assets/2026-10-25/local-queue/artifact.json).
