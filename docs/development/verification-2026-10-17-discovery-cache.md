# Discovery cache retention verification — 2026-10-17

Tested the working-tree cache-retention fix on base commit `dda645f24710fc9306bfeb119adf81dbf5f36684` (v0.8.0). This is not a published release. Behavior is described in [personal discovery](personal-discovery.md).

- 10 `PersonalDiscoveryTest` JVM tests passed.
- 27 emulator tests passed: `PersonalDiscoveryUiTest` and `DiscoveryPersistenceTest`, with no failures or skips. New gated-network cases cover Following → For you, removing/recreating the discovery composition with its retained state, preserving upcoming books during explicit refresh, replacing them when refresh completes, and showing the third target's cached book while both network slots remain blocked. The repository test also verifies stale bulk cache reads make no network calls and respect market scope.
- Existing fresh-install, series-order, feedback, light/dark, migration, offline and cancellation cases passed. The dark fixture screenshot includes upcoming audio above next-in-series.

Device: `emulator-5554`, Android API 36, arm64. Explicitly installed isolated `app.mybooks.discoveryqa` and its test APK after verifying package names and matching debug certificates. The real `app.mybooks` release, library and accounts were not replaced or cleared. No live-provider network or processing benchmark was needed for this cache regression.

| Tested artifact | SHA-256 |
|---|---|
| QA app APK | `62d88b077c42dc9a3fb418b6ee71d83a1104573af9545e9f377280ec2894f5e8` |
| QA test APK | `5990ec7a3911f00ac80acf07a44506b88aefef59f26a0f3f8fce435879a9d5bf` |

Build/test logs and the fixture screenshot are in `/tmp/myaudiobooks-discovery-cache`. Sonnet supplied the focused UI regression tests through the actual Claude CLI; the coordinator reviewed them and performed all builds and device checks.
