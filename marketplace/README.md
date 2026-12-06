# Kvekk source marketplace

All marketplace plugin packages and the catalog live together in this repository. The Android app includes an offline snapshot of the same files.

- **AudiobookBay:** HTML search, cover/metadata extraction, optional account login, and torrent resolution. The app handles native torrents or TorBox.
- **Deichman / Libby:** Deichman's English audiobook catalog, covers, recording metadata and library availability. Borrowing and holds open in Libby and require a library card there.
- **Goodreads:** Public book ratings, rating counts, covers and short descriptions, plus public shelves by profile ID. These are book metadata and reading lists, not audiobook recordings. Goodreads may limit anonymous requests.
- **LibriVox / Internet Archive:** public-domain audiobooks and ordered MP3 chapter downloads.
- **Open Library:** book metadata and covers; this is not proof of audiobook availability.

## Hosting and installing

The root `marketplace.json` refers to `plugins/*.source.json` with relative paths. Serve this directory unchanged from GitHub Pages or any HTTPS static host, or use the raw GitHub URL:

```
https://raw.githubusercontent.com/OWNER/REPOSITORY/main/marketplace.json
```

In **Profile → Sources → Browse source marketplace**, use the small link button to enter a public repository URL, the catalog URL, or an individual `.source.json` URL. Bare GitHub repositories use branch `main`; for other branches, paste the catalog's GitHub file URL or raw URL. A GitHub Pages base URL also resolves to `marketplace.json`.

A private GitHub repository is a source archive, not an anonymous marketplace endpoint. The app does not collect GitHub tokens. The included catalog works offline for browsing and installation; source search and downloads still need a network.

Installing or replacing a package shows its declared domains and capabilities. Package checksums must match the catalog. Checksums detect changed packages; they do not establish who wrote a custom catalog. Installed plugins never update silently. Reinstall from an updated catalog to apply an update. Removing a plugin keeps library history/downloads, forgets its account, and stops it participating in searches.

## Install links

A website can offer a one-tap install for Android with a link like:

```html
<a href="myaudiobooks://install?url=https%3A%2F%2Fgithub.com%2FOWNER%2FREPOSITORY">Add to Kvekk</a>
```

`url` must be one percent-encoded public `https` GitHub repository, catalog JSON or `.source.json` URL (no credentials, port, fragment or private host; one `url` parameter only). The app opens its "Add GitHub or JSON catalog" dialog prefilled; nothing is fetched until the user taps Preview, and every plugin still shows its domains and capabilities before install. Catalog-listed packages must also match the catalog checksum. New catalogs from the web appear under Community. The known bundled repository URL opens the existing Official snapshot; it does not fetch from the private GitHub repository. Only this bundled catalog is Official.

## Contributing a plugin

Start with [Creating a source addon](docs/creating-addons.md) (workflow, limits and a ready-to-paste agent prompt) and the copyable [standalone repository template](templates/community-source/); agents read [AGENTS.md](AGENTS.md). Runtime reference: [JSON runtime](docs/declarative-plugins.md) and [HTML runtime](docs/html-source-plugins.md). Overall contribution rules are in [CONTRIBUTING.md](../CONTRIBUTING.md). Plugins are data, not executable JavaScript or Android code. Use a stable ID, a new version for changes, exact HTTPS domains, explicit capabilities and real search/detail data. Do not include account credentials, cookies, personal data or API keys.

Provider protocols outside these manifest runtimes require a separately reviewed app change; app-repository contributors use the [native source extension guide](../docs/architecture/source-plugins.md#native-source-extensions). This does not make native adapters installable marketplace packages.

Keep all packages in `plugins/`. Add the listing to `marketplace.json`, including the SHA-256 of the exact UTF-8 package bytes. A third-party addon does not need this repository: it lives in its own public repository (see the guide). In the app development repository, `python3 scripts/build_marketplace.py` creates this snapshot from the tested examples. Update fixtures/tests before publishing source changes.

The source runtime controls network requests, parsing and scoped sessions. The app owns HTTP, chapter-file sets, torrent/TorBox and HLS/DASH downloading, folders, playback, and listening history. Store purchases and protected library loans use external provider actions unless a supported acquisition method exists.
