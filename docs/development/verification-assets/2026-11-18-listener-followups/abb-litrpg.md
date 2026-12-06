# ABB LitRPG breadth assessment — 18 November 2026

The final live metadata assessment tested **24 books across 12 LitRPG series**. **18/24 books had a correct accepted listing, and all 19 accepted rows were manually confirmed by work/volume metadata.** Six viable candidate rows remain incorrectly rejected. This bounded convenience sample is separate from constructed tests and saved-response replay; it does not verify audio contents or establish a provider-wide retrieval rate.

## Final fresh hosted assessment (evidence commit `bf13704`)

The corrected live probe covered **24 actual Audible first/second-volume seeds across 12 series**, with **44/44 HTTP requests successful**, **31 ABB search pages** (24 primary plus seven bounded alternate queries), and **219 merged candidate rows** manually reviewed. No account or audio was used. [Every row and accepted-listing truth label](abb-live-final-manual-review.json) is saved separately from the baseline and captured replay.

**18/24 books had a correctly accepted listing; all 19 accepted rows were correct work/volume matches by metadata, with zero unsafe accepted rows observed.** This is a bounded convenience sample, not a provider-wide retrieval percentage. Query success does not establish recording/audio completeness.

- **21/24 books had at least one clear viable individual candidate** in the bounded pages. Life Reset 1, Life Reset 2 and Unbound 1 still had no accepted row despite viable candidates.
- **Six viable rows were rejected**: one each for Life Reset 1/2; two Unbound 1 rows (`Dissonance, Unbound #1` and `Dissonance Unbound, Book 1`); one Divine Dungeon 1 and one Divine Dungeon 2 decorated row. Each Divine Dungeon book also had a correctly accepted alternative.
- **Three books had no clear viable individual listing in the captured pages**: Dungeon Crawler Carl 1, Primal Hunter 1 and Unbound 2. Their results were wrong volumes, unrelated works or adaptations. This is not evidence the titles are absent from the catalog; no further pagination was performed.
- Candidate totals: **19 correct accepted, 6 clear viable rejected, 187 correctly rejected, 7 unresolved, zero unsafe accepted**. Six unresolved rows are episodic/dramatized adaptations; one has a conflicting `Aleron King` credit for a title whose seed author is Aleron Kong. Those rows were not silently counted as verified matches.
- Actual Jsoup manifest selectors recognize all 31 pages and return exactly the captured per-page heading href sequence. No heading extraction discrepancy was found.

| Series | Final book 1 | Final book 2 |
|---|---|---|
| Dungeon Crawler Carl | no viable bounded-page row | matched |
| Chrysalis | matched | matched |
| He Who Fights with Monsters | matched | matched |
| Defiance of the Fall | matched via alternate query | matched |
| The Primal Hunter | no viable bounded-page row | matched; bare first-volume row rejected |
| Azarinth Healer | matched | matched |
| The Ripple System | matched | matched |
| Life Reset / New Era Online | viable row missed | viable row missed |
| The Divine Dungeon | matched; second viable offer missed | matched; second viable offer missed |
| The Completionist Chronicles | matched | matched |
| The Land / Chaos Seeds | matched | matched |
| Unbound | two viable rows missed | no viable bounded-page row |

The source evidence is on temporary branch `verify/abb-metadata-20261118` under `public-metadata-evidence`; the permanent review JSON carries original metadata, URLs, queries, per-page candidates and all labels. No additional source relaxation or traffic was performed to force 24/24.

## Captured live baseline (evidence commit `cb2a520`)

Saved provider bodies and original machine output are on temporary branch `verify/abb-metadata-20261118`, directory `public-metadata-evidence`. The permanent [manual review](abb-live-baseline-manual-review.json) includes every original seed/candidate/URL, acceptance decision and human metadata label. Capture started 18 November 2026 at 21:08:12 UTC. No accounts or audio were involved.

