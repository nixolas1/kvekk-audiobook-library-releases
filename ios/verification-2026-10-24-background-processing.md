# Continued background processing correction — 0.4.9 (15)

The packaged app now declares both `audio` and `processing`, retaining its bundle-prefixed continued-task wildcard. This corrects a configuration omission; the unavailable phone prevented attributing its reported failure to a particular scheduler code.

On iOS 27, submission uses the SDK completion-handler API on a utility queue. Delayed failures retain only a numeric error code and cannot affect replaced or admitted tasks. A rejected pending claim becomes a truthful background-unavailable checkpoint with existing guarded foreground recovery. iOS 26 retains its supported synchronous path. Normal foreground handoff reuses an already admitted claim rather than marking ongoing work failed.

The native ABI now reports actual wanted bytes including partial blocks to system progress, separately from verified selected pieces in the app. Actual rebuilt-library loopback evidence received 16,384 wanted bytes of 1,310,720 while verified bytes remained zero. No full piece or fake percentage was required. Native job staging, known checkpoints, and validated payload files use protection until first user authentication; unrelated files are not recursively retagged.

Validation: native XCFramework rebuilt, integrated app compiled, and 71 selected test cases yielded 70 passes and one simulator-capability skip. The independent Foundation probe cannot read file-protection attributes on this simulator; the physical assertion remains strict. Existing-file byte preservation passed. The final 39-case affected run had zero failures. Callback/checkpoint races include delayed failure, obsolete generation, cancellation, and late admission during foreground return.

[Checks](verification-assets/2026-10-24/background-processing/checks.json), [actual partial-block sample](verification-assets/2026-10-24/background-processing/partial-block-progress.json), [SDK submission contract](verification-assets/2026-10-24/background-processing/sdk-submit-contract.txt), and [phone availability](verification-assets/2026-10-24/background-processing/phone-availability.json).

Limits: no physical scheduler admission, uninterrupted phone lock-time execution, VoiceOver speech, hardware audio, or installation is claimed. The system may deny or expire continued processing; explicit pause/cancellation remains effective. Prior releases remain immutable.

Artifact: exact source `a937578ae9988bc22540cc66d9db8c8118e0a9b0`, signed optimized Release IPA 12,487,554 bytes, SHA-256 `6cb2d1dd63508999d08583169182e2db88141b53e90652ee1fab5099684b8c56`. Strict signature, registered-device profile, icon, monolithic executable and final ZIP Info.plist (`audio`, `processing`, permitted wildcard) were verified. [Artifact receipt](verification-assets/2026-10-24/background-processing/artifact.json).
