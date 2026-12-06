# Player cover cutouts, 20 November 2026

Source commit: `207267c`, based on `4ec6b67e`. Desktop image comparisons and bounded native Android evidence are recorded separately below.


## Current implementation after 29 November size reduction

Android no longer includes LiteRT or MagicTouch subject selection. Simple flat-color covers still get a local preview; other covers open with Keep/Remove tools and offline native GrabCut refinement. Saved transparent covers, Undo, re-edit and Restore remain available. Startup removes only the retired private model directory, leaving saved artwork untouched. The evidence below describes earlier artifacts and does not verify this removal.

## Historical follow-up: tap selection and native touch-up

The 20 November Android implementation used tap-guided MediaPipe MagicTouch instead of automatic U2NETP saliency. A simple flat-color cover still gets a local typography-preserving preview. Other covers open directly on the original artwork with one instruction: tap the subject to keep. Save stays in the native header. **Touch up** reveals segmented Keep/Remove, brush size, Refine edges, and Done; advanced/reset actions stay in overflow. Zoom and pan use two fingers. The [approved native comparison](2026-11-20-cover-cutout/native-simple-editor.jpg) shows initial, one-tap result, and secondary tools. The earlier five-tool layout was replaced after review because Preview wrapped alone and routine options competed with the artwork.

MagicTouch's pinned model is 6,227,884 bytes, SHA-256 `e24338a717c1b7ad8d159666677ef400babb7f33b8ad60c4d96db4ecf694cd25`. Only the model downloads; artwork stays on-device. The tapped connected foreground component excludes detached objects such as Hail Mary's award badge. A small, real OpenCV GrabCut JNI library refines explicit Keep/Remove constraints offline. Its [reproducible build and notices](../../scripts/native-grabcut/README.md) are retained, with Intel's GrabCut and legacy core/imgproc notices alongside OpenCV/LLVM licensing. Re-edit starts from the saved transparent PNG; every save gets a new URI, and Restore returns to original artwork.

### Final native checks

Source commit `ace873f`, based on `42efeaa3`; exact source hashes and signed artifacts are in [the interactive manifest](2026-11-20-cover-cutout/interactive-artifact.json). Android 16 arm64 emulator, normal text size, isolated `app.mybooks.coverqa`. Existing apps/data stayed intact. The library used real published artwork with constructed sample audio.

- **Functional:** 1,542 JVM cases passed, with two skipped. Final Android runner passed nine cases, including eight functional cases and one optional seed skipped. Actual pointer-driven one-tap selection saved the robot and astronaut, excluded the printed author and Hail Mary badge, and preserved original files. Real JNI Keep/Remove/refinement, exact-alpha Undo, re-edit with fresh URI, restore, and flat preview passed offline. Two-finger input created neither a phantom paint stroke nor an Undo entry; the next ordinary stroke correctly exposed Undo. This last assertion caught a real toolbar subscription bug, fixed with observable session history before the clean rerun.
- **Visual:** Complete native player→editor screens and the secondary Touch up state were inspected. Save and artwork remain visible at normal scale. A [native landscape component fixture](2026-11-20-cover-cutout/native-landscape-touch-up.jpg) also passed one-tap selection/save and kept the centered cover, header Save, and secondary controls accessible. Actual landscape player long-press entry was not established because rotated tree/gesture targeting remained ambiguous. Hail Mary retains its astronaut with a small background remnant near the left boot, appropriate for optional correction. All Systems Red's source fixture is only 82×120 pixels; [offline Remove guidance](2026-11-20-cover-cutout/asr-offline-remove-guide-android.jpg) plus [native refinement](2026-11-20-cover-cutout/asr-offline-refined-android.jpg) removed residual background while keeping the robot. Quality remains preview-dependent.
- **Request adherence:** The default path is one tap followed by Save; brush tools are secondary. Original recording/Library/mini-player artwork stays unchanged, player-only overrides persist across process restart, and source composition is retained. No automatic recentering was added.

The first MagicTouch download succeeded in the actual player flow; both covers then selected successfully offline from the cached model. The lower-level cached model/native suite took 0.955 seconds for three cases; this is not a first-use latency benchmark. Argent sometimes exposed a stale tree while rendered output was current; scoped service refresh recovered it. Instrumentation ran without competing Argent services after an initial UiAutomation ownership failure. No physical phone, iOS, 16 KB runtime, or publication was tested.

