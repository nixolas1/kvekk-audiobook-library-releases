# Audiobookshelf Android branch verification — 29 October 2026

This records the initial implementation on `feat/audiobookshelf`, implementation commit `7932f012cbbd564fdc8a385ca608c1369de03be6`. It is a local feature-branch check, not a release or live-provider certification. [Scope and remaining acceptance gates](../future-plans/audiobookshelf.md) and [native iOS catch-up](ios-parity-backlog.md#ios-abs-20261029--optional-audiobookshelf-source) remain separate.

## Artifact and device safety

The behavioral fixture APK SHA-256 is `74d6bed6bfe05e7f71a6e6bc5947b195df6d936c4e0cb587c232007322529aef`; instrumentation APK SHA-256 is `71a1f2e8f9afa4c02f285d06d17c87e5dac7c267c7485128e8b4a0915faff494`. Both use isolated packages `app.mybooks.redesignqa` / `app.mybooks.redesignqa.test`, with debug certificate SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. QA ran on `MyAudiobooks_API36`, API 36 arm64, `emulator-5554`, normal font scale 1.0.

The real `app.mybooks` package was inspected read-only; its certificate is `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407`. It was not installed over, cleared or uninstalled. No physical phone was used. Only synthetic credentials/endpoints were entered, and no live Audiobookshelf write occurred.

## Executed checks

The temporary QA init script uses `androidComponents.finalizeDsl` to set isolated application/test IDs; APK package/certificate inspection precedes every installation. An initial script evaluated too early and produced the ordinary package; that APK was rejected before installation. The final fixture invocation was:

```sh
ANDROID_HOME=~/Library/Android/sdk ./gradlew \
  --init-script /private/tmp/mybooks-abs/qa.init.gradle \
  :app:testDebugUnitTest --tests '*Audiobookshelf*' \
  --tests '*HttpDownloaderTest*' --tests '*HttpSet*' \
  :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5554 forward tcp:39451 tcp:39451
adb -s emulator-5554 shell am instrument -w \
  -e class app.mybooks.AudiobookshelfIntegrationTest \
  app.mybooks.redesignqa.test/androidx.test.runner.AndroidJUnitRunner
```

- **38 focused JVM tests passed:** client/protocol 7, output-clock boundaries 2, generic HTTP downloader 15, HTTP set engine 10 and coordinator 4. Cancellation coverage caught a concurrent response-close regression; the corrected implementation cancels the underlying call while retaining the original generic transport behavior.
- **9 Android fixture tests passed** in 18.686 seconds: authenticated empty connection/disconnect retaining unrelated local books; duplicate import retaining recording identity, local tracks and progress; authenticated Media3 streaming through stable ABS references; AudioService output-readiness gating before positive listened time enters the durable outbox; divergent remote/local progress preserved as a conflict across repository recreation and explicit phone resolution when server progress returns 404; uncertain write response retained without a blind second PATCH; disconnected listening and A→B→A identity/outbox isolation; accepted upload receipt preventing a duplicate POST while retaining original file bytes; scoped HTTP_SET download attaching to the same book/progress and local Media3 playback after the fixture server stops.
- Download evidence exercises scoped resolution, actual downloader/set engine, repository attachment and offline Media3 playback. It does **not** cover the DownloadCoordinator scheduler or SAF folder publication/grants.
- Repository recreation proves durable on-disk state recovery; it is not a full process-kill, reboot or upgraded-install test. Media3 fixture playback and the separate AudioService readiness gate establish their stated emulator boundaries, not physical speaker/Bluetooth behavior.

## Rendered critique and corrections

Normal-text light-theme inspection covered fresh empty Library, source entry, connection form, populated synthetic server with a long title, and real software-keyboard entry. The coordinator independently inspected the corrected populated screenshot: one toolbar heading, wrapped title, visible add/play/download actions, no clipping.

Three concrete corrections were adopted and rechecked: remove the repeated inner heading to recover useful height; constrain the lazy form above the IME so API key and Connect can scroll into reach; request a password keyboard with autocorrection disabled for password/API-key fields. The last defect was observed using a synthetic key displayed in Gboard suggestions; final rendered typing shows the password keyboard without those suggestions. No real secret was typed. Password-keyboard and later lint-only UI corrections are compiled/rendered follow-ups to the behavioral artifact above; the passed suites were not repeated for those cosmetic/reactive changes.

The final app artifact after password-keyboard and reactive upload-state corrections has SHA-256 `2d1e17a752199f3774f501234e039621c3a5e42478513502ee39a3a894360f5d`. `:app:assembleDebug :app:lintDebug` passed (0 errors, 150 warnings). Password-keyboard compile/render used intermediate artifact `05928a252cd4389100b21454f15976b13a313783377083f50bacae1b8eef10b8`; the final follow-up changed only lifecycle-aware observation in the upload action, compiled and linted without repeating the passed suites. The coordinator also inspected and accepted the final password-keyboard/Connect screenshot. Task-only QA packages, TCP forwarding and synthetic UI server were removed; only this session's emulator Argent services were stopped. A final read-only package check found real `app.mybooks` still installed, with font scale 1.0 unchanged. The real app had been paused at baseline and was never interacted with. Scratch logs, QA override and screenshots are under `/private/tmp/mybooks-abs/`; screenshots are local evidence, not repository fixtures. Useful captures: `setup-initial.png`, `setup-keyboard-initial.png`, `populated-corrected.png`, `populated-final.png`, `setup-secret-keyboard-final.png`.

## Initial fixture-batch limitations

These limits describe the initial fixture batch. The authorized live follow-up below supersedes only its explicitly verified live boundaries. Production requires HTTPS; narrowly permitted debug fixture HTTP does not establish arbitrary LAN HTTP release support. At this initial fixture-only stage, live account login/library browsing, real-server audio/download/upload, two-client progress behavior and server-side ingestion had not been exercised. Authenticated artwork, confirmed upload-to-existing-book linking, server transcoding/codec fallback and durable offline server chapter caching remain pending. Observe-before-write plus confirmation is not an atomic server conditional write; another client can race it. Broader restart/partial-download/permission/migration/theme acceptance rows remain open in the plan. Native iOS was not changed or verified; no shared-core contract changed. No version bump, signing/release build, tag, push or deployment occurred.

## Authorized live synthetic round-trip follow-up

The user subsequently authorized writes to the selected Audiobookshelf server. This follow-up used its real **v2.35.0** API through the isolated Android app repository/client; it supersedes the earlier statement that no live operations were exercised, within the boundaries below. The private server address, account identifiers and API key are not recorded here. A task-only loopback proxy exposed the existing server to the emulator gateway while preserving the app's unchanged production HTTPS policy. The proxy did not inject credentials or forward DELETE requests. Credentials entered QA private storage through stdin, were never printed, and were removed with the QA app. The original external key file was preserved.

The initial live run passed in 22.639 seconds on the earlier app artifact `2d1e17a752199f3774f501234e039621c3a5e42478513502ee39a3a894360f5d`. Its session accounting was subsequently identified as incomplete: no stable install device identity, sync-time rather than event-time attribution, and inferred rather than observed media start. That run establishes its audio/transfer/conflict observations, not correct session statistics. The implementation was repaired before the final run.

The final stats-fixed source snapshot is implementation-fix commit `2ae16aa8bb8c7974fa60bb7611fba54c777e089b`, with focused changes in `AudioService.kt`, `AudiobookshelfClient.kt`, `AudiobookshelfRepository.kt`, `AudiobookshelfStore.kt` and their tests. App APK SHA-256: `2a41d587a17d48f3974ba255ee0037e805e8eb782495dfb29add11ae99735ec6`; test APK: `b484c090d82b4c4eb90e459c7b94d9cd55da95da7dd8f70b923b243b508517f4`. Package IDs, certificate, emulator and normal text scale were the same isolated values recorded above.

- **Final isolated app/test assembly and lint passed** (0 errors, 150 warnings).
- **42 focused JVM tests passed** with the earlier ABS/downloader/HTTP_SET command. Added checks cover captured output intervals, stable device/session fields and upload filename collision rejection.
- **10 deterministic instrumentation tests passed** in 22.711 seconds: the existing nine acceptance cases plus `AudiobookshelfStatsPersistenceTest`, which checks offline timestamps, observed start across speed/seek changes, stable install identity after repository recreation and delayed older events. Those offline/speed boundaries are fixture evidence, not separate live offline-session replays.
- **One final live `AudiobookshelfLiveTest` passed** in 25.992 seconds. It explicitly requires `-e liveAbs yes` and an untracked runtime configuration; ordinary instrumentation runs skip it.

The real server's existing selected book library was empty at baseline. The app generated two original, uniquely named 12-second PCM WAV tracks, uploaded them using the repository's ordinary multipart path, and waited for scanning rather than trusting HTTP acceptance. The server produced one uniquely titled recording with **two ordered tracks, two chapters and 24 seconds**. Import attached that identity to a local book. Actual AudioService output readiness produced positive listening time in the durable outbox, and the app synchronized it to the real server.

The live check read the server's own session through the authenticated app client and compared its `startedAt`, `updatedAt`, `startTime`, `timeListening` and stable `deviceInfo.deviceId` with the captured pending output interval; all matched. It then applied a server position at idle resume, created a competing remote change while local progress was dirty, verified a surfaced conflict without replacing the local position, explicitly chose the phone, and reread the confirmed server position. These are actual server writes to the synthetic recording, not a separate physical second client.

The scoped resolver and HTTP_SET engine downloaded both real server files. Per-track SHA-256 matched the original generated bytes. Attaching them retained the same local book ID and position. After disconnect, local Media3 playback advanced from the downloaded tracks. This retains the earlier coordinator scheduling/SAF publication limitation: the live test exercises the repository, client, transfer engine and local playback directly.

Both runs cleaned their own recording using an exact item-ID, exact unique-title, selected-library and absent-from-baseline guard before invoking server hard-delete. Only sessions positively associated with that synthetic item were deleted. Across both runs, **two synthetic recordings and two task listening sessions were removed**, and the final library inventory returned to **zero**, matching baseline. Two test-associated device metadata record IDs were identified privately; **those two metadata records were not removed**, because the version-tested router offers no supported device inventory/delete endpoint. No preexisting device record was touched and no raw database cleanup was attempted.

The task-only proxy, temporary secret copy, forwarding and QA packages were removed; scoped emulator Argent cleanup was requested. The real app remained installed and untouched, with font scale 1.0. Scratch evidence is under `/private/tmp/mybooks-abs-live/`; private inventories remain outside Git.

API-key authentication, scanned synthetic audio, direct streaming, scoped download/offline playback and the stated progress/conflict/session comparisons are now live-verified on this server/version. Username/password JWT login/refresh remains fixture-only. Arbitrary user recordings/codecs, physical Bluetooth/output, a genuinely separate client, upload linking/artwork/transcoding, full process-kill/reboot behavior and SAF scheduling/grants remain unverified or pending as stated in the plan. Production still requires HTTPS. No release, tag, push or deployment occurred.


## 30 October interface and authenticated artwork refinement

Source for this refinement: `1d5b28b864165c6765f098d61df3b53a5c6db35a`, following the cross-book upload-state lifetime correction. This is a separate refinement of PR #1, not a new claim that the historical 42 JVM / 10 instrumentation / 1 live suites were rerun.

The source screen now groups Connection, Listening progress and Browse books. A centered pending label sits beside a visible Sync progress button; quiet conflict panels show precise whole-book positions and symmetric Use phone / Use server actions, with the active-playback guard retained. A counted full-width Import all books action precedes rows and explains that audio downloads are separate. Compact rows include scoped artwork and labeled actions. In book details, Send to Audiobookshelf follows Play/Download, remains full-width and keeps its book-keyed composition/coroutine lifetime. Upload confirmation uses shorter consequence copy, scrollable content and full-row destination radio targets; accepted/uncertain receipt safety remains unchanged.

The initial normal-text light/dark review found three concrete issues and adopted one correction batch: the sync icon alone obscured the action → visible Sync progress label; Keep phone was asymmetric → Use phone alongside Use server; upload confirmation repeated recovery detail → two short consequence messages plus the non-linking footer, retaining retry guidance in uncertain receipts/errors. The existing parchment/walnut palette, serif section headings and Material controls were preserved. The mechanical layout scan returned `[]`; it does not establish rendered quality by itself.

Artwork uses token-free scoped Coil references and private bearer requests to the approved reverse-proxy prefix. The decoder accepts bounded PNG/JPEG/WebP, validates image bounds and commits cache files atomically. Endpoint/connection/account/library/item namespace and generation-aware cache/fetch guards prevent cross-account reuse, including after an image request or metadata import was already in flight. Imported-book cover paths point to app-private files for offline/disconnected display. Invalid/unauthorized/network-failed artwork keeps the existing cover fallback; no credential-bearing URL enters a book or portable backup.

The initial refinement build passed **13 focused client/cache JVM tests**, an aggregate of 11 client tests and 2 cache tests. Four of these are newly added artwork checks: authenticated prefix/no-token-query requests; missing/invalid artwork rejection; endpoint/account/library cache separation with local reuse; and stale/invalid/network fetches not committing artwork. This is not 13 additional independent cover-only tests and is not a rerun of the historical full feature suites. The final correction build repeated that focused aggregate and passed; the artifact and rendered recheck are recorded below.

The refinement uses only synthetic emulator fixtures. It does not establish real-phone behavior, live-server artwork, physical Bluetooth, upload linking, artwork refresh/expiry, process-kill/reboot recovery or portable artwork backup. No version bump or release is authorized by this work.


The designated QA owner ran the integrated frozen code with:

```sh
ANDROID_HOME=~/Library/Android/sdk ./gradlew \
  --init-script /private/tmp/mybooks-abs-design/capture.init.gradle \
  :app:testDebugUnitTest --tests '*AudiobookshelfClientTest' \
  --tests '*AudiobookshelfCoverCacheTest' \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

**Final result:** 13 focused JVM tests, app assembly and instrumentation assembly passed. Lint was not rerun for this refinement; the earlier zero-error lint result retains its historical source/artifact attribution. Final app APK SHA-256: `d8d21f8e6a30c07779e43bc9852e8f6538974d8c11031cdee2ade50f5bd11b2c`; instrumentation APK: `459906484510cabe86a3673092398f4c68af82de60db26eb76eedd0bddb2830e`.

Normal-text emulator inspection on 30 October covered username/password and API-key setup, prominent import controls, long-title/action wrapping, light/dark browse artwork, conflicts, upload placement and full-row selection, imported artwork in Library/details, retained artwork after disconnect and a denied-cover placeholder while neighboring rows remained usable. Synthetic artwork requests actually carried the bearer header and only width/format query parameters. No live credentials or live media were used. The coordinator and independent reviewer accepted the initial layout/artwork evidence and the three adopted corrections; the final light/dark conflict and shortened upload dialog rechecks passed. No further design iteration was requested.

Captures `01`–`14` identify the initial refinement artifact `8ae56a5f4a5f2ae9fc1e11e8fa5fb5a836c42c1347bf685258f8ee78cab52ae0`. Final captures `15`–`18` identify the corrected `d8d21f8e…` artifact above; current PR screenshots prefer those final conflict/dialog captures. Per-image PNG/artifact hashes and state descriptions are retained in `/private/tmp/mybooks-abs-design/manifest.json`; the capture-only helper and synthetic fixture remain outside Git. A screenshot proves the stated rendered state, not new playback or live-account behavior.

Cleanup removed only the isolated QA app/test, stopped the identity-checked synthetic fixture and closed its port, and stopped this session's scoped Argent services. The real `app.mybooks` installation and its data were untouched. No physical Android phone was available in the device inventory and no user-entered real-phone JWT login occurred. That requested phone-login check remains pending user/device availability; emulator evidence does not substitute for it.


## Phone-reported URL keyboard and connection-action correction

Source: `4e215c931448a7846897c0101b934ba24e2db894`. A user report on the physical phone showed unwanted spaces after hostname dots and a connection action hidden while the keyboard was open. The private report image was used only to diagnose the issue and is excluded from the PR gallery and repository.

The URL field now requests a URI keyboard with autocorrection and capitalization disabled, preserves pasted text, and rejects embedded whitespace with a direct recovery message rather than silently deleting it. Explicit Next focus moves to username/password or the API-key field; password/API-key Done uses the same guarded connection action. Credentials remain unsaved Compose state with password keyboard/masking. The full-width Connect footer sits outside the weighted scrolling fields. The focused screen consumes the Scaffold padding already applied by its parent before applying the remaining IME inset once, preventing double reservation of the navigation/system area.

The designated QA owner assembled the isolated UI-only correction successfully. App APK SHA-256: `41d0064d8e15a8a59faaca5bbeb6cff620e91e0e035779ae340fa7df5b94593d`. No JVM suite or lint rerun is attributed to this small UI correction; earlier results retain their own source/artifact identities. Actual synthetic emulator keyboard checks passed: URL characters remained exact, Next focused the intended credential fields, masked password and API-key modes both kept Connect visible, Done invoked the connection handler, and a whitespace-containing URL produced the explicit validation message. The coordinator inspected the synthetic password-keyboard pixels and confirmed the complete Connect action was visible. Captures `19`, `20`, `22` and `24` in `/private/tmp/mybooks-abs-design/screenshots/` are synthetic and approved for the refreshed PR gallery; private phone screenshots are not publishable evidence.

The same `41d0064d…` isolated QA artifact was then updated in place on the connected physical Pixel using `install -r` and launched successfully. Actual URI keyboard typing retained the exact HTTPS URL without inserted spaces. With username/password still empty, the designated QA owner and coordinator confirmed the entire Connect action above the real keyboard and the Next affordance. The safe empty-credential capture remains private at `/private/tmp/mybooks-abs-design/phone/url-ime-fixed-empty.png` and is not included in the PR gallery. This establishes physical keyboard/layout behavior and installation/launch, not authentication. The phone was paused for handoff; user-entered username/password JWT sign-in remains pending.

The UI-only command was `ANDROID_HOME=~/Library/Android/sdk ./gradlew --init-script /private/tmp/mybooks-abs-design/capture.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest` and passed in 7 seconds. Expected DNS failure on the synthetic example endpoint demonstrated that Done reached the connection handler; it was not a live-login result.


### User-entered physical HTTPS sign-in follow-up

The user then entered their own username and password on the **Pixel 10 Pro (SDK 37)** running the same `41d0064d…` isolated QA artifact. The connection succeeded over HTTPS. Bounded post-login inspection verified the authenticated connection, selected **MyAudiobooks** book library, library dropdown/selection, actual empty-library browse state (“No books on this server yet”), Refresh retaining the connected empty state, and zero pending local changes. This establishes real physical username/password login and empty-library browsing, not merely a stored credential or an injected callback.

The server was empty, so this check did not exercise real artwork, audio, playback, downloads, uploads or synchronization writes. JWT rotation/refresh was not exercised. Account screenshots remain private and are excluded from PR attachments; only the synthetic keyboard/error captures named above are published. The QA app was left installed and signed in for the user. The real `app.mybooks` installation remained unchanged at code 64 / `2026.10.29`, with its user data preserved.


## Retained audiobook physical download/upload/download round trip

Source `850f44cc5b8b803fb53a754a15a57f96ce964bb0` also fixes the generic Download dialog URL/magnet keyboard by requesting URI input, disabling autocorrection/capitalization and making Done dismiss the keyboard without starting a transfer. Pasted values, multiline display and the explicit Download action are unchanged. The designated QA owner assembled this UI-only patch successfully in 6 seconds; APK SHA-256: `6db9587d4c1ee28f9be748e2b175cc33613920cbfedd984d5a7aac5511cf9c32`. No JVM/lint rerun is attributed to this patch. The isolated QA APK was updated in place and exact native URI typing was verified on the physical phone.

The user authorized a real physical-phone journey using the public LibriVox audiobook **Peter Rabbit**. The app downloaded its public audio link through the actual HTTP coordinator and SAF destination, uploaded the local audio once using Send to Audiobookshelf, waited for server scanning, and streamed the resulting recording through authenticated requests. Actual AudioTrack head advancement established output readiness; a play callback alone was not used as proof.

Public story/reader metadata and an official collection jacket were applied with server API assistance, separately from the app's upload flow. These were not app metadata-editing or cover-upload features. Ordinary app Refresh fetched the jacket. Audiobookshelf Download then used the actual coordinator and SAF publication path, attached a managed local content-URI file to the same imported book and preserved its progress. Downloaded audio matched the original bytes.

After restarting the QA process, playback used the local content-URI file and reached actual output readiness again. Local and server positions were within two seconds with zero pending changes. Connectivity stayed enabled and the account stayed signed in; this establishes restarted local-file playback and the stated progress comparison, not airplane-mode/network-loss or revoked-account behavior.

The Download UI reported an unknown-size label; that display limitation is not claimed fixed. The public test book and its local copies were retained by request rather than removed as synthetic cleanup. The real app and unrelated user data were untouched. Private endpoints, account/device/library/item identifiers, phone photographs and private media paths are omitted from this record and PR attachments.

## Compact Installed Sources cards

Source `c3329bcad64b2f6bd8b3e3d690a83e3ab087f43e`, with integrated compile and bounded emulator rendering/navigation verification completed below. The shared `ui/SourcesScreen.kt` replaces the separate hardcoded Audiobookshelf card and the larger generic card body. All installed sources use the same icon/name/type/description/status-action structure, with compact descriptions, no repeated per-card Installed label, a small Installed header and AudiobookDB sorted last. Known source IDs were checked against the bundled marketplace and `AudiobookDbSource.ID`.

Audiobookshelf's different appearance was a presentation exception, not a necessary server capability: its card had been placed before the source loop, lacked the normal icon/border/status structure and used a static action. The new card observes the real Audiobookshelf repository connection with lifecycle-aware collection, using Manage for connected and Connect otherwise. SourceRegistry's account snapshot remains responsible for the existing Audible/HTML-plugin account actions; registry membership alone is not treated as an authenticated server connection.

Type labels come from the same bundled marketplace kinds; native adapters use Personal server, Owned audiobooks or Metadata only. Unknown community entries retain a generic Source kind, their own shortened/truncated description and no invented authentication status. Known provider icons are distinct Material symbols rather than invented logos. The compact status row retains sign-in/sign-out and removal; Audible library sync/reconnect, library selection and public-shelf import remain available. Source names and multiword kind labels wrap independently without sharing the same width.

The bounded Impeccable layout scan returned `[]` and whitespace checks passed. The scan is source/mechanical evidence; the designated QA owner separately verified normal-text light/dark rendering and the actual connected/disconnected action flow below. The physical phone's unrelated personal playback was preserved; no phone navigation or pause was performed for this card pass.


The designated QA owner assembled the isolated app and instrumentation APK in **7 seconds**, with no JVM or lint rerun attributed to this UI-only pass. App APK SHA-256: `40ba391e7ac0272b5a5849fce4428fe22c0e2d79b5be93be1d012fa766057c3d`. Normal-text light/dark captures checked compact header/type wrapping, distinctive provider icons, short descriptions, aligned status/actions, the Installed heading and AudiobookDB at the bottom. Actual emulator navigation verified **Manage → connected Audiobookshelf → Disconnect → Sources showing Not connected / Connect → connection form**. Other provider controls were retained in source and visually reviewed where present; paid-provider authentication or downloads were not rerun.

All card captures use synthetic emulator account/library data, with manifest/artifact/PNG hashes under `/private/tmp/mybooks-sources-cards/manifest.json`. The source-card pass did not update or navigate the physical phone, pause its unrelated personal playback or alter the real app's data. The current Sources gallery uses connected light/dark, bottom metadata and disconnected Connect captures; no private phone photos are included.

The coordinator accepted the light and dark bottom-list captures, and the independent reviewer inspected the full before/after/navigation batch and passed it without further product corrections. A theme-switch status-bar contrast artifact in one unused light capture was excluded; the selected light card captures are `02` and `08`.


## Native source capability extraction

Source: `d223178df36003d4f61dd5dc1c6b85ac8c0b71e7`. This refactor addresses review findings in shared application files; it does not add manifest capabilities or certify a new external provider. The [canonical native extension guide](../architecture/source-plugins.md#native-source-extensions) owns contributor instructions and supported boundaries.

Resolved findings:

- Shared save/download/finished actions, management navigation, book actions, artwork registration and Sources presentation no longer require Audiobookshelf-specific branches. `NativeSourceIntegration` and optional `NativeSourceUi` are paired at application composition; native catalogs enter `SourceRegistry` by injection rather than an Application cast. A catalog/download-only adapter may omit dedicated UI.
- `HttpFileInput` and generic HTTP-set/downloader code no longer carry an `AudiobookshelfClient` field. An ephemeral `ScopedHttpTransport` provides adapter-owned validation, credentials/redirects and request cancellation while normal downloads retain their original transport. No credentials enter durable references/checkpoints.
- The shared player/service dispatches optional preparation, chapters and captured `NativePlaybackEvent` values through the registry. `ConfirmedOutputClock` retains actual-output/monotonic-time meaning under a generic name. `NativeDataSourceFactory` routes only registered opaque schemes and preserves normal content/file/HTTP fallback.
- Scoped media opens capture the account/client generation across suspending metadata and response-header operations. Two actual delayed-request barriers verify that an account switch rejects the stale open instead of issuing media requests with replacement-account credentials.

The registry rejects duplicate/invalid IDs, mismatched native catalog IDs, duplicate/reserved core schemes and malformed native locators. Registration snapshots isolate mutable scheme maps. Missing native download capability fails closed; unregistered ordinary locators are left unchanged for their existing resolver. Lifecycle startup isolates a provider failure while cancellation still propagates. Optional capabilities and UI do not imply a generic source account, upload workflow or executable plugin ABI.

The designated QA owner ran the frozen source through **55 focused JVM tests with zero failures** and isolated app/instrumentation assembly, which passed in **9 seconds**. Exact suites: `NativeSourceIntegrationTest` 7, `ScopedHttpTransportTest` 2, `AudiobookshelfClientTest` 11, `AudiobookshelfCoverCacheTest` 2, `ConfirmedOutputClockTest` 4, generic HTTP downloader 15, HTTP-set engine 10 and coordinator 4. App APK SHA-256: `2554cde66396a807e5fbaf247494808308527997012de2b604be0565d5b96441`; instrumentation APK: `b61d5771360978d5545b919fa88778fd2b005e09c7d892c6b13d8ffb085af961`. These are the current refactor results, not an assertion that the earlier live physical/server journey was rerun. Lint was not rerun for this extraction.

**15 emulator instrumentation tests passed in 41.11 seconds:** 11 Audiobookshelf acceptance cases (including the two new delayed account-switch barriers), 1 statistics persistence test, 1 fake-native UI test and 2 native data-source tests. Invocation:

```sh
adb -s emulator-5554 shell am instrument -w \
  -e class app.mybooks.AudiobookshelfIntegrationTest,app.mybooks.AudiobookshelfStatsPersistenceTest,app.mybooks.ui.NativeSourceUiTest,app.mybooks.playback.NativeDataSourceFactoryTest \
  app.mybooks.redesignqa.test/androidx.test.runner.AndroidJUnitRunner
```

The second synthetic native adapter actually resolves and attaches a different locator, imports through its optional catalog capability, prepares position/chapters and forwards a constructed playback-event payload unchanged through the same registry lookup. The fake event test proves dispatch/field preservation; the separate Audiobookshelf service fixture supplies actual output-readiness evidence. Core tests also prove unregistered fallback, validation and lifecycle isolation. The fake UI fixture exercises a second provider's card/state/management route. Native data-source instrumentation actually opens/reads/closes its custom scheme and normal content fallback; a failed native open closes its source without silently falling through. These are concrete dispatch/I/O fixtures, not proof of another real service's authentication, playback output or server semantics.

The metadata barrier delays the expanded item response, switches accounts and confirms that the media open fails before a media request. The headers barrier delays the media response, switches accounts and confirms rejection; any issued media request still uses only the original synthetic account, never the replacement account. Existing readiness/statistics and ordinary transfer fixtures passed alongside these cases.

Known boundaries remain: Audible's existing licensing/protected pipeline, Libby-specific library selection, existing plugin account/capability handling and legacy presentation fallbacks are not all migrated into a universal provider framework. Native registrations are trusted compiled app code; provider policy still owns authentication, cache scope, upload receipts/ingest/linking and progress conflicts. The extraction changes neither serialized reference formats nor manifest schema. It does not establish every optional capability combination, process-kill/reboot case, real second provider or new licensing engine. No current live phone/server run occurred; earlier physical evidence retains its original artifact and scope. The exact-artifact visual spot-check is recorded below.


The designated QA owner and coordinator then inspected the exact `2554cde6…` artifact on the emulator: connected Sources/Manage reached the actual Audiobookshelf management screen, server details retained authenticated artwork and Download to phone, and portable local details retained Send to Audiobookshelf. These were synthetic normal-text captures, not private phone/account photos. The four rendered states and PNG hashes are in `/private/tmp/mybooks-native-integration/manifest.json`; current PR replacements use the Sources/server-action/local-action captures rather than duplicating the gallery. The independent review approved the extraction and the coordinator found no rendered regression in these scoped surfaces. No new physical-phone/server replay or full listener/release gate is claimed.


## Seven review findings and repository PR template

The review-fix batch addresses all seven PR findings without changing the generic native contracts:

- Media without a provider inode now uses the same SHA-256 URL fallback in its mapping revision and ephemeral file-set identity. Raw private/signed URLs are not persisted as identities. Existing inode-backed revisions remain unchanged. Rotating URLs conservatively invalidate staging; legacy unverifiable no-inode mappings may require explicit re-import rather than silently inheriting different audio.
- Progress recording requires the current connection and account, including the same connection while disconnected. Events for another account's local book are dropped from the remote outbox; local library playback/progress remains independent. Generation checks also cover a suspended local lookup.
- Artwork captures one scoped client before cache work and checks that generation/account again before metadata and image requests. It does not reacquire the replacement account's client after suspension.
- Malformed provider state and device identity are preserved under unique private quarantine names before any fresh write. The provider recovers without clearing local library/audio/history or unrelated secrets. If preservation fails, provider updates stay disabled. Recovery notices remain available after restart; a malformed device identity is preserved before a new durable identity is generated.
- Development HTTP consent resets whenever its endpoint field changes. The URL remains subject to the existing private-host/debug network policy; this is not release cleartext support.
- Upload receipts are scoped to connection/account/library/book in both UI and writes. Other destination libraries remain selectable, duplicate/uncertain destinations remain blocked, and earlier destinations' receipts are retained. Transient destination selection/dialog/coroutine state resets on account change. Source-management receipt keys include that same namespace so two library receipts cannot collide.
- The phase table is explicitly original design history rather than claiming its now-implemented files do not exist.

The approved 33-line `.github/pull_request_template.md` and short CONTRIBUTING link provide objective, approach/reasoning, actual verification, risks/limits, optional screenshots and five unchecked review prompts. Conditional items may be removed or marked N/A with a reason; the template does not enforce CI, require a full suite/release or prefill passing claims.

The designated QA owner passed **20 focused JVM tests**: client 11, cover cache 2, media identity 3 and confirmed output clock 4. Isolated app/test assembly passed in 10 seconds. App APK SHA-256: `fffb17297fd6e81ef7023b2355627f392a9a1bf971faec6b4cbf2d330ea9d459`; final instrumentation APK: `67518553dd6a2f9b34f0d60403da3220f478a8c20908fdee1f1873de9942d165`.

**17 device cases were covered**, comprising 16 initial passes in the 46.152-second run and the corrected artwork case passing separately in 3.674 seconds. The initial failure was a test predicate matching the synthetic item name `cover-item` as though it were the `/cover` route; the corrected check matches the route segment and retains the original-account-only authorization assertion. It was not a production failure or a full 17-case rerun. Coverage includes endpoint consent, per-destination receipt selection/account reset, malformed-state/device recovery, cross-account progress rejection and delayed artwork metadata, alongside the existing Audiobookshelf/statistics cases. Tests used the isolated emulator and synthetic fixtures only; no new physical phone or live server verification is claimed. An additional focused source-management receipt-row recheck covers the final namespace key correction before release allocation.


The final per-library receipt-key check passed separately in **5.675 seconds**, with app/test assembly in **6 seconds**. Its expanded fixture uploads to two libraries, retains both receipts, rejects a repeat upload to the first, and actually renders both source-management rows without a duplicate-key failure. App APK SHA-256: `e234498943c493b69072e8fe83fa5f1b919b37950f6a81956467f5f3d2f9a49c`; instrumentation APK: `95739e0c6b597cf92df82abef3111e98996d59e238c74d4a4df9c115899fd1ef`. The earlier 20-JVM and 17-case coverage remains attributed to its preceding source snapshots; this was a bounded additional device rerun, not the entire suite again.

After those focused checks, the single authorized release candidate was allocated **2026.10.30.1 / code 66**, above the freshly fetched branch/tag maximum code 65 / `v2026.10.30`. Version metadata changes only at this boundary; the signed release gate must validate the resulting committed candidate separately. No signed artifact, tag, publication or CI completion is established by the focused checks above.
