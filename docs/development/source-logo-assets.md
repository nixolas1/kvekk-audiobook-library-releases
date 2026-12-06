# Source logo assets

Book details uses bundled provider icons beside the source names, including checked sources and metadata result links. No icon lookup or image request happens at runtime. Unknown plugin IDs use the neutral extension icon. Source artwork remains the property of the respective provider; inclusion identifies the source and does not imply endorsement.

The following official-site assets were retrieved on 21 October 2026. PNG files are stored in `app/src/main/res/drawable-nodpi/source_logo_*.png`; ICO files were converted to PNG with macOS `sips`. Artwork and colors were otherwise preserved. Guild's transparent white mark receives a dark background in the UI for contrast.

| Source | Official asset |
|---|---|
| Audible | [192 px favicon](https://m.media-amazon.com/images/G/01/seo/creative/Audible_Google_Favicon_192px.png), linked from audible.com |
| Libby | [Android icon](https://libbyapp.com/icons/libby-icon-android-192.png) |
| Goodreads | [Favicon](https://www.goodreads.com/favicon.ico) |
| LibriVox | [Favicon](https://librivox.org/wp-content/themes/librivox/favicon.ico), linked from librivox.org |
| Open Library | [192 px icon](https://openlibrary.org/static/images/openlibrary-192x192.png) |
| Audiobook Guild | [Dragon icon](https://audiobookguild.com/cdn/shop/files/Dragon_Icon_-_White_copy_32x32.png?v=1621609055), linked from audiobookguild.com |
| AudiobookBay | [32 px favicon](https://audiobookbay.lu/favicon-32x32.png), linked from audiobookbay.lu |

The existing `ListenerRedesignTest.sourceCardsOmitUnknownFactsAndPaidTitleCopy` fixture captures an Audible source card as `redesign-compact-source-black`. The coordinator should compile and inspect that fixture after integration; these asset notes do not claim device verification.

Kobo and Downpour artwork was retrieved from their official sites on 13 November 2026. The assets are bundled without color changes. Kobo's square application icon stays on its white background; Downpour uses its official square site icon.

| Source | Official asset |
|---|---|
| Kobo | [192 px application icon](https://maint.kobo.com/kobo-maintenance/android-chrome-192x192.png), linked by kobo.com |
| Downpour | [96 px site icon](https://downpour.com/cdn/shop/files/favicon-192x192_96x96.jpg?v=1744841178), linked by downpour.com |

Hoopla Digital artwork was retrieved from its official site on 1 December 2026 (`356 x 141` 8-bit/color RGBA PNG, 24 KB), bundled at `app/src/main/res/drawable-nodpi/source_logo_hoopla.png` without color changes.

| Source | Official asset |
|---|---|
| Hoopla | [Official blue wordmark PNG](https://www.hoopladigital.com/images/hoopla-blue.png), linked from hoopladigital.com |
