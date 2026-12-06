# Android Auto browsing and chapter playback

Android source: `255bc367`, landed from PR #64. This adds the car facade, cover delivery, chapter-relative clock, chapter queue, configured skip controls and Continue listening progress. No iOS or shared-core code changed.

## Physical projection

The isolated `app.mybooks.redesignqa` debug app ran on a Pixel 10 Pro, Android SDK 37, through the official Android Auto Desktop Head Unit 2.0 for macOS arm64. USB accessory mode completed a genuine Android Auto TLS handshake. Gearhead bound the app's exported car service. The real `no.nixo.kvekk` installation and its data were retained.

The actual Now Playing screen showed the book cover, Chapter 3, 3% of the book, a chapter-relative 9:28 / 11:58 clock, previous/next chapter controls, rewind 20 seconds and forward 30 seconds. Playback was paused at handoff. The public website's [car screenshot](../../website/public/screenshots/android-auto.webp) is this genuine player capture, without map or location details.

The browse screen changed from a generic book icon to the same saved cover shown in Now Playing. Android Auto retains its own “Queue” button label. The app now supplies chapters through that native control; the final chapter-list screen was not captured. No claim of a complete final multi-file or natural-boundary playback test is made.

## Checks and limits

- The final Continue listening debug APK SHA-256 was `f4d7cfed512439e04f98438ec4705946b5693647211690c4f7c539eb6c683390`. Its isolated package and Android Debug signer were verified before `adb install -r`.
- `DrivingCatalogTest`: 8 focused JVM tests passed, including whole-book progress and unknown-duration handling. Focused chapter-clock, chapter-label and artwork tests also passed during implementation.
- `SessionControllerCommandsTest`: the unchanged command membership assertions passed on a disposable Android emulator. They require Android's real `SparseBooleanArray`, rather than local JVM default-return stubs.
- The final Continue row was compiled and installed. The first hot-update capture retained the host's cached author-only row. The user subsequently approved the result; no final percentage-row screenshot is included here.
- Temporary diagnostic controller overlays tested legacy browse/selection and search before genuine phone projection was available. They did not relax the production Gearhead trust check and were not published.
- Verification preserved the listener's newer progress instead of restoring an earlier snapshot. No books, accounts or folder grants were cleared. Public signed-artifact and website checks belong to the deployment pipeline's separate release receipt.

Verbose local evidence remains under `/private/tmp/kvekk-driving-qa/`. Release procedures remain in [public distribution](public-distribution.md#saved-deployment-pipeline).

## Release lint follow-up

The signed release gate identified missing Media3 opt-in annotations and the platform voice-search intent route. The release fix registers `MEDIA_PLAY_FROM_SEARCH` on the phone activity, consumes cold/new requests without replaying them on recreation, and routes a matching local book through the existing phone playback connection. Two focused `VoiceSearchBookTest` cases passed for local-only selection and blank-query resumption. A live assistant utterance was not tested. The Gearhead-only car-service trust boundary is unchanged.
