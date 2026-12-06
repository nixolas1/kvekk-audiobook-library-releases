# App screenshot provenance

## Current gallery: 6 December 2026

All 17 displayed gallery images and thumbnails come from one complete successful `WebsiteGalleryCaptureTest#captureGallery` run on a fresh task-owned Pixel 6 API 36 emulator (`emulator-5556`, AVD `Kvekk_Libby_Dec06_QA`), at normal text size (`fontScale=1.0`). The run passed `OK (1 test)`. These are full-window native Compose captures in a fixture shell; comparison images render actual `DiscoverDetail`. There is no reconstructed UI, compositing or retouching.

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
- Cover editor shows Project Hail Mary artwork with Keep/Remove/Refine edges controls. No cutout has been performed and Save is disabled; this image does not prove editing or alpha output.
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
| `cover-editor` | `df3d95fa8b2b8642a1a29568dbd4d5c6efc94b1a88e3b396b14d7887bee3dde6` |
| `source-comparison` | `782b689efda7397254e41e86e66855e232f0c7a674108b9fe914786a41c422f5` |
| `source-comparison-more` | `298048f6c1d2c09ec3a6f711af238dafc9b0822347197244bc62a929d1218e74` |
| `search` | `3c9a2edfb8802c668a898fed1f8e0caf01fe0f5b3b675d37f9299e0ce0a92428` |
| `sources` | `c10fbad4a40f2ec8f1148cc9b87c9fbfeee5639a23e1ce02b6f0a805dee1f7ec` |
| `profile` | `866755a47da5779294ab726a8cb013766f81c9305cd316d397bd901df0df5015` |
| `listening-history` | `4cce31b4fa97e7bf5f1386c8287d9c15ad188fe81def44ac8bbfe0ac876b6477` |
| `player-dark` | `ad1d985f4ddb06770ccd31694928ed70dea3b425e8af6c4f0e567391980ef543` |

## Earlier galleries

November captures, including separate lists and cover-editor additions, are superseded by this complete run. Their artifact details and hashes remain in this file's Git history. Existing screenshot assets outside the current 17-image gallery remain retained and do not describe this gallery.
