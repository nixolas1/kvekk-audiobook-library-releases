# Android application identity — 2026-11-01

Candidate: `2026.11.01.5`/code76, source/tag `287091a` / `v2026.11.01.5`. User explicitly requested a new Android identity and waived compatibility with the former package. iOS is unchanged.

The application ID is `no.nixo.kvekk`; Kotlin namespace remains `app.mybooks`. The merged release manifest resolves Application, Activity and playback/transfer services to their existing fully qualified classes. AndroidX startup authority and generated receiver permission use the new ID; backup remains disabled. No custom FileProvider is present. Runtime launch intents and package inspection use context.packageName, while Media3 uses class-based ComponentName. Existing `myaudiobooks://install` add-on links and internal media command identifiers are protocols, not installed package IDs, and remain unchanged.

This is a separate installation. No automatic library/account/settings/folder-grant migration is implemented or claimed. Never clear or uninstall the former real installation as part of verification.

The public manifest requires the new package and exact canonical Kvekk universal URL. New publication contains two Kvekk APKs only; former aliases, old-package metadata and legacy repository handling were removed. Published historic assets remain immutable.

Evidence scratch: `/tmp/kvekk-identity-76/`. Focused updater tests:11 passed. Python tooling:63 tests, zero failures,2 skipped. Full signed release gate and disposable rendered checks are recorded below after completion.

Signed release gate: passed in1m57s;1,027 JVM tests, zero failures/errors,2 skipped; release lint and both APK signatures/architectures passed. Exact APK metadata confirms `no.nixo.kvekk`, code76, version2026.11.01.5. Certificate remains the established SHA-256 in release-signing.sha256.

Disposable `Pixel_6_API_34_B` rediscovered as emulator-5554, both package IDs absent before install, font1.0. Fresh signed arm64 installation succeeded; welcome, Library, Profile and About rendered correctly with actual version76. Launcher and existing install deep link resolve to `no.nixo.kvekk/app.mybooks.MainActivity`; Media3 service query resolves the existing AudioService class. Startup provider authority uses the new package. No real installation was modified. This checks identity/component resolution, not a new full playback regression or automatic migration.

Public release `v2026.11.01.5` is hosted in the canonical public repository; its tag targets public commit `564cd77289e0de2004e3c6a1052185d1d9201e53`, not private source history. All four assets responded anonymously200 and GitHub asset SHA-256 digests matched local bytes; both APK Content-Disposition headers use the exact Kvekk filenames. Latest manifest GET exactly matches package `no.nixo.kvekk`, code76 and the primary Kvekk URL. The installed signed76 app's actual manual check completed with “No newer public version is available.” Future higher-version download selection is covered by focused policy tests; no browser installation or physical-phone test is claimed. Private CI was handed off after successful tag push and not monitored.

Universal SHA-256: `93524ae93ca4947ca9888b27455fbb68a6e21b30d8047085aa7c95de9d85d6cb`. Arm64 SHA-256: `a18815ae4817db24c3318483754c343e20fe29d30976b1409a393f1afb811286`. Hosted APK bytes were not downloaded again; server digests matched the locally verified files. Evidence includes `live-update-current-code76.png` and public metadata in the task scratch directory.
