# Working in marketplace/

Declarative source packages and their catalog. Plugins are JSON data (or HTML selector manifests), never executable code.

- Read [creating addons](docs/creating-addons.md), then the exact runtime reference: [JSON](docs/declarative-plugins.md), [HTML](docs/html-source-plugins.md). The authority is the app's installer (`SourcePackage.parse`, `HtmlSourcePackage.parse`, `Marketplace.parse`).
- A new addon needs no app source change. Start from [templates/community-source](templates/community-source/); an agent prompt is at the end of the creating-addons guide.
- Layout: packages live only in `plugins/*.source.json`; each must be listed in `marketplace.json` with the SHA-256 of its exact bytes, matching `id` and `version`. Change published bytes only with a new `version` and a regenerated checksum.
- Check with `python3 marketplace/validate_catalog.py`. It validates the catalog, checksums and listings only, not manifest contents. For manifest rules and fixture checks run `python3 -I marketplace/templates/community-source/check_addon.py --root marketplace` (a subset of the installer; no network). Neither replaces the app's install Preview.
- Inspect the real API and save trimmed real fixtures before writing a mapping. Never invent fields, capabilities, prices or availability. Keep tests and fixtures in the app repository when changing bundled packages; the bundled snapshot is built with `scripts/build_marketplace.py` from tested examples.
- No credentials, cookies, tokens or personal data in any package, fixture or catalog. JSON packages use no authentication. HTML packages may use the documented form-login flow; other authentication or request features require a separately scoped runtime change.
- No licence grants over third-party content. The app is licensed under GNU GPL v3.0 with trademarks reserved in TRADEMARKS.md; its source repository remains private until Google Play preparation is complete, so do not claim the source repo is already public yet.
- Build, device and release work follows [agent workflow](../docs/development/agent-workflow.md); do not run those from here.
