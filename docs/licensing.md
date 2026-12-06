# Licenses and ownership

## App

The app's own code is licensed under the GNU General Public License v3.0 (GPL-3.0); see [LICENSE.md](../LICENSE.md) and [NOTICE](../NOTICE). The full application source lives in this repository. The Kvekk name, frog artwork and other brand assets are not granted under GPL-3.0; see [TRADEMARKS.md](../TRADEMARKS.md). Third-party libraries, fonts, data and artwork retain their own terms.

This license does not grant rights to audiobook content or provider services. Connecting a service or downloading audio never transfers content rights; recordings stay under their own terms.

A possible paid Play Store edition is exploratory. Commercial rights to contributions and third-party compliance must be reviewed before such a release. See [CONTRIBUTING.md](../CONTRIBUTING.md) for how contribution rights are granted.

## Source plugins

Each plugin manifest is declarative JSON: it names public HTTPS endpoints and maps response fields to book metadata. It executes no code and never grants rights to the provider's API, content, accounts or trademarks.

You choose a license for an independently authored plugin in your own repository. Adapting this repository's material requires compliance with GPL-3.0. Submissions containing third-party code, data or assets must identify their applicable terms; maintainers cannot relicense other people's work. See [creating-addons.md](../marketplace/docs/creating-addons.md) to build one and the plugin submission issue template to propose it.

## Fixtures

Fixture files under `marketplace/fixtures/` are trimmed public API responses retained as small test samples. For Open Library data, [Internet Archive's licensing statement](https://openlibrary.org/developers/licensing) says it asserts no new proprietary rights over the database, while warning that existing rights issues may remain for some contributions or jurisdictions. Only records with IDs, titles and author names are retained; no covers or book text are bundled. This is not a blanket claim that all Open Library material is CC0.