- **24 books planned / 12 series; 18 uniquely selected seeds / 9 series; 18 first search pages / 130 visible candidate headings manually reviewed.** All 31 HTTP requests succeeded.
- **9/18 seeded titles** had a correctly accepted individual listing. **10/18** had a viable individual listing visible; HWFWM 1 was missed entirely despite its Book 1 row. HWFWM 2 had one correctly accepted and one incorrectly rejected equivalent row.
- Candidate decisions: **9 correct accepted; 1 unsafe accepted; 2 viable rejected; 112 correctly rejected; 6 unresolved adaptation/episodic rows**. The unsafe match is Primal Hunter volume 2 accepting bare `The Primal Hunter`, with no volume-2 evidence. Adaptation/episode completeness was not inferred from titles.
- **Seven seeded titles had no viable individual listing in the captured first page**, including generic-query misses (`Book One`, `Book Two`, `Silence`), crowded wrong-volume results and collection-only results. This does not establish catalog absence; several pages explicitly link page 2.
- **Six skipped books are probe selection errors**: Life Reset is cataloged as `New Era Online`, Divine Dungeon as `The Divine Dungeon`, and The Land as `Chaos Seeds`. The recorded Audible responses contain legitimate first/second-volume seeds; the hosted follow-up should use those aliases.
- Parsing cross-check: actual Jsoup `h1.archiveTitle` recognizes all 18 pages; `div.post` → `div.postTitle h2 a` returns the same 130 heading hrefs as the Python capture. Three hidden base64 `div.post.re-ab` blocks have no matching title element and are skipped by both. This checks manifest selectors against the actual HTML; it does not instantiate the Android adapter.

| Series | Book 1 captured outcome | Book 2 captured outcome |
|---|---|---|
| Dungeon Crawler Carl | no viable first-page row | correct accepted |
| Chrysalis | correct accepted | correct accepted |
| He Who Fights with Monsters | viable row incorrectly rejected | one accepted, one viable row rejected |
| Defiance of the Fall | wrong volumes only on first page | correct accepted |
| The Primal Hunter | wrong volumes/adaptation on first page | correct accepted plus unsafe bare-series match |
| Azarinth Healer | generic query, unrelated results | generic query, unrelated results |
| The Ripple System | collection only | correct accepted |
| The Completionist Chronicles | correct accepted | correct accepted |
| Unbound | bundle/collection only | unrelated first-page rows |

These are the **pre-follow-up live decisions**, retained to explain the next correction and avoid rewriting history. Source changes and a further hosted run must be reported separately.

## Final matcher replay of captured metadata

After the final multicolon correction (44 shared JVM tests passed per build owner), the existing **130 captured candidate pairs** were replayed against the newly compiled matcher: **11/11 manually viable individual listings accepted; 113/113 inappropriate candidates rejected; zero unsafe accepted; six adaptation/episodic cases remain unresolved**. Both HWFWM false negatives and the Primal Hunter volume-2 bare-series false positive are fixed. [Per-row replay](abb-live-captured-recheck.json) preserves the original decision beside the final decision.

The same compiled tree passes the independent **24 constructed positives and 72 constructed negatives**. These replay results establish matching improvements on saved provider metadata; fresh hosted queries and the bounded alternate-query path are a separate check.

## Evidence boundaries

- Actual matcher/query generator: existing `shared-core/build/classes/kotlin/jvm/main`, final compiled version coordinator-reported `18573d3`. The runner uses `CatalogRules.sameDetailWork` and `detailSearchTitle`, not a reimplementation. This assessment worker performed no builds, product source edits, device operations, audio, credentials or downloads.
- Series and recognizable first/second-volume names were manually selected to span distinct-title books, series-as-title numbered books, a meaningful subtitle, pen names and multiple author credits. This is a convenience sample, not a popularity ranking or a random population sample. First and second books exercise first/later volume handling without assuming recent unpublished volumes.
- **Every seed metadata row and alternate ABB-style row in the TSV is constructed**. Marketing suffixes, series labels and credits are inputs, not proof of Audible/ABB wording. In particular, a `sourceId=audible` in this runner identifies the modeled source, not a captured Audible response.
- Candidate format is `Series Book N - Work title`, without separate series metadata. Decoys use a different volume, an unrelated author, and a books 1–3 bundle. No assertion that all these decorations occur on ABB is made.

## Initial local blocked probes

Requests were sequential and bounded to 20 seconds; both completed immediately with curl exit 56: `CONNECT tunnel failed, response 403`, HTTP origin status `000`. This is an environment/proxy refusal, **not ABB returning zero results, an ABB 403, or an app matcher rejection**.

1. Exact generated DCC query through the installed manifest URL: `https://audiobookbay.lu/?s=dungeon+crawler+carl`.
2. Independent public Audible metadata endpoint: `https://api.audible.com/1.0/catalog/products?title=Dungeon%20Crawler%20Carl&num_results=1&response_groups=product_desc,product_attrs`.

ABB manifest is `marketplace/plugins/audiobookbay.source.json` version 1.1.0: lowercase query, plus encoding, search recognition `h1.archiveTitle`, items `div.post`, title/author split at the final ` - `. Because neither probe returned HTML/JSON, parsing and live matching could not run. Remaining 23 generated ABB URLs are recorded in the results TSV but **were not requested** after the common network refusal. Thus: live ABB requests attempted **1**, parsed live results **0**, verified live title matches **0**; 23 live title checks deferred.

