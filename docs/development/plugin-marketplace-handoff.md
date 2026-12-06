# Plugin marketplace handoff — 16 October 2026

## Delivered

Version 0.5.0 is installed on the signed-in API 34 emulator using `adb install -r`. The 314-book library remains intact. Audible and AudiobookBay both still show **Signed in on this phone**. No new credentials were needed or read.

- AudiobookBay is an installed HTML plugin. The former native adapter is removed; its fixtures/regressions now exercise the generic runtime.
- Bundled/browsable marketplace with five plugins: ABB, Audiobook Guild, Deichman/Libby, LibriVox/Internet Archive, Open Library.
- GitHub repositories, GitHub Pages, custom public catalog URLs, individual public plugin URLs and local files are accepted. Catalogs and packages use relative paths, version/ID checks and SHA-256 verification. Updates require an explicit reinstall.
- Combined search merges conservative title/author matches and keeps recording details and acquisition choices separate. On the signed-in emulator, **All Systems Red** appears once with **5 sources**; the dramatized edition remains separate. Covers render correctly.
- Guild has purchase links, USD prices, narrators, series and covers. Deichman has English audiobook metadata, narrator, duration, availability and exact Libby links. These providers handle purchasing/borrowing externally.
- LibriVox resolves complete MP3 chapter sets. Core downloads preserve declared playlist order, re-resolve links on resume and publish all chapters as one audiobook.
- Credentials remain source-scoped. Plugin sessions are bound to cookie domains; migration accepts legacy ABB cookies only at the old exact origin. Viewing an install preview does not touch accounts.

## Repositories and hosting

App: https://github.com/nixolas1/myaudiobooks

All marketplace packages and index together: https://github.com/nixolas1/myaudiobooks-sources

Both repositories are **private**, preserving the user's earlier instruction for GitHub. The source repository contains `marketplace.json`, every plugin under `plugins/`, authoring guides, a checksum validator and CI. The app embeds the same snapshot, so browsing/installing included plugins needs no GitHub login.

**Optional action requiring a visibility decision:** to make this catalog fetchable anonymously by other installations, make the *sources repository only* public, or deploy its contents to a public static host. Do not change the app repository's privacy. No personal data or credentials are in the sources snapshot.

Once the sources repository is public, the app can add either:

- `https://github.com/nixolas1/myaudiobooks-sources`
- `https://raw.githubusercontent.com/nixolas1/myaudiobooks-sources/main/marketplace.json`

Alternatively, enable GitHub Pages from `main` / root and use `https://nixolas1.github.io/myaudiobooks-sources/`. A custom HTTPS host can serve the same files unchanged. Private raw GitHub URLs will fail without authentication; the app deliberately does not ask for a GitHub token.

To refresh the snapshot from the app repository: `python3 scripts/build_marketplace.py`, then `python3 marketplace/validate_catalog.py`. Copy the resulting `marketplace/` contents into the separate sources repository and commit/push. Keep all plugin packages together there. App installs never silently replace user-installed packages; use **Review / reinstall** for updates.

## Verified

- **393 JVM tests passed**, zero failures. The earlier 429 included 36 tests for the now-removed native ABB adapter; the retained and expanded HTML plugin tests cover its behavior.
- **Lint:** zero errors, 54 warnings.
- **9 final device tests passed:** existing navigation/playback/download-flow checks plus bundled install, removal persistence and reinstall.
- **3 opt-in live source tests passed** on the disposable emulator: ABB public search and torrent resolution; Guild/Deichman metadata, decoded covers and exact external actions; LibriVox complete download of *The Jabberwocky of Authors* (12 tracks, 18,922,569 bytes). Android decoded every track and reported positive duration. Live test files were removed afterward.
- Manual signed-in emulator checks: account migration, unchanged 314-book library, five-source merged result, source chooser, marketplace browsing and permissions preview. Preview was cancelled; no new sign-in or purchase was performed.
- Screenshots: [combined search](screenshots/plugin-global-search.png), [marketplace](screenshots/plugin-marketplace.png).

Tests run only on disposable `emulator-5556`. Do not run instrumentation, clear data, or uninstall on signed-in `emulator-5554`.

Opt-in live probes:

```
adb -s emulator-5556 shell am instrument -w \
  -e class app.mybooks.sources.PluginLiveTest -e liveSources true \
  app.mybooks.test/androidx.test.runner.AndroidJUnitRunner
```

## Remaining boundaries

- No input is needed for the delivered plugin/search work. Public catalog hosting remains the optional visibility decision above.
- A Deichman card is required when borrowing inside Libby. Guild purchases and BookFunnel delivery happen with those providers; account imports are not implemented.
- Audible's earlier real-account download denial remains unresolved. This change preserves Audible sign-in and library access; it does not claim to fix that denial. See `provider-verification.md`.
- This adds source metadata and local follow-based ranking, not a full curated recommendation feed or universal edition-matching system.
- No arbitrary JavaScript plugins or signed plugin publisher identities. Unsupported authentication/transport requirements need an explicit runtime extension.
