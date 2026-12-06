# Native listening and recommendations verification

9 November 2026. Final installed artifact source: `0bf0892ed7ca57af999910e1c93f73bbb11c3ed8`. Recommendations/UI acceptance and captures use `b0cdaeb8d222cb4a91c4921168e51a51594b5dab`; the final playback/Libby-only merge leaves those screens unchanged.

## Artifact and environment

Disposable Android 36 ARM64 AVD `Kvekk_Listening_Releases_20261109_qa`, discovered serial `emulator-5556`. Isolated packages `app.mybooks.redesignqa` and `.test`; Android debug certificate SHA-256 `54b177f07f8418ba0b4134f0e02aafb19d8732ba4a40ae53bee102def7d6fbf4`. Other devices and real user libraries were untouched.

- App APK SHA-256: `28e8526159363220007e326454534dd2c1f388f5a025faf1b5fd3553c2f315ad`.
- Instrumentation APK SHA-256: `35ad2f19069d7b901b2ab6fa82fab4482600c67bdda8b96aa44fc7a77fe0353a`.
- Normal text scale 1.0 throughout. The normal window was 411dp wide; a temporary 900px resolution override supplied a narrow 342dp window. Original 1080x2400 size and Europe/Oslo timezone were restored, and the temporary readiness debug-log flag was cleared. After the final merged-artifact checks, the task-created emulator was shut down cleanly; other devices were untouched.

Verbose logs remain outside Git in `/tmp/kvekk-listening-releases-qa/`.

## Final checks

| Check | Actual result |
|---|---|
| `:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug` | Passed on final app sources. JVM: 1,198 total, zero failures, two skipped. Includes ten LibraryThing cases and six LitRPG feed cases. |
| `:shared-core:iosSimulatorArm64Test` | Successful, UP-TO-DATE for current Gradle inputs; retained simulator report has 18 tests and zero failures. This covers shared code, not native iOS UI parity. |
| Compact picker, LibraryThing Sources, community catalog instrumentation | Three tests passed on the unchanged UI snapshot. Independent Like/Interested/Listened state, persistence, safe Undo, detail/Android Back, stable viewed prefix and exact scrolled anchor, prior-listened liking, all three themes, fake-key save/disable/replace/forget, and explicit catalog opt-in passed. |
| Actual app navigation replay | Eight steps passed from cold launch through Discover, Explore and Pick books. Repeated successfully at normal and narrow widths. Outer Discover header hides inside the picker and returns on Back. |
| Release receiver and actual system notification | Posting fixture passed with Audible enabled and the actual/default `us` market. After the runner exited, `pidof` confirmed the app process absent. A real system shade tap cold-launched the exact synthetic recording details. |
| Existing listener acceptance | Eighteen checks passed before the final picker refinements: actual MainActivity empty/populated agenda, Library/series/Profile, real Media3 output and automatic completion, measured wall time with pause excluded, durable/clear behavior, Profile/history, next-day resume, series cancel/save/undo, reminders and light/dark/OLED library states. Unchanged feature checks were reused within their tested bounds. |
| Isolated in-place update | An earlier same-chat QA snapshot updated with `adb install -r` retained a synthetic book at 23,000ms and its bookmark at 17,000ms plus note; Room opened at version 4. This was not a public predecessor or physical-phone upgrade test. |

The final source includes predecessor `fd49119961ef1010d584861c5d39be8e7c9e57fb`. Its merged artifact passed the full build/JVM/lint gate, including ten AudioReadiness, four ConfirmedOutputClock and five Libby part-association cases. After installing that exact APK, the real Media3 measured-output and durable checkpoint/clear tests passed again, two of two. No LibraryThing request was repeated.

The LitRPG tests cover legacy native scoring, negative/listened exclusions, current Like conflicts, ambiguous matches, missing-catalog behavior, offline known books, provider matching, aggregate attribution and stable viewed prefix. The old standalone tier editor is absent from the native navigation; community data requires explicit loading and has an independent reuse toggle. The coordinator separately fetched the pinned community catalog anonymously: HTTP 200, 4,753,860 bytes and the configured SHA-256 matched. That is source availability/integrity evidence.

## Anonymous provider and personal LibraryThing smoke

One real Hobbit seed returned 20 Goodreads related recommendations in 3.2 seconds. A query with enabled Goodreads and Open Library returned 27 results in 1.0 second, with no warning. These bounded requests establish provider availability for those inputs.

The authorized Android LibraryThing smoke dispatched exactly one request with Dune and The Left Hand of Darkness ISBN inputs. It recorded one quota attempt and returned 14 resolved titles without a warning. Thirteen were supported by both inputs; Dune Messiah had one-input support. Returned titles include The Lathe of Heaven, The Caves of Steel, Foundation, Ancillary Justice and Stranger in a Strange Land. The safe result JSON records every title/support flag.

The personal credential traveled directly from a private host file to app-private stdin, never through a tool argument or printed output. Host input/directory, app-private input, isolated encrypted credential slot and temporary manual result cache were verified deleted. The initial transport attempt failed before dispatch and removed its input; a benign 15-byte dummy proved the corrected mode-600 transport before restaging. No second LibraryThing request was made. Fake-key UI checks never used the personal credential.

## Rendered evidence and critique

Selected complete native screens and a source/artifact manifest are in [the evidence directory](../design/reference/2026-11-09-listening-releases/manifest.json).

- `picker-real-covers-three-columns.png` and `picker-real-covers-two-columns.png` show actual MainActivity navigation with identifiable anonymous Audible Fantasy catalog recordings and fully loaded real artwork. No LibraryThing connection was enabled for those captures. The narrow image preserves the emulator's physical side letterboxing.
- `picker-sample-before.png` and `picker-sample-after.png` show the deterministic synthetic fixture before and after the three independent choices. Instrumentation verifies the first cards, viewed prefix and scroll position remain stable.
- `notification-opened-recording-details.png` shows the actual destination after the system notification tap. The recording itself is synthetic.
- `librarything-fake-key-saved.png` uses a fake key and shows saved status with the input removed. The Profile/history and actual Library/series/release captures retain their individually recorded sample-state metadata.

Functional verdict: the requested compact picker, connection/settings, local scoring, release routing and measured activity flows passed their stated gates. Visual verdict: complete screens were inspected at normal text size, including real three-column and narrow two-column picker layouts. Request adherence: listener state remains separate from Like and Interested; source-specific facts stay attached to their recording; the former tier editor is removed while its local ranking data remains usable.

Adopted corrections were the initial grid-footer anchor fix, compact independent controls, dialog-owned Android Back and hiding the redundant outer Discover header. The recheck confirmed the first cards remain in place and header restoration works. Existing Library series shelves still crop square jackets to portrait cells; the series destination preserves both shapes. This existing shelf behavior is a deferred artwork-fit improvement, not a new claim of universal cover preservation.

No live paid-provider acquisition, physical Bluetooth route, hardware keyboard, native iOS UI, battery performance, or real-world alarm punctuality was established. Emulator receiver delivery and a system tap do not establish Android scheduling behavior under power management.