## Constructed sample outcomes

Full query, URL, candidate and all decisions are in [abb-litrpg-constructed-results.tsv](abb-litrpg-constructed-results.tsv).

| Series | Book 1 positive | Book 2 positive | Negative decoys |
|---|---|---|---|
| Dungeon Crawler Carl | accepted | accepted | 6/6 rejected |
| Chrysalis | accepted | accepted | 6/6 rejected |
| He Who Fights with Monsters | accepted | accepted | 6/6 rejected |
| Defiance of the Fall | accepted | accepted | 6/6 rejected |
| The Primal Hunter | accepted | accepted | 6/6 rejected |
| Azarinth Healer | accepted | accepted | 6/6 rejected |
| The Ripple System | accepted | accepted | 6/6 rejected |
| Life Reset | accepted | accepted | 6/6 rejected |
| Divine Dungeon | accepted | accepted | 6/6 rejected |
| The Completionist Chronicles | accepted | accepted | 6/6 rejected |
| The Land | accepted | accepted | 6/6 rejected |
| Unbound | accepted | accepted | 6/6 rejected |

The five baseline failures (preserved in [abb-litrpg-baseline-0166bfd.tsv](abb-litrpg-baseline-0166bfd.tsv)) are now accepted. Four repeat a bare numbered series title inside a prefixed series decoration, for example `The Primal Hunter Book 2 - The Primal Hunter 2`. The fifth repeats a meaningful series-prefixed subtitle: `Life Reset Book 2 - Life Reset: EvP`; its generated query is `EvP`. These are counterexamples to unrestricted decorated-title matching, not confirmed failures on captured provider listings. The final probe was rerun after the coordinated shared-core fix. Accepted wrong-volume count remains zero.

## Existing provider evidence inspected

- `app/src/test/java/app/mybooks/sources/plugins/html/AbbFixtures.kt`: explicitly trimmed real anonymous ABB responses from 15 October 2026. Search is Harry Potter, not a diverse LitRPG sample.
- `ios/MyAudiobooksTests/Fixtures/HTMLSources/abb-public-generic-search-20261024.html`: recorded Pride and Prejudice variants, not LitRPG.
- `ios/MyAudiobooksTests/Fixtures/HTMLSources/abb-public-search.html`: explicitly synthetic title rows; not live catalog breadth evidence.
- `docs/research/catalog-probe-2026-10-15.json`: genuine historical AudiobookDB metadata for five genre queries, including DCC, HWFWM and Defiance; this is a third provider and does not prove Audible-to-ABB matches.
- `shared-core/src/commonTest/kotlin/app/mybooks/sources/CatalogRulesTest.kt`: useful Chrysalis/DCC regression inputs, not a multi-series captured-provider benchmark.

## Reproduce

After the designated build owner compiles shared-core, run from the repository root:

```sh
python3 docs/development/verification-assets/2026-11-18-listener-followups/run-abb-litrpg-probe.py
```

The runner uses an existing JDK (`JAVA_HOME`, default `/workspace/jdk`) and Gradle dependency cache (`GRADLE_USER_HOME`, default `/workspace/.gradle`), writes Java classes only to a temporary directory, and prints TSV. It does not invoke Gradle or network. Saved results document the original run; rerun output may differ after implementation changes.

The hosted follow-up should correct the six seed aliases, rerun exact generated searches with the current matcher, and exercise the bounded alternate query for first-page misses. Preserve query, source URL and original metadata, then manually review accepted and rejected candidates. Do not present the constructed 24/24 as a provider hit rate.

## Final captured replay at 252451d

The final matcher replay used the same 219 captured pairs and all 24 seed volumes from fresh hosted run `bf13704`. No query strings changed. Coverage increased from **18/24 fresh-capture books to 21/24 in offline replay**. Newly accepted rows are Life Reset books 1 and 2 and two Dissonance/Unbound book-1 forms. This is a matcher replay, not another provider retrieval.

Dungeon Crawler Carl book 1, The Primal Hunter book 1, and Unbound book 2 still have no suitable individual offer on the bounded captured pages. These results do not establish catalog absence. The 130-pair manually labeled baseline replay remains 11 true positives, zero false positives, zero false negatives, 113 true negatives, and six unresolved rows.

The [per-title summary](abb-final-252451d-replay-summary.json) records ASINs, unchanged queries, before/after counts, and all four changed candidate decisions. [Full replay decisions](abb-final-252451d-replay-decisions.json) preserve the 219-pair result.
