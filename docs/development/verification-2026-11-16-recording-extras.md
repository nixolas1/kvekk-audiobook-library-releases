# Recording extras and Downloads verification — 2026-11-16

## Artifact and scope

Android QA only, following the [Libro.fm integration record](verification-2026-11-16-libro-source-order.md). The tested tree includes provider/shared extras `a2aaa84`, Libro menu icon `279352b`, foreground sample playback `c4a0b4b`, detail/menu UI `93048ab` acquisition spacing `13c8b60` and final metadata/menu correction `a6be582`, plus the equivalent common-map `getOrPut` correction. That correction preserves the first matching index while using the common Kotlin collection API.

APK: `app.mybooks.redesignqa`, version `2026.11.15` (93), SHA-256 `197a214efe96ee8c4278297c94e9d2db9fb43144fa0bc5c10ff25d4752e6af74`. The debug signing certificate matches the existing installation: SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. Explicit matching `adb -s emulator-5554 install -r` preserved the listener's real Libro.fm account, downloaded audiobook, progress and folder grants. No uninstall, data clear or instrumentation targeted this installation.

Device: existing `Kvekk_Listening_Releases_20261109_qa`, serial `emulator-5554`, API 36, normal font scale 1.0, light appearance. Other chats' emulators were untouched. No release, merge, deployment or version bump occurred.

## Automated checks

- 54 focused Android JVM cases passed across Libro source/account/acquisition/extras, Audible preview, exact recording extras, detail facts/presentation and preview URL/countdown behavior.
- 38 shared JVM cases passed. Android production and selected instrumentation sources compiled, and the QA APK assembled.
- One isolated comprehensive instrumentation case passed in 6.458 seconds using **separate package `app.mybooks.previewqa`**. A generated AAC tone decoded through actual ExoPlayer, while a real MediaController controlled a separate synthetic main book. Assertions covered advancing position and measured sample duration, Pause/Resume, loading cancellation, picker/owner replacement, background/detail cleanup, actual transient audio-focus loss, completion, main-player pause without automatic resume, and absence of sample identities in the persistent library/history. The synthetic book/file were removed by the test. This establishes player behavior without touching the listener's installation.

The external test init script selects only this fixture and its helpers; it does not claim the unrelated legacy instrumentation suite passed. Logs and APK copies are under `/tmp/kvekk-libro/extras`: `android-build.log`, `preview-device.log`, `user-qa-build.log`, `preview.init.gradle`, `isolated/` and `recording-extras-redesignqa.apk`.

## Actual app and provider checks

No injected provider/account fixtures were used for these checks. The normal app searched for **The Very Secret Society of Irregular Witches** by Sangu Mandanna and grouped Audible, Downpour and Libro.fm. This unowned catalog title exposes previews; the listener's fully downloaded book intentionally hides the competing sample control.

- Audible's actual public sample loaded and played: the Media3-derived remaining time advanced from 6:45 to 6:39. Selecting Libro.fm stopped the old sample and reset the control to idle. Libro.fm's actual sample then loaded and advanced from 6:47 to 6:35. These are decoded-media position/duration observations, rather than a callback or static playing label. Audible sound from the Mac speakers was not recorded or independently listened to, so no acoustic-output claim is made.
- Leaving the detail stopped the sample. The retained main book, **A Witch's Guide to Magical Innkeeping**, remained paused with its Play control, and Downloads still showed the original 274 MB file ready to play. No full-book playback or download was started by this batch.
- The sample chooser listed the distinct Audible and Libro.fm recordings with their own narrator/runtime. A sample duration is never copied from the full audiobook runtime.
- The real Libro.fm bookseller recommendation was initially shortened; Read more expanded the complete source-authored text, and Show less collapsed it. Attribution remained **Leah, Scrawl Books · via Libro.fm**, with the official source link.
- Other audiobook sources and More book variants were initially collapsed. WorldCat was absent until expanding Other audiobook sources, where its compact Find in a library row appeared last. Expanding More book variants showed Goodreads and Open Library metadata actions.
- The downloaded Libro.fm book's saved-detail and Downloads overflow menus had no Buy action. Downloads used compact native rows for Send to Audiobookshelf, Open on Libro.fm, Change cover art, Show files and Delete download. Selecting Send to Audiobookshelf dismissed the menu and opened a stable upload destination containing the existing filename and 274 MB size. It correctly required connecting Audiobookshelf first; Back cancelled without upload or deletion.

Actual full-screen captures are in `/tmp/kvekk-libro/extras/screens/`: `audible-sample-playing.png`, `libro-sample-playing.png`, `sample-provider-picker.png`, `recommendation-collapsed.png`, `recommendation-expanded.png`, `disclosures-collapsed.png`, `other-sources-worldcat-last.png`, `more-book-variants-expanded.png`, `saved-owned-menu.png`, `downloads-context.png`, `downloads-menu.png` and `upload-after-menu-dismiss.png`.

The scratch live-path recording is an exploratory record, not a passed replayable regression: stale Android accessibility snapshots produced weak selectors, and an early wait incorrectly expected a sample on a downloaded playable book. Screenshots and live advancing Media3 time establish the claims above. Dark appearance, other font sizes, acoustic output and a connected Audiobookshelf upload were not verified.

The final actual Opus review inspected eleven contextual screens. It accepted the preview, attribution, disclosure and Downloads goals, and requested consistent saved-menu icons plus a divider before removal. That correction and the observed long metadata-provider clipping were fixed in `a6be582`. A final app assembly and focused BookDetailExtrasTest passed in 14 seconds; matching in-place installation and complete screenshots confirmed all four saved-menu icons/divider and the full Open Library label with its separate More results action. No further player or provider behavior changed.

The listener rejected both reference compact-card alternatives. Neither prototype was adopted; the temporary debug scaffold was removed. The retained production design changes only the language chip placement beside its release date (`ad6beed`). After a clean rebase onto the current homepage change, tree `c4ae96b` assembled in 13 seconds. The matching final APK identified above was installed in place. `date-language-final.png` confirms the complete actual source-comparison screen with Released Jul 15, 2025 and English together, recording identity and all other card content preserved. The retained book still showed 274 MB and paused progress 0:05.
