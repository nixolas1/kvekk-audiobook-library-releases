# Native torrent background recovery — 2026-10-24

The new phone screenshot showed a paused transfer with received bytes but no verified pieces. It did not establish a crash or redownload: partial piece bytes can arrive before any complete piece verifies. The audit found a concrete lifecycle flaw: queued payloads requested continued-processing slots even though only one payload engine runs. Generic pause copy also concealed the reason.

Native torrents now use queued continued-processing admission, reserve payload admission for active work, and checkpoint safely while admission is pending. A late grant waits for the previous writer to stop and validates the same user intent before restarting. On returning foreground, a previously active transfer paused solely because background execution was unavailable recovers before waiting payloads. Waiting jobs stay queued without idle background claims. Explicit Pause/Cancel, removal, network restrictions and system expiration revoke recovery intent; cold launch never reconstructs it. HTTP scheduling remains unchanged.

Pause reasons persist separately from transfer state. Background progress distinguishes received payload from verified selected data and does not invent a percentage.

## Verification

The integrated Debug app and tests compiled; **62 affected tests passed**, including delayed admission/checkpoint ordering, foreground serial priority, five revocation cases, cold compatibility and unchanged HTTP behavior. No native C ABI changed.

The [actual runtime receipt](verification-assets/2026-10-24/background-recovery/verified-result.json) records two distinct generated-tone torrents in an isolated task namespace. One downloaded while the other remained queued without an idle admission status. During actual simulator lock, background scheduling returned error 1: active work checkpointed, while unstarted work remained queued. On the corrected tree, denied active work automatically resumed its preserved data on foreground return. A manually paused transfer at 196,608 verified bytes stayed paused with the identical count after lock/return; [actual normal-text frame](verification-assets/2026-10-24/background-recovery/manual-pause-retained.png).

The final near-completion two-job attempt completed A before the background observation, so it is excluded as actual priority-order proof. Exact priority and late-admission ordering are established by production-store tests with controlled scheduler/engine callbacks, not by claiming an OS grant. Early stale/offscreen automation actions were corrected and are not treated as app failures. The [queued-job frame](verification-assets/2026-10-24/background-recovery/queued-no-idle-admission.png) comes from the first integrated candidate; UI code was unchanged by the subsequent foreground-priority correction.

No copyrighted payload, real account, phone data, hardware playback or hosted accessibility audit was involved. The Simulator did not grant continued processing. These checks therefore do not promise uninterrupted physical background downloads or establish the phone’s precise scheduler-denial cause.

## Published delivery

Optimized signed Release 0.4.8 (14) uses exact source `8f7e51594d716d7fd478c56fc11f3d348709a40e`. The IPA is 12,481,342 bytes, SHA-256 `6cdebfcdee57f93058901b2536b6ec9e708a0a72177f6c8f9325352924d3b878`. Strict signature, registered-device development profile, bundle/build, compiled icon and monolithic Release executable were checked; [artifact receipt](verification-assets/2026-10-24/background-recovery/artifact-0.4.8-14.json).

The [immutable GitHub release](https://github.com/nixolas1/myaudiobooks/releases/tag/ios-v0.4.8-14) contains the matching IPA/checksum/receipt; [uploaded asset digests](verification-assets/2026-10-24/background-recovery/github-release.json) match local and anonymous transport verification. The [sanitized installer receipt](verification-assets/2026-10-24/background-recovery/anonymous-install-transport.json) records successful full IPA, manifest/page/icon and range delivery. Its link was supplied before main/branch push and release publication. No installer capability URL is committed. Actual phone installation awaits user confirmation.