### Signed production APK size

These are locally signed, production-package/ABI-split measurement artifacts, not published releases. Package/version/signing identity, correct ABI sets, and 16 KB ZIP alignment passed. New native library ELF segments also use 16 KB alignment. The on-demand model adds private storage separately.

| Artifact | Arm64 phone APK | Universal APK |
|---|---:|---:|
| Shipped baseline | 61,007,516 B | 106,753,323 B |
| Initial cutout feature | 65,383,204 B | 117,191,172 B |
| Final interactive native editor | 66,294,867 B | 118,938,495 B |
| Final delta over initial feature | +911,663 B | +1,747,323 B |
| Final delta over shipped baseline | +5,287,351 B | +12,185,172 B |

The minimal JNI entries are stored as 857,184 bytes arm64 and 825,280 bytes x86_64, without another shared C++ runtime. For comparison, an actual stock OpenCV 4.12 packaging probe added 23,691,582 bytes to the initial feature's phone APK and 79,528,329 bytes to its universal APK. That probe retained callable GrabCut and used the existing shared C++ runtime; it measured footprint, not device runtime compatibility.

## Initial decision and historical comparisons

Use a conservative, zero-dependency flat-background path first. A uniform perimeter identifies simple black/white/colored covers; removing matching color throughout the image preserves separated letters and their enclosed background holes. Ambiguous perimeters fall through to U2NETP salient-object segmentation. Always preview and keep the original available. Cutout art is a separate player override, never a replacement for catalogue or library art.

