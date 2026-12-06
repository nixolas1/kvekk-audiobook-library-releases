# My Audiobooks 0.12.14 verification

Evidence recorded 2026-10-24. Target version: `0.12.14` / `45`.

## Explore crash and change

On the Pixel 10 Pro running `0.12.13` / `44`, loading Explore produced a native-memory surge to approximately 1 GB PSS. The crash evidence included an out-of-memory failure and a secondary coroutine exception-handler class initialization failure. This establishes memory exhaustion; the secondary handler error does not identify the primary allocation.

The fix reuses four immutable compiled Unicode regexes in the JVM normalization implementation instead of compiling them on every replacement. These are all patterns currently called by search ranking and catalog identity. Each replacement retains its own matcher. Other patterns keep uncached compilation, preventing an unbounded dynamic cache. Common and iOS implementations are unchanged.

## Android ART experiment

A synthetic harness on an API 36 Android emulator processed 2,000 titles with 8,000 regex compilation calls in the uncached case. Both variants produced checksum `225600`.

| Variant | Elapsed time | Peak memory reported by harness |
|---|---:|---:|
| Uncached compilation | 2,167 ms | 28.8 MB |
| Reused compiled patterns | 114 ms | 3.75 MB |

This is Android ART evidence for the isolated normalization workload. It is not a signed-app Explore measurement or proof that the Pixel crash is resolved.

## Signed build and Pixel verification

Tested code is the four-pattern cache and JVM regression tests based on `f7cbfb7a3bbae56da8171e7d6b0a637748db2807`, with version `0.12.14` / `45`. The release commit containing this report identifies that source tree.

- `:shared-core:jvmTest`: 21 tests passed, zero failures/errors/skips.
- `python3 scripts/build_release.py`: passed in 1 minute 41 seconds. App JVM results: 818 total, 816 passed, two skipped, zero failures/errors. Release lint passed; universal and arm64 APK signatures and architectures were verified.
- Tested arm64 APK SHA-256: `0d9ed1d915f5e2c59dd900288a6d85aa54e5519508300b82bf4f292198874550`.
- Pixel 10 Pro, Android 17 build `CP3A.261005.005`: installed package and release certificate matched before `adb install -r`; upgrade succeeded without uninstalling or clearing data. Version 45 was confirmed. The existing current book, chapter 27 and 13:34 position survived; playback remained paused during inspection.

Two 30-second windows sampled the updated app every three seconds during live Explore use:

| Window | Peak total PSS / RSS | Peak native PSS | End total PSS / RSS | End native PSS |
|---|---:|---:|---:|---:|
| First | 250.0 / 389.8 MiB | 83.8 MiB | 204.9 / 345.1 MiB | 62.0 MiB |
| Second | 281.2 / 421.7 MiB | 124.9 MiB | 259.8 / 400.9 MiB | 64.4 MiB |

The earlier installed 0.12.13 Fantasy/All sources measurement peaked at approximately 1,065 MiB total PSS, 1,207 MiB RSS and 820 MiB native PSS. The updated observations show a substantially smaller native-memory footprint, but are not a matched-query benchmark: the user continued browsing, changing topics/authors/series and backgrounding the app during the windows. Visible queries included Science fiction, Neil Gaiman and The Culture; Fantasy was selected for the second window. Results from Audible and ABB were visible. One captured screen still showed sources pending, so completion of every provider is not established. No fresh fatal exception, SIGABRT, OOM or failed-malloc record appeared after the updated verification boundary. Long-session stability is unverified.

Argent could not see the Pixel through its existing adb server. Device inspection used temporary current platform-tools on isolated port 5038, preserving the shared emulator server. Physical UI taps used hierarchy bounds. No app accounts, books or downloads were changed. No layout source changed; rendered normal-text Explore results were inspected, with the query changes above limiting a settled-screen comparison.

Evidence is local in `/tmp/myaudiobooks-crash-20261024/`: crash and DropBox reports, pre/post memory samples, updated app logs, screenshots, build log and ART harness. It contains private device data and is not committed. The task-owned emulator harness was removed and live capture stopped. No iOS behavior changed; no iOS parity verification was performed.

Deployment status: local signed build and phone upgrade verified; CI handoff is recorded separately after the release tag push.
