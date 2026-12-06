# Downpour signed-in library follow-up, 13 November 2026

This is an unreleased follow-up to public 2026.11.13/code 89. The task uses only the isolated `app.mybooks.redesignqa` installation on `emulator-5554` (`Kvekk_Listening_Releases_20261109_qa`). No purchase, media download or release is authorized in this follow-up.

## Actual baseline

The listener signed in through Downpour's official page inside Kvekk's persistent verification WebView. The emulator window was focused and its existing Mac hardware-keyboard configuration remained enabled. The listener confirmed successful sign-in; injected text was not used as proof of physical keyboard behavior. No credentials or sign-in screenshots were read or recorded.

Opening the canonical `https://downpour.com/pages/my-library` initially rendered this exact public notice in the visible accessibility tree:

> Your library is empty. Find your next favorite book in the store!

After returning to Automatic Noodle, the card displayed **Downpour ownership not verified** and **Sign in / check**, with no Download action. Closing and reopening the card preserved that result. Reopening the library did not require another sign-in.

The library subsequently rendered one unrelated shelf item and the empty notice disappeared. This is a temporal observation consistent with asynchronous page hydration; it does not establish that the listener purchased anything or that a stable, fully loaded empty library was observed. No other title or account identifier was recorded. Current content takes precedence over the initial notice.

A narrowly scoped visible-DOM check found the canonical route with no query, under `DIV.shopify-section.shopify-section--my-library`. The rendered item was in `DIV.bookshelf-data-container > DIV.product-list__inner > PRODUCT-ITEM.product-item`, within the normal library section rather than a download drawer. It was in the viewport and did not match the requested Automatic Noodle handle. The inspected text input was blank and no select was visible. No account JSON, cookies, storage, session values or network traffic were inspected; only public notice text, boolean filter/match conditions and structural classes were retained. The temporary local inspection forward was removed.

The current populated unrelated shelf correctly leaves Automatic Noodle's ownership unknown and Download hidden. A positive stable-empty live check is unavailable in that state. The initial first-paint notice must not become permanent absence or download-authority evidence.


## Targeted fix and checks

The fix introduces an observation-only **EMPTY_LIBRARY** state with copy **Downpour shows an empty library**. It does not turn the notice into definitive UNOWNED or download authority. It accepts only the exact two-sentence notice inside the established first-party library section on the default canonical route, with no query/fragment, active search/filter, loading or shelf item. The document must be complete and the library DOM quiet for five seconds; three qualifying observations at least one second apart are required. The automatic check continues through its existing 20-second window so hydration, items, filters or loading can revoke an earlier empty observation.

A populated signed-in shelf proves only sign-in, not ownership of an absent title. That recognition requires a real valid provider product link, rather than a shelf container or product-item placeholder. Exact-product fallback now waits for this loaded evidence; a product without a Play control retains the just-observed sign-in fact. This closes the live race where the old automatic check left the library before it hydrated and returned Sign in / check despite a valid session.

The final isolated debug build passed **17 focused JVM cases**: eight `DownpourEmptyLibraryTest` cases and nine existing `DownpourAccessTest` cases. These cover the scoped notice, query/filter/loading/format negatives, repeated settling, hydration/contradictory-item invalidation, session/recheck behavior, no empty-shelf download authority, and loaded-evidence fallback versus placeholders. Positive empty markup is explicitly constructed around the real observed public sentences; stable post-hydration empty behavior was not available to verify live. No broader suite, release build or app instrumentation was run for this follow-up.

Final QA APK SHA-256: **`b180905ba8a582113bba6576df111506099abcd5c534f88fad4e305a3b6fda97`**. The APK package and certificate were checked against the actual installed QA APK before updating in place. The existing sign-in survived both updates, without uninstalling, clearing storage or touching credentials.

On the final build, the fresh automatic path reached **Downpour ownership not verified** with **Check library** by 12.4 seconds and retained both through 24.9 seconds. No sampled state offered Download or claimed the empty shelf, definite absence or ownership. Reopening the canonical library confirmed the unrelated shelf item with no sign-in step. Closing both browser and detail, then reopening Automatic Noodle, retained the same correct state and no Download.

Actual complete native screenshots are `/tmp/kvekk-downpour-empty-qa/automatic-noodle-signed-in-after-auto.png` and `/tmp/kvekk-downpour-empty-qa/automatic-noodle-signed-in-reopened.png` (1080×2400, normal text size). They show only the requested public title and native state, with no account identifiers. The live UNKNOWN/Check library state was visually inspected without clipping. The new EMPTY_LIBRARY copy was verified in domain fixtures, not presented as a live account screenshot. Filtered observation JSON, build logs and public structural metadata remain in that scratch directory; no sign-in screens or account titles were retained.

The QA app is left installed and signed in. Public release 2026.11.13 remains unchanged. This follow-up is for draft review only; no merge or deployment was performed.
