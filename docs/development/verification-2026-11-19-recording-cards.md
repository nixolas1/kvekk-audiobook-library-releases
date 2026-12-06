# Recording comparisons and listener progress

Android source: `8f507c1`, based on `cf493cb1`. This record covers the selected compact recording-card design, source prices, chapter labels and transfer progress. Public release verification is recorded separately by the deployment pipeline.

## Changes and checks

The selected card keeps source identity and edition selection in its header, duration/format and narrator together, then price, access state and actions in a compact footer. Less-used results, source-page and recording-detail actions are in the overflow menu. Edition changes retain their own price and recording facts. Native Libro.fm, Kobo and Downpour account actions remain connected to their existing acquisition flows. Kobo distinguishes exact ownership, alternative owned editions and unavailable library reads.

Storefront prices remain scoped to their recording and supported format. Libro.fm's amount-only public prices default to USD; explicit currencies remain authoritative. The native fixture passes an exact-ISBN amount-only payload through the actual Libro parser and shows USD 12.38.

Repeated filename-style chapter titles become Chapter N without changing original timing or identity. Downloads use an animated wave for active transfer progress. Unknown startup progress remains indeterminate.

Verification used normal text size on `emulator-5556`, a disposable API 34 emulator, and the isolated `app.mybooks.dialqa` package. Existing installations, library data and account data were preserved. The selected design passed 14 affected instrumentation cases after the clipping correction. A separate Downloads/ChapterSheet run passed two native fixture cases. The later Libro USD change passed 34 focused JVM tests and its native exact-purchase/library-action case. An earlier focused source suite passed 76 JVM tests before the final cosmetic clipping fix and USD adjustment. The signed deployment gate provides the final full JVM/lint result.

One unrelated existing metadata-grid assertion differed by two physical pixels at this emulator density. Its one-pixel tolerance was left unchanged; it was excluded from the affected-case rerun. Local detailed logs and artifact receipts are retained under `dist/design/`.

## Rendered review

Functional: exact-edition prices, independent actions, native Libro signed-out/unowned/owned states, purchase URL interception, library refresh, owned Download visibility and hidden Buy passed with fake account boundaries. The component height check keeps the ordinary comparison fixture within 200dp.

Visual: actual dark detail screens were inspected for signed-out and owned Libro cards, including a long fallback price before the USD adjustment. The initial pill-shaped narrator control clipped the first glyphs; a rectangular 48dp clickable column fixed this, and fresh screenshots confirmed complete duration/narrator text. Price/status and action targets remain readable. The Downloads and Chapters screenshots below are native component fixtures, not parent navigation verification.

Request adherence: selected option A was implemented. Existing acquisition ownership and primary-action suppression remain intact. No live purchase, paid download, physical-device behavior or iOS parity is established by these checks.

![Actual detail sheet with the final Libro USD card](verification-assets/2026-11-19-recording-cards/libro-usd-dark.png)

![Native Downloads fixture at 15 percent](verification-assets/2026-11-19-recording-cards/download-wave-dark.png)

![Native ChapterSheet fixture with readable titles](verification-assets/2026-11-19-recording-cards/chapters-dark.png)

The [Libro artifact receipt](verification-assets/2026-11-19-recording-cards/libro-manifest.json) records the final USD capture's source and QA APK identity. These are debug QA artifacts, not the signed public release APKs.
