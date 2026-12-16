# App screenshot provenance

## Current Android gallery: 6 December 2026

The 16 displayed Android gallery images and thumbnails come from one complete successful `WebsiteGalleryCaptureTest#captureGallery` run on a fresh task-owned Pixel 6 API 36 emulator (`emulator-5556`, AVD `Kvekk_Libby_Dec06_QA`), at normal text size (`fontScale=1.0`). The run passed `OK (1 test)`. These are full-window native Compose captures in a fixture shell; comparison images render actual `DiscoverDetail`. There is no reconstructed UI, compositing or retouching.

### Capture identity

- Native source and fixture commit: `18cff156b836d6303f0412a7909ae383fec9f026`.
- Production source commit with the same app bytes: `1dd7c5308c38d6e4bc3f954840cf169217f916d5`.
- Isolated app APK SHA256: `080286636afa015b17b4ae9aad3510afb0bafde1df09022bc89301801072b00f`.
- Test APK SHA256: `3f9d2466478a05092ac017eee07b10945034102da4a6c46e44bec61851bfedbe`.
- Fixture file SHA256: `b8a0b0543ea53d3e67a1e42758705cefb0c472523e3a0046b0ea51a50ac770e9`.
- Isolated package: `app.mybooks.libbydesignqa`; no real application data was used.
- Fixture: `app/src/androidTest/java/app/mybooks/ui/WebsiteGalleryCaptureTest.kt`, with `website-fixtures/books.json` and `recommendations.json` sample assets.
- Machine-local receipt: `/tmp/kvekk-libby-dec06-verify/gallery-immutable-manifest.json`; original frames: `gallery-immutable-captures/` alongside it. Durable original hashes are recorded below.

### Staged data and scope

Real science fiction and fantasy titles and artwork populate a synthetic sample library. Library membership, connections, recording facts (including narrators and duration), availability, ownership, listening activity, progress, release dates and reminders are staged. Art may come from print editions and does not establish audiobook-edition artwork. No live account, borrowing, hold, transfer, notification delivery or playback is established by these captures. The website repeats the sample-data disclosure above the gallery and in the enlarged-image dialog.

- Library, lists and shelves show current native controls with twelve sample books and Classics/Philosophy lists.
- For you and Explore rank a stubbed sample catalog; no live recommendation service is exercised.
- Illustrative release dates are Floralinda on 10 December 2026, Alecto the Ninth on 18 December 2026, and Ghostbloods 1 on 7 January 2027. These are not publication announcements.
- Players show staged four-hour progress at 1.15× speed, using native light and dark themes.
- Source comparison shows one Libby recording with Oslo Public Library and Queer Liberation Library rows, both offering Place hold. The surrounding actual detail screen retains title, contributors, recording facts and Add to library. Connection and availability are synthetic. More recording options shows Downpour ownership unverified with Sign in / check and Open edition on Downpour; Kobo is outside the captured viewport.
- Sources uses the current native source registry. Visible cards include Audible, AudiobookBay, Soulseek and Audiobookshelf. Its staged two-card Libby connection is below the viewport and is not described as visible in the gallery caption.
- Profile shows last-seven-days totals. Listening history shows the daily graph, finished books, days to finish and per-book period activity, replacing the older dated-session view.

### Image manifest

All full frames are 1080×2400; thumbnails are 540×1200. Both are encoded directly from the original PNG using WebP quality 88, method 6; only thumbnails are resized. Every original hash matches the successful run receipt. Additional contextual top/dark Libby frames and the fixture-only book-details frame from that run are outside the public gallery.

