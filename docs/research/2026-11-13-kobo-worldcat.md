# Kobo, Downpour, Goodreads and WorldCat acquisition research

Checked 2026-11-13. This record covers public storefronts, official documentation and the primary agent's live inspection of the signed-in Norwegian Kobo library. The primary agent also inspected an in-app audiobook download in Kobo for Android 11.1.2. No account export, interception or transferable paid audiobook file download was performed. The charged purchase amount was not verified.

## Kobo Norway

The primary agent inspected the live [Norwegian Automatic Noodle listing](https://www.kobo.com/no/en/audiobook/automatic-noodle-1) in the visible browser and observed a price of **170,78 kr**, narrator Em Grosland, audio ISBN 9781250395627, a duration of 4.2 hours and an unabridged recording. This is a dated storefront observation. The charged amount was not verified, and the listed price can change. The research worker's HTTP request to that URL returned 403, so automated access did not independently reproduce the listing.

[Kobo's country list](https://help.kobo.com/hc/en-us/articles/360018108893-Audiobooks-country-availability) includes Norway. The [US listing of this recording](https://www.kobo.com/us/en/audiobook/automatic-noodle-1) also identifies Macmillan Audio and a release date of August 5, 2025. Keep these recording facts attached to that offer. Do not transfer its price or file size to another provider.

A proposed audiobook-filtered Norwegian search link is:

<https://www.kobo.com/no/en/search?query=Automatic%20Noodle&fcmedia=AudioBook>

The `query` value must be URL-encoded. The primary agent also opened a title-and-author search with `fcmedia=AudioBook` in the in-app browser, but Kobo displayed a browser check. Filtered results could not be verified. The automated Kobo access restriction also prevented verification in this research worker. Keep this parameter classified as a candidate rather than a confirmed working filter.

## Export and local import

Kobo documents [MP3 as its audiobook format](https://help.kobo.com/hc/en-us/articles/360017964714-Audiobook-file-formats). Its [listening instructions](https://help.kobo.com/hc/en-us/articles/360018108653-Audiobooks-overview-How-to-listen-to-audiobooks) download audiobooks inside the Kobo app. Its [supported-device page](https://help.kobo.com/hc/en-us/articles/360017964574-Devices-that-support-audiobooks) lists Kobo eReaders and mobile apps, and excludes Kobo Desktop.

The [download and export guide](https://help.kobo.com/hc/en-us/articles/360019527954-Download-books-from-your-Kobo-account-to-export-to-another-device-or-app) covers EPUB and PDF. It does not establish an audiobook export procedure. MP3 format alone does not prove that Kobo supplies a transferable customer file. The separately listed DRM-free EPUB edition is not evidence about the audiobook.

The primary agent inspected the signed-in Norwegian **My Books** page and confirmed that it contains **Automatic Noodle (Audiobook)**. The entry's **More actions** menu contained exactly these choices:

- Mark as Finished
- Write a Review
- Move to Archive

The menu offered no Download or Export action. This establishes ownership in the inspected account and the actions shown for that entry. It does not establish the charged amount or rule out every possible provider-supported export route.

### Kobo Android app observation

The signed-in Kobo Android app, version 11.1.2, showed the owned Automatic Noodle audiobook. During its in-app download, the control read **Pause Download**. That control disappeared when the transfer completed. Opening the title displayed the player with **Opening Credits** and approximately four hours of total duration.

The title menu's **Share** action opened Android's share sheet with a **Sharing link** containing the Kobo product URL. It supplied no audio attachment. This was a product-link share, not an audio-file export. The **Downloaded** filter contained the recording. **Item Details** showed **You own this Audiobook** and **Play Audiobook**. The player menu offered **Item Details**, **Add to Collection**, **Report a Problem**, **Table of Contents**, **Sleep Timer** and **Playback Speed**. No inspected action offered audio export.

The Android media session reported **PLAYING** at 21,055 ms and later **PAUSED** at 24,144 ms during Opening Credits. This establishes playback progression and the final paused state. The host emulator ran with `-noaudio`, so audible output was not verified.

For the official-app observations in this section, treat Kobo as an external purchase and listening destination. The later [Kvekk account backup flow](../development/kobo-backup.md) adds browser activation, supported owned-library sync and local copying, with private exports optional. It does not add an official Kobo export action or establish live paid-book transfer. The inspected account did not provide an audiobook file export through this menu, and the official documentation above supplies no alternative audiobook export procedure. Do not promise that this purchase can be imported into Kvekk.

No transferable full-book audio file was obtained. Playback outside Kobo and Kvekk import therefore remain unverified. If Kobo later provides an official compatible audio download, verify the actual file outside Kobo, then import it into Kvekk and confirm track ordering, preservation of originals and audible playback. A store sample or successful button callback does not establish full-book playback.

## Upstream client feasibility

Source inspection of [subdavis/kobo-book-downloader at `67a27cc7`](https://github.com/subdavis/kobo-book-downloader/tree/67a27cc7) found CLI support for audiobook entitlements and downloads as per-part files, with user-mediated activation through Kobo's browser flow. The user observed a human check before the official Kobo app sign-in. This observation does not establish how the third-party client's activation would behave for the account.

The upstream latest release was [0.14.0](https://github.com/subdavis/kobo-book-downloader/releases/latest), published in May. It predates the audiobook fix merged in July through [PR #190](https://github.com/subdavis/kobo-book-downloader/pull/190). A release binary therefore cannot be assumed to include that fix. This was source inspection only. No third-party account authorization, entitlement request or download test was performed, so compatibility with this account and recording remains unverified.

### Native Kobo integration boundary

Inspection of [`kobo.py` at `67a27cc7`](https://github.com/subdavis/kobo-book-downloader/blob/67a27cc7/kobodl/kobo.py) found that upstream activation uses a Kobo e-reader platform ID, application version, model and user agent. The [upstream README](https://github.com/subdavis/kobo-book-downloader/blob/67a27cc7/README.md) also explicitly describes device impersonation. Kvekk has no verified client registration for that activation flow. During that earlier research scope, upstream activation and authenticated entitlement/download requests were not ported or exercised. The subsequent direct-integration request added a separate native account implementation; its live authorization and paid-book behavior require their own evidence. Opening a human-facing activation page alone would not supply a legitimate Kvekk client identity.

The Android Kobo adapter therefore exposes public catalog search and exact official audiobook-product lookup, plus ordinary browser product and My Books actions. Search challenges and changed markup produce an explicit browser-search fallback message rather than an empty catalog. Explore search failure actions preserve the submitted query when opening the official browser search, and offer a product-link field in place. Management also retains a query field for browser search and the same product-link lookup. Adding metadata does not assert ownership or download audio. Official `/audiobook/` URL validation excludes account, ebook and arbitrary-host links. A subsequent [native account backup flow](../development/kobo-backup.md) adds activation, library synchronization and account-authorized local copying for supported unprotected deliveries. The optional offline export reader does not attach account authorization. Implementation does not establish live activation, real-account synchronization or full-book playback. No Kobo app credentials, CAPTCHA bypass or DRM processing was added.

## Downpour comparison and file handoff

The current [Downpour FAQ](https://downpour.com/pages/faq) says much of its catalog is DRM-free, but some publisher-required protected titles play exclusively in Downpour apps. An account is required to buy, while membership is optional. The FAQ describes a library download button for released digital preorders. It does not currently name MP3 or M4B formats or give a universal file-export procedure. Do not describe every Downpour purchase as an importable file.

The [current terms](https://downpour.com/policies/terms-of-service) identify `my.downpour.com` as the web player. Their first-party page HTML contains a search form using `GET /search`. A title search can therefore use `https://downpour.com/search?q=Automatic%20Noodle&type=product`, with an encoded query. The primary agent observed the public `/search?q=...` route in the browser. Downpour's built-in catalog search returned Automatic Noodle first for a title-and-author query. The research worker's product and search requests returned HTTP 429, so automated access did not reproduce those results. No authenticated library download endpoint was established.

Downpour's country selector includes Norway with USD pricing. The terms also reserve geographic limits. The selector alone does not prove that a particular digital recording can be bought from a Norwegian account. The page loaded in a US market context during automated inspection. The primary agent separately verified the Automatic Noodle offer in the browser with **Norway (USD $)** selected on 2026-11-13.

### Specific recording coverage

| Recording | Kobo evidence | Downpour evidence and regional limit |
| --- | --- | --- |
| Automatic Noodle, Annalee Newitz, Em Grosland, audio ISBN 9781250395627 | Live Norwegian listing and owned Norwegian account entry verified above. | On 2026-11-13 the primary agent inspected [product `book-jsm3`](https://downpour.com/products/book-jsm3) with Norway selected. It showed Em Grosland, 4h 14m, Macmillan Audio, ISBN 9781250395627, a sale price of $14.40 and Add to cart. The ISBN and narrator establish the same recording as Kobo's offer. No checkout or file export was tested. |
| Murder Most Actual, Alexis Hall | The [Norwegian Kobo Originals page](https://www.kobo.com/no/nb/p/kobooriginals) listed the audiobook under exclusive audiobooks on 2026-11-13. | Both exact-title and title-and-author catalog searches produced no exact match among the first 10 results. Results included near titles or other works by the author. This does not establish catalog-wide absence. |
| The Unmatchmakers, Jackie Lau | The same Norwegian Kobo Originals page listed the audiobook under exclusive audiobooks on 2026-11-13. | Both exact-title and title-and-author catalog searches produced no exact match among the first 10 results. Exact edition equivalence was therefore not established. |

This is bounded offer research, not a catalog-wide coverage comparison. Keep Kobo as a secondary external listening destination. The Norwegian exclusive examples and bounded Downpour searches give a concrete reason to retain it, while not proving permanent exclusivity or complete catalog coverage. Prioritize Downpour when a listener wants ordinary audio files, while requiring a check of the selected title's download rights and format. Keep Kobo search clearly separate from the local-import handoff.

For an eligible Downpour purchase, use the actual download options shown in the account library. If they provide ordinary MP3 or M4B files, save those files to an accessible Android folder. Extract any ZIP first. Then use Kvekk's existing file import for a file or book-folder import for a folder of tracks. This is a conditional handoff, not an account-tested Downpour download walkthrough. No purchase or complete Downpour audio-file download was performed, and a store preview must not be presented as full-book delivery.

### Public catalog and paid-file boundary

On 2026-11-13 this unauthenticated public request returned HTTP 200 with product suggestions:

```text
https://downpour.com/search/suggest.json?q=Automatic%20Noodle&resources[type]=product&resources[limit]=3
```

The response's `resources.results.products` array placed Automatic Noodle first. Its product ID was `9916806496560`, handle `book-jsm3`, vendor `Macmillan Audio`, and `available` was `true`. The supplied product URL used `/products/book-jsm3` with search-tracking parameters. Strip those parameters for the canonical product link. Other returned fields include cover images, description body, variants and prices. These are public storefront products, not account entitlements. A product can have physical variants. Do not infer a digital format, transferable-file rights, ownership, narrator or duration from an absent field.

The suggestion price was `17.99`, while the browser's Norway-selected product offer showed a $14.40 sale. Treat the product page and checkout as the price authority for the listener's region. `available: true` alone does not prove a specific variant or Norwegian entitlement. The public product `.js` request returned 429 in this check. The catalog endpoint's success does not promise a supported partner API or permanent availability.

The ordinary purchase route is the official product page, its selected format, **Add to cart**, and Downpour's checkout. No cart mutation or checkout was performed in this research. Both [the web player](https://my.downpour.com) and [the account entry](https://downpour.com/account) redirected unauthenticated requests to `account.downpour.com`. Let the listener complete that official sign-in in the browser. Do not save OAuth redirect queries in evidence or treat them as reusable app credentials.

Public FAQ page HTML also contains a Bookshelf error titled **This Title is App Exclusive**, explaining that the title is available only to stream or download in Downpour's app. This agrees with the FAQ's publisher exceptions. The public evidence does not establish the current authenticated library's exact download controls or any paid file's delivery host. No CDN host or downloadable full-book URL was verified.

A first-class catalog can therefore resolve a selected product and open its official purchase page. After purchase, the listener must use an eligible account-library download action to obtain an ordinary audio file. A direct Kvekk transfer can begin only with an explicitly selected, authorized media URL or local audio file, not a product page, account page, store preview or protected app package. Treat a download link that needs a provider session as an unresolved provider integration unless the official browser itself downloads the file for local import. Automatic entitlement discovery or delivery would require a supported authenticated account or partner integration that this public research did not establish. No private API was probed and no purchase was made.

### Verified My Library page and public template

The primary agent found [Downpour's My Library page](https://downpour.com/pages/my-library) in its public sitemap. The saved public HTML identifies that exact canonical and Open Graph URL. Its `.shopify-section--my-library` section contains `.empty-state`, an `h1` reading **My Library**, an `h5` reading **You must be signed in to access your library**, and a sign-in link whose `return_to` is `/pages/my-library`. Use this supported library destination instead of assuming the separate web player is the shelf. The logged-out page does not establish any ownership.

The public page also contains `quick-buy-drawer.drawer--library` with an empty `.drawer__content`. Its linked `component-my-library.css` names `my-library`, `.bookshelf-data-container` and `.download-container__details`. These are template and styling observations, not evidence of an authenticated item or active download. A generic Download label elsewhere on the page, recommendation, account page or public product must not establish a full-book entitlement.

The page's public `custom-downpour.js` implements `bookshelf-player` and `bookshelf-placeholder`. The player renders an **Audiobook Player** region with `button[data-action=play-book]` only when the selected audiobook variant's SKU matches its supplied shelf list. That is implementation evidence for a conditional Play control, not a downloadable-file entitlement. No account data was read to exercise that branch. Do not extract the underlying account list to manufacture ownership evidence. No actual signed-in library item, pagination-complete marker, account identity heading or ordinary full-download selector was verified. Positive signed-in ownership/download fixtures therefore remain constructed, while live verification is limited to the signed-out page and public implementation.

### Ownership, receipts and supported account evidence

[Kobo's purchase-history guide](https://help.kobo.com/hc/en-us/articles/360017753854-View-your-audiobook-and-eBook-purchase-history) documents the signed-in **My Account → Purchase History** route. It lists audiobook and ebook purchases, including credit redemptions. This is a supported place for the listener to inspect purchase evidence. The already observed Kobo library entry and Item Details establish this account's Automatic Noodle ownership, while the charged amount remains unverified. Neither a receipt nor ownership creates an audiobook export action.

[Shopify's account-page documentation](https://help.shopify.com/en/manual/checkout-settings/customize-checkout-configurations/checkout-editor) distinguishes **Orders**, which lists account order history, from **Order status**, which shows a selected order's details. [Shopify's Digital Products documentation](https://help.shopify.com/en/manual/products/digital-service-product/digital-downloads) says merchants can configure download links on Thank you and Order status pages or send digital-product emails. This is a merchant integration option, not evidence that Downpour uses that app or exposes those controls. Do not assume a generic Shopify order URL carries audio files.

For Downpour, the public evidence includes the exact My Library route above, official account sign-in and documented library download behavior. Its public template includes Bookshelf display strings for recently purchased titles and an app-exclusive error, but no inspected, authenticated exact-edition ownership selector or file-download link. The logged-out template cannot prove a paid title is owned. Exact ownership requires the user's visible library entry or order details identifying the purchased digital recording, rather than title text alone. Keep physical variants, digital rentals, cancelled orders and protected app-only titles distinct. An order receipt can support a purchase claim but does not establish a current transferable-file entitlement or completed audio download.

No private account content was extracted and no undocumented account endpoint was requested in this research. A supported automatic account sync or exact paid-download resolver remains dependent on provider or partner support. The currently supported manual route is user-controlled official library/order inspection, followed by an actual eligible file-download action and Kvekk import of the ordinary audio supplied.

### Final live Android storefront boundary

On 2026-11-13 QA opened the official pages inside Kvekk's in-app WebView. The canonical My Library page rendered its signed-out message. **Check this edition** opened the real Automatic Noodle product page showing Annalee Newitz, narrator Em Grosland, 4h 14m, the Audiobook selection, a $14.40 sale price against $17.99, **Add to cart** and **Buy it now**. Neither purchase control was clicked. These rendered checks establish the sign-in and exact-product handoff, not a paid entitlement or successful full-book download.

Evidence images are `/tmp/kvekk-downpour-owned-qa/actual/downpour-library-signed-out.png`, `/tmp/kvekk-downpour-owned-qa/actual/downpour-product-audiobook.png` and `/tmp/kvekk-downpour-owned-qa/actual/downpour-product-purchase-controls.png`. Earlier HTTP 429 observations above describe the research worker's automated requests. They do not describe the later successful WebView rendering.

### Android automatic card and file handoff

The Android Downpour recording card performs a bounded check of the official library and matching product page using the browser's existing session. It does not sign the listener in or make a purchase automatically. Verification is temporary and bound to the current edition/session. Unknown ownership remains unknown. A scoped visible provider Play control can establish library access, while a matching full-audio library Download control is required for the separate downloadable state. Protected app-only evidence never enables ordinary transfer.

The user's explicit Download gesture must originate within the matching library item or download drawer before a provider-offered file can reach Kvekk's handoff. The transfer rechecks current eligibility and supported ordinary-audio delivery. It does not turn a product page, preview, pasted URL or playback button into a downloadable full book. Unsupported delivery returns to official browser download and local import. The implemented positive ownership/download fixtures remain constructed until exercised with an actual owned Downpour recording; public signed-out library checks and catalog metadata are separate live evidence.

Public product-player code changes its current selected SKU and variant-title properties on `variant:changed` without updating the initial `data-variant-sku` attribute. Observers must inspect the current selected format rather than trusting that initial attribute after a variant switch. No verified Automatic Noodle SKU mapping was available from the public product requests. A visible player is not evidence about permanent ownership, rental exclusion or ordinary-file export rights.

## Goodreads links

Public HTTP requests produced these results:

| URL | Result |
| --- | --- |
| `https://www.goodreads.com/book/217388015-automatic-noodle/get_a_copyS` | 404 |
| [Get a copy](https://www.goodreads.com/book/217388015-automatic-noodle/get_a_copy) | 200, HTML title begins `Get a copy of Aut` |
| [Numeric-only get-a-copy route](https://www.goodreads.com/book/217388015/get_a_copy) | Primary agent tested the route and confirmed the correct page |
| [Book details](https://www.goodreads.com/book/show/217388015-automatic-noodle) | 200 |

Use the book-details URL for the general book page and the singular lowercase `get_a_copy` route for purchase options. A second metadata fetch timed out. These checks establish that the routes responded, not that every purchase destination works or that the edition supplies importable audio.

## WorldCat links

This [title and author search](https://search.worldcat.org/search?q=ti%3AAutomatic%20Noodle%20au%3AAnnalee%20Newitz) returned HTTP 200 and HTML containing `Automatic Noodle`:

```text
https://search.worldcat.org/search?q=ti%3AAutomatic%20Noodle%20au%3AAnnalee%20Newitz
```

[OCLC's WorldCat.org search guide](https://help.oclc.org/Discovery_and_Reference/WorldCat-org/Search/Search_WorldCat_org/10Perform_a_catalog_search) documents the `ti:` title and `au:` author indexes. Encode the entire query value when constructing the link. Use verified item identifiers for exact-record links rather than inventing an OCLC number.

WorldCat discovers library records and holdings. The HTTP check did not verify rendered results, a specific audio edition, local holdings, borrowing eligibility or downloadable audio. Label the action as a library search and let the library establish availability and access.


## Persistent author-support purchase insight

The subsequent Android redesign replaces the optional post-Like modal and general store-search list with a persistent heart insight below Listen again. Eligibility still requires a finished book, a committed AudiobookBay acquisition and a saved Like; existing Likes qualify. The insight contains exact native recording matches and retailer links actually returned by Goodreads, without a library lookup or a fabricated generic shop list. Native actions open their existing in-app provider options; merchant links open externally. Unknown merchant formats stay unknown, while explicitly identified audiobook options sort first. Successful public merchant results are cached; failed refresh can retain stale links with a visible recovery action.

The public Goodreads get-a-copy responses captured for this batch establish returned merchant labels and Goodreads follow links for those book IDs. They do not establish merchant inventory, redirect completion, regional price, exact merchant format or audio export. The public show page encountered a robot challenge and tested merchant redirects returned errors; no successful merchant checkout is claimed. The dynamic audiobook-edition parser is tested with explicitly constructed edition markup, not a live audio-edition discovery claim. The retailer fixture provenance is documented beside the JVM resource.

WorldCat is a separate external library lookup beside the first matching Libby recording card, or a standalone library action when no Libby offer is available. An explicitly supplied validated recording ISBN uses the ISBN route; general work metadata uses title and author. Neither route establishes holdings, borrowing eligibility or Kvekk download support.