The learned fallback uses [ailia's TFLite U2NETP port](https://github.com/ailia-ai/ailia-models-tflite/tree/main/background_removal/u2net), derived from [U-2-Net](https://github.com/xuebinqin/U-2-Net), Apache 2.0. Download [the tested float32 model](https://storage.googleapis.com/ailia-models-tflite/u2net/u2netp_opset11_float32.tflite) only when requested and needed. Exact size is 4,581,864 bytes; SHA-256 is `5984f0b8736cd37a082d5eeb1fa88db0601e2f44a64f26933a3a90394702893d`. Downloads are bounded, verified before atomic promotion and retained privately for offline use. Covers stay on-device.

[LiteRT](https://github.com/google-ai-edge/LiteRT/tree/v1.4.1) `com.google.ai.edge.litert:litert:1.4.1` runs this model without Play Services. Its AAR's arm64 native library is 4,320,528 bytes, 1,749,295 compressed; x86_64 is 6,053,584 bytes, 2,373,620 compressed. All three ELF PT_LOAD segments have 16,384-byte alignment on both ABIs. These are dependency measurements, not final APK deltas.

Rejected runtime choices: ONNX Runtime Android 1.23.2 needs about 19.45 MB of arm64 native libraries before compression; TensorFlow Lite 2.16.1 is smaller but its ARM64 ELF segments only align to 4 KB. [ML Kit subject segmentation](https://developers.google.com/ml-kit/vision/subject-segmentation/android) advertises about 200 KB added to the app, but uses a proprietary dynamically downloaded beta model through Google Play Services. It was researched, not run in this comparison. NCNN would need another model conversion and native integration; no verified artifact was selected.

## Actual comparison

Ran two real GitHub methods on all 19 existing real book-cover fixtures, using identical source files capped to 512 pixels on their longest side:

- U2NETP TFLite float model, 320×320 RGB input, per-image maximum normalization and ImageNet mean/std, first fused output, min/max normalized soft alpha. [Upstream normalization](https://github.com/ailia-ai/ailia-models-tflite/blob/main/background_removal/u2net/u2net_utils.py).
- OpenCV GrabCut using the [official sample's rectangle-initialization method](https://github.com/opencv/opencv/blob/4.x/samples/python/grabcut.py), a 4% inset and five iterations. This is a baseline without manual foreground/background scribbles. It does not represent manually tuned GrabCut quality.

Inspect [comparison 1](2026-11-20-cover-cutout/comparison-1.jpg), [comparison 2](2026-11-20-cover-cutout/comparison-2.jpg) and [comparison 3](2026-11-20-cover-cutout/comparison-3.jpg). Columns are original, U2NETP, GrabCut, composited over blue-gray so holes remain visible. The fixtures' [provenance](../../app/src/androidTest/assets/website-fixtures/README.md) distinguishes real published art from constructed library state; print and audiobook covers can differ.

U2NETP produces useful subject cutouts for Iron Gold's burning feather, Floralinda's illustrated figure and parts of Gideon the Ninth. It loses title/author text by design, sometimes leaves faint lettering and does not reliably preserve an entire figure. On typographic Dungeon Crawler Carl covers and Red Rising it discards major artwork; on All Systems Red, Network Effect and Project Hail Mary the result is nearly empty. On Brandon Sanderson's rectangular covers with white outer margins it often keeps the whole inner rectangle. GrabCut preserves bright type on black more successfully, but can lose the main subject, clip at its initialized rectangle, retain stray text and fail on textured scenes. Neither learned saliency nor automatic GrabCut is a general book-design extractor.

This is why the final backend uses the flat-color path first and keeps U2NETP as a previewed fallback. It rejects near-constant masks and masks with less than 1% strongly opaque pixels. That catches several empty results, but cannot tell whether retained art is the listener's intended subject. Preview acceptance is required. This experiment does not establish automatic quality scores or a success rate.

## Timing and reproduction

macOS ARM64 CPU, two LiteRT threads, Python 3.12, ai-edge-litert 2.3.0, Pillow 13.0.0, NumPy 2.5.5 and OpenCV 5.1.0.95. This desktop runtime is newer than the Android runtime; the same pinned model was exercised. Across 19 images, U2NETP took 391.0–395.4 ms, median 392.1 ms; GrabCut took 29.5–4916.9 ms, median 477.9 ms. Timings include resizing/mask generation and are independent of visual acceptance. No Android latency or memory claim follows from these numbers.

[Per-image timing and source SHA-256 manifest](2026-11-20-cover-cutout/timings.json) and [rerunnable comparison](2026-11-20-cover-cutout/compare.py) are retained. Install the listed Python packages in an isolated environment, download the pinned model into a scratch directory as `u2netp.tflite`, verify its hash, then run:

```sh
python docs/research/2026-11-20-cover-cutout/compare.py --output /path/to/scratch
```

The baseline sheets depict the two compared methods. The final flat-color path was also run using the actual Kotlin core with a minimal Android Bitmap stub on the original full-resolution fixtures. It accepted seven covers and returned null for the other twelve, leaving those to the learned fallback. Inspect the [compact final-path comparison](2026-11-20-cover-cutout/final-path-comparison.jpg) and [decision metrics](2026-11-20-cover-cutout/flat-metrics.csv). The comparison combines actual flat-path outputs, a useful model fallback and a nearly empty result that the final backend rejects. The retained differently colored title/author lettering and icons are visibly stronger than the learned masks on these typographic designs. Background-colored internal details also become transparent, so preview remains essential. The Kotlin worker additionally checked source preservation, blank rejection, colored foreground and enclosed-letter holes. Its desktop timings do not establish Android latency. Android tests separately cover the final two-path implementation and persistence.


## Full-size model quality check

A bounded follow-up ran [ailia's full U2Net int8 model](https://storage.googleapis.com/ailia-models-tflite/u2net/u2net_opset11_full_integer_quant.tflite) on the exact twelve covers delegated by the flat path. Its size is 44,460,240 bytes and SHA-256 is `56d50bcff9ba69494170b09c397cced5ad50ff9fd5c197e31950b41096ce5821`. Input is int8 NHWC with scale 0.01865844801068306 and zero point -14. Output is int8 with scale 0.00390625 and zero point -128. The upstream first output and the same RGB normalization were used. This model is experimental and is not selected or downloaded by the app.

The [representative full-versus-small sheet](2026-11-20-cover-cutout/full-model-comparison.jpg) shows clear subject improvements on All Systems Red, Artificial Condition and Gideon the Ninth. Network Effect and Rogue Protocol still yield almost empty masks; Project Hail Mary still selects its award medal, Mistborn retains translucent art mixed with lettering, and Oathbringer gains unwanted large title fragments. The three framed Sanderson covers remain rectangular. This is a useful improvement for some illustrated covers, but does not solve the difficult-cover set well enough to justify silently replacing the small model with a download almost ten times larger. A future explicit higher-quality option would still require preview and rejection.

[All twelve timings and mask metrics](2026-11-20-cover-cutout/full-metrics.json) are retained. Full int8 inference took 262.0–268.5 ms on this desktop, median 264.8 ms. Quantized full-model execution can be faster than the small float model on this CPU, but these timings do not predict Android speed or memory. The [rerunnable full-model script](2026-11-20-cover-cutout/compare-full.py) uses the earlier small-model PNG outputs and reads model-reported quantization parameters; download the full model as `u2net-full-int.tflite` into the same scratch directory, then run it with `--output`. No production code or model selection changed for this check.


## Native Android verification

Tested source commit `207267c`, based on `4ec6b67e`, using the isolated `app.mybooks.coverqa` debug package, version 99 / 2026.11.20. APK SHA-256: `45949d02212562442576da4ff72029a00ffa2d99d0a0bc6a5c854bbe296f5307`. The [artifact manifest](2026-11-20-cover-cutout/android-artifact.json) records source-file hashes and capture labels. Emulator `emulator-5554`, AVD `Kvekk_Listening_Releases_20261109_qa`, Android 16 / SDK 36, arm64, 4 KB runtime memory pages, normal text size. Existing apps and data were preserved. The sample library uses real published cover art with repeated four-second test audio, not acquired audiobooks.

`assembleDebug`, `assembleDebugAndroidTest`, and `testDebugUnitTest` passed: 1,538 JVM tests, no failures/errors, two skipped. `PlayerCoverCutoutTest` passed both the alpha-persistence/original-preservation/idempotent-restore check and explicit fixture setup. `zipalign -c -P 16` passed; 16 KB runtime execution was not tested.

- **Functional:** With airplane mode enabled and no model file present, Carl's long-press → Remove background → preview → Use in player worked. The cutout survived an app restart and Restore original in player restored the rectangular cover. A recorded path passed all 19 steps after adding a wait for completed saving before restart. Its first draft force-stopped during Saving and was corrected, not counted as a pass.
- **Functional:** With networking restored, Floralinda downloaded the 4,581,864-byte pinned model and produced a native preview in about 6.3 seconds on first use. Apply displayed the transparent figure. Tapping artwork started sample playback, which advanced through chapters; tapping again paused. Dragging the artwork downward minimized the player, and tapping the mini-player reopened it. Library and mini-player retained the original artwork.
- **Visual:** Complete light-theme player and preview-dialog screens were inspected for both covers. Carl retains title/author lettering with some JPEG-edge speckles. Floralinda retains the right-side figure and loses the printed title/author as expected for saliency; it remains right-aligned within the original canvas, with faint background traces. The inherited read-only progress strip remains beneath the silhouette. Preview acceptance is essential; this does not establish quality on arbitrary covers.
- **Request adherence:** Artwork stays private to the full-screen player, original library/recording artwork remains available, and the existing player composition and gestures remain intact. The final visual review retained the original subject placement and separate title below; no automatic recentering was adopted.

The exported Carl PNG contains 318,355 fully transparent pixels out of 699,392; Floralinda contains 414,491 out of 671,744, with soft alpha elsewhere. Original Carl file SHA-256 stayed `c940958dbf49a15bb9f96c558df6daf3b7a64397f18d94a19dc0c1cd88fc56cb`. Android tooling occasionally returned a stale accessibility tree while screenshots and playback were current; device-scoped service refresh recovered it. The Floralinda walkthrough is manual native evidence, not a clean automated regression pass. No physical phone, iOS, signed release, or publication was tested.

| Native screen | Flat artwork | Model artwork |
|---|---|---|
| Preview | [Carl](2026-11-20-cover-cutout/carl-preview-android.jpg) | [Floralinda](2026-11-20-cover-cutout/floralinda-preview-android.jpg) |
| Applied in full player | [Carl](2026-11-20-cover-cutout/carl-applied-android.jpg) | [Floralinda](2026-11-20-cover-cutout/floralinda-applied-android.jpg) |

The universal debug APK grew from 116,512,275 to 126,936,236 bytes: +10,423,961 bytes, about 9.94 MiB / 8.95%. Nearly all growth is the stored native LiteRT library for both ABIs: 4,320,520 bytes arm64 and 6,053,576 bytes x86_64. The baseline uses the production application ID while the final artifact uses the isolated QA ID, so this is a bounded debug-artifact comparison, not an exact signed-release delta. The model adds 4,581,864 bytes of private storage only when needed.
