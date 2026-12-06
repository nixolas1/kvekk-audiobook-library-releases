# ABB torrent identity after long tables

Source reference: Android implementation `021e856` on `codex/abb-automatic-noodle`, based on `85c6a31`.

## Failure and change

The anonymous Automatic Noodle detail page at `https://audiobookbay.lu/abss/automatic-noodle-annalee-newitz-2/`, captured on 11 November 2026, contains 432 table rows. Its info hash appears at zero-based row 426 after hundreds of tracker rows. Android inspected only the first 200 rows and reported no torrent info hash even though the page supplied `0af2af37242d3ebc31b15e625015092f4fbe4be1`.

`HtmlContentParser.parseDetail` now examines every configured detail-table row in the already bounded HTML response. It reads values only for relevant labels, retains at most the configured number of valid distinct trackers, and still rejects disagreement between the table hash and an explicit magnet. The transport's existing 3 MiB response limit remains in place.

## Checks

- `ANDROID_HOME=~/Library/Android/sdk ./gradlew :app:testDebugUnitTest --tests 'app.mybooks.sources.plugins.html.*'`: 65 committed-fixture tests passed, no failures. This compiles the Android app and unit-test sources.
- The added resolver regression places 418 tracker rows and 240 file rows ahead of the hash. It verifies successful torrent planning, bounded tracker output and rejection of a conflicting explicit magnet.
- A temporary local test passed the captured anonymous Automatic Noodle HTML through `HtmlCatalogSource.resolve` and obtained the exact hash above. The temporary check and public HTML capture stay outside Git in `/tmp/kvekk-abb-fix` and `/tmp/kvekk-abb-diagnosis`; the committed synthetic regression requires neither the network nor those files.

No download, native torrent metadata exchange, playback, app installation, rendered UI check or release was performed. This changes source parsing, with no UI change. Native iOS still has the same 200-row limit and is tracked in [the parity backlog](ios-parity-backlog.md#ios-abb-rows-20261111--resolve-torrents-after-long-tracker-tables).