| Public image stem | Original PNG SHA256 |
|---|---|
| `library` | `ac2d146f83f5d68f48060397d2b92670867e9c92103c0af6b875f42432c63563` |
| `library-lists` | `d2e6c525aeaf9297f5021e7d5cc233e6559a62b86fb60035475ca7bbc09103d5` |
| `library-shelves` | `e576f6b5ec0bfec9fd620bdd61b01f4080b8eb4bd0bb66e98ecec55d522077d7` |
| `for-you` | `8a33496f60e55d10e74ba02305df09e0c620dff5ea337a5be7987fe9f620e4eb` |
| `explore` | `d4a8cf60c16ed82c0022e1f7c26ea433bb4f15f2ebb38b35647d34dcba245829` |
| `new-releases` | `ee65f1b6be7dbff6b01418e826a841c4aeb58106a01b66baeb3e5e7d371ab4d4` |
| `following` | `2c26460a9033cd841a2351bd0177b2b36e79503383d994fcfe4b1107c52c6e8c` |
| `series` | `09690fc90f1de32a187856ab2a1d9298f4043cbc40bf864c05ed39ba9df8b821` |
| `player` | `c9481072dcc826878844e87c384bf254bfc5211acfc7aeee4da675ad24e1e662` |
| `source-comparison` | `782b689efda7397254e41e86e66855e232f0c7a674108b9fe914786a41c422f5` |
| `source-comparison-more` | `298048f6c1d2c09ec3a6f711af238dafc9b0822347197244bc62a929d1218e74` |
| `search` | `3c9a2edfb8802c668a898fed1f8e0caf01fe0f5b3b675d37f9299e0ce0a92428` |
| `sources` | `c10fbad4a40f2ec8f1148cc9b87c9fbfeee5639a23e1ce02b6f0a805dee1f7ec` |
| `profile` | `866755a47da5779294ab726a8cb013766f81c9305cd316d397bd901df0df5015` |
| `listening-history` | `4cce31b4fa97e7bf5f1386c8287d9c15ad188fe81def44ac8bbfe0ac876b6477` |
| `player-dark` | `ad1d985f4ddb06770ccd31694928ed70dea3b425e8af6c4f0e567391980ef543` |

## iPhone gallery: 16 December 2026

The ten `ios-*` images are full-window simulator captures of Kvekk iOS 0.7.0 (27) taken during the parity QA runs on 16 December 2026 (iOS 26.5 simulator, 1206×2622 at 3×). Only captures attached by passing tests are used: `DesignBooksTests.testLibraryLight` and `testLibraryDark` (eight views of the fifteen-book design fixture with real science fiction and fantasy titles and staged progress), `FiveFeatureJourneyTests.testSoundControls` (the Sound sheet) and `FrogAvatarJourneyTests.testPreviewUndoShuffleSaveRelaunchCancelAndReset` (Profile). The app source is `ios/main` at `a8f7a525`; it is the same QA build that passed the 1,137 native tests. There is no reconstructed UI, compositing or retouching.

Full frames are scaled to 1080×2348 and thumbnails to 540×1174, then encoded with WebP quality 88, method 6. A platform toggle above the gallery switches between the Android and iPhone sets; iPhone and iPad visitors start on the iPhone set. The sample-data disclosure applies to both sets.

| Public image stem | Source capture | Original PNG SHA256 |
|---|---|---|
| `ios-library` | `design-library-list-light.png` | `0ba54148bdb09effa3fd44f703d271e5fad6fbe010cf4713ada79725a26f020f` |
| `ios-library-lists` | `design-library-lists-light.png` | `dbf68272e57bad1f94b9478e0631bfdf3a305a946f68f7f1df52384d7633e4de` |
| `ios-library-shelves` | `design-library-bookshelf-light.png` | `e5d3f7aca33ed138a88728720c54920d92d26e3b1b83a6a1d148fdca913c2be7` |
| `ios-library-named` | `design-library-named-light.png` | `080bffe16025bbb062ade77a2f9e7dc41197363623788bd54d52a05a7479d051` |
| `ios-series` | `design-library-series-light.png` | `4fdb432248d53f74af61ecd0f06dac1421cc2e2afc28c331d536e1dbcc080c04` |
| `ios-equalizer` | `fixture-sound-expanded-bands.png` | `f0062ca42d1e6d86fa58344caa56e6e565befe6c9741df0772afed16e3562b05` |
| `ios-profile-frog` | `frog-pond-light.png` | `656d64bdf09ddeaefee73f8b5d83c1aae34944c4ba1cb5778def24167b7bf0a9` |
| `ios-library-dark` | `design-library-list-dark.png` | `f60e871315e84b1c20476e81ac1d25696610896eb1673b50f41f79427f87a5be` |
| `ios-library-shelves-dark` | `design-library-bookshelf-dark.png` | `bf6326d74bcc0e8efcb88e9f2fc654288ee073b45d980dafaf7fa9b71f176600` |
| `ios-series-dark` | `design-library-series-dark.png` | `15c590d28d9bafdad27a4114bac636201016cdc1809ef153b209ed5b925fff32` |

## Earlier galleries

The December capture run replaced the November gallery. Their artifact details and hashes remain in this file's Git history. Existing screenshot assets outside the current gallery remain retained and do not describe this gallery.
