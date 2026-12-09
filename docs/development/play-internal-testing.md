# Google Play internal-test handoff

Prepared from official Google guidance on 30 November 2026. This is a manual handoff, not evidence of a registered account, uploaded bundle, accepted policy or live test. [Public distribution](public-distribution.md) still owns the GitHub channel; [phone updates](phone-updates.md) owns signing and version safety.

## Account and app record

The account owner checks for an existing Play Console account and Kvekk app record first. If absent, the owner completes registration, agreement, registration payment and identity/device verification as required. Do not purchase, accept terms or create duplicate records automatically. Personal-account production testing requirements are separate from this internal-test handoff. See [Google's onboarding](https://support.google.com/googleplay/android-developer/answer/6112435?hl=en).

Use **Kvekk**, the existing Android application ID from Gradle, and the owner's chosen contact, language and pricing. Package names are permanent. Complete the declarations and dashboard requirements actually presented; local builds do not establish policy acceptance. See [create an app](https://support.google.com/googleplay/android-developer/answer/9859152?hl=en).

## Privacy and reviewer access

The intended Play privacy policy is [https://kvekk.no/play-privacy](https://kvekk.no/play-privacy), with the [privacy contact section](https://kvekk.no/play-privacy#contact). Verify the published release and both public destinations before entering them in Play Console. A local page or passing build does not establish that either URL is deployed or accepted by Google.

For review, a fresh install needs no Kvekk account. Open Explore, search LibriVox for a public-domain title such as *Pride and Prejudice*, choose its LibriVox recording, select an audio destination folder when prompted, download and play it from Library. A second account-free path is to import a reviewer-owned MP3 or M4B through Library's folder/file import and play it. Provider-account features are optional and do not gate these paths. Verify both journeys on the submitted build before giving these instructions to reviewers.

## Preserve APK-to-Play update compatibility

1. Record the established public APK's package and app-signing certificate SHA-256. Coordinate one increasing versionCode across Play and GitHub, including the tester's installed version. Preserve the existing library and grants.
2. In **Protected with Play → Play Store protection → Manage Play app signing**, choose the option to provide the existing Kvekk **app signing key**. Follow Console's current PEPK encryption/import instructions using the private signing store. Uploading only the public certificate is insufficient. Never put key material, passwords or the encrypted transfer archive in Git or logs.
3. Google currently defaults new apps to Google-generated signing keys. Check **Change key** before the first internal rollout; do not leave that default in place and assume existing APKs will update. Confirm the configured delivery certificate matches Kvekk's established certificate. If Console cannot import the existing key or shows a different delivery signer, stop before installing on a real library device.
4. Prefer a separate **upload key** for ongoing bundle uploads, registering its certificate in Console. This authenticates uploads; it does not replace the app signing key used on delivered APKs. Keep GitHub APK signing unchanged. See [Play App Signing](https://support.google.com/googleplay/android-developer/answer/9842756?hl=en).

The designated build owner runs `python3 scripts/prepare_play_internal.py` to prepare the local bundle without uploading or installing. Its ignored output is `dist/play-internal/`, containing the `*-play-internal.aab`, `SHA256SUMS`, `verification.json` and generated-APK/manifest/download-size evidence. Retain source commit, package/version, local certificate identity, hashes and actual checks from that receipt. This helper currently uses the established release signing configuration; a later separate-upload-key workflow must be configured deliberately.

The helper checks the public release certificate SHA-256 `0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407` and records it in the receipt. The candidate code107 is not evidence of Console availability. Local AAB/generated-APK certificate agreement does not prove Play's delivered APK signer. Check that separately after enrollment. Do not uninstall to bypass a mismatch or attempt an unplanned signing-key upgrade.

## Internal track and Android Auto

1. In **Test and release → Testing → Internal testing → Testers**, create/select an email list such as **Kvekk car internal** using testers' Play Store Google Accounts. Save the list and feedback contact. Google's internal track supports up to 100 testers; its documented Google Groups workflow belongs to closed testing. Copy Console's actual shareable opt-in link; do not invent or publish one. See [test-track setup](https://support.google.com/googleplay/android-developer/answer/9845334?hl=en).
2. In **Advanced settings → Form factors**, add **Android Auto**. Use the phone app's compatible AAB on the internal track. Do not select Android Automotive OS for phone projection. Internal testing has no car form-factor review, which does not establish production approval. Follow [Google's car distribution requirements](https://developer.android.com/training/cars/distribute).
3. Prepare the internal release using the verified AAB and notes below. Inspect Console validation, package, version and signing before the owner rolls it out. Resolve presented blockers; do not promise immediate availability or promote another track.
4. After the internal release is available, testers open the copied opt-in link with their allowlisted account, join, then install/update through its **Google Play** listing. The first link may take time to become available. Record the actual track and opt-in URL privately in the handoff receipt.

Use the internal **testing track** for this compatibility test. Internal app sharing re-signs artifacts with a test certificate, so it cannot prove compatibility with the established public APK. See [Google's internal-sharing certificate explanation](https://support.google.com/googleplay/android-developer/answer/9844679?hl=en).

## Ready-to-paste release notes

```text
Browse your downloaded audiobooks in Android Auto.
Continue listening with real cover art, chapter selection and saved progress.
Use chapter controls and your chosen rewind and forward intervals.
Set up downloads on your phone while parked.
```

## Parked physical-car acceptance

Use a compatible physical phone and car while parked. Keep a backup and retain the real installation.

1. Confirm the Play-installed update has the intended package/version and established delivery certificate, with books, progress, accounts and folder access retained. Record installer provenance; a direct APK or internal-sharing link is not this test.
2. Turn Android Auto **Developer settings → Unknown sources off** for the test and record its prior state. Connect phone projection, check **Customize launcher**, and open Kvekk from Android Auto. The car's built-in Automotive dashboard is a separate target. Google documents the trusted-installer boundary in [real-vehicle testing](https://developer.android.com/training/cars/testing).
3. Check populated and empty downloaded libraries, covers, Continue percentage, search, and saved resume position. Connecting/browsing must not start audio. Explicitly play and confirm audible output, pause, rewind/forward, chapter picker selection and chapter-relative progress.
4. Disconnect/reconnect and verify saved position and phone playback remain correct. Record phone/car/Android Auto versions, Play versionCode, screenshots and failures. Leave playback paused and restore any changed test settings.

Report each gate separately: local artifact checks, Console rollout, Play installation/update, and actual car behavior. None substitutes for the next.

## Libby playback boundary and feasibility

Play keeps catalog discovery, cards, borrowing, holds and loan management. It hands a verified library/title page to the official Libby app, with an external-browser fallback. This opens title details rather than selecting an exact card's loan or starting playback. Libby handles playback access, returns and expiry. Kvekk does not prepare, export or publish Libby loan audio in Play, including retries of older jobs. Identified Kvekk-managed loan exports remain on disk with their book records and progress, but Play does not replay them. Separately imported files remain available.

OverDrive documents `audiobook-overdrive` as OverDrive Listen, which [opens in the browser](https://developer.overdrive.com/resources/overdrive-information/content-formats). Its APIs [stopped returning MP3 formats in November 2024](https://developer.overdrive.com/blog/18-nov-2024-format-changes-now-live-in-the-overdrive-apis). [Libby's mobile app manages offline downloads](https://help.libbyapp.com/en-us/6022.htm), while libbyapp.com requires an internet connection. [API access and production circulation integration require OverDrive review](https://developer.overdrive.com/getting-started/application-process).

Kvekk's Thunder catalog requests, Sentry lending/session requests and web openbook/session-cookie handling do not establish access to Libby's app-managed offline files or an offline license for another player. No public third-party offline audiobook license or SDK was identified in the reviewed official documentation, and no official native file cipher was verified. Adding local AES encryption would not supply a content license or provider-managed expiry. Provider permission and store review remain separate requirements. This handoff does not claim OverDrive or Google Play approval.
