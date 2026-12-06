# Downpour public catalog fixture

`automatic-noodle-suggest.json` comes from the public, unauthenticated predictive search response observed on 13 November 2026:

`https://downpour.com/search/suggest.json?q=Automatic%20Noodle&resources[type]=product&resources[limit]=3`

Descriptions and URL tracking parameters were removed. Product IDs, handles, titles, publisher/vendor, tags, image references, raw prices and availability flags retain the observed values. A predictive price has no verified currency or market context. Tags do not identify author or narrator roles. Tests deliberately leave these facts unknown until explicit recording metadata establishes them.

The HTML snippets in `DownpourSourceTest` and `KoboSourceTest` are constructed protocol fixtures based on the observed field structure. They are not downloaded product-page captures or proof of current live provider behavior.

`library-signed-out.html` contains the unchanged h1 and h5 fragments with their observed library-section and empty-state ancestor classes from the public HTTP 200 page `https://downpour.com/pages/my-library`, observed on 13 November 2026. The rest of the page, scripts and styles were omitted. It proves only the visible signed-out state. It contains no signed-in account, purchase-history or export example.
