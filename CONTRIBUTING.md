# Contributing

## Add a source without changing the app

The common contribution is a **source addon**: a JSON manifest in your own public repository that users add to Kvekk by URL. It needs no Android code and no change to this repository.

- Guide, limits and an agent prompt: [creating addons](marketplace/docs/creating-addons.md)
- Copyable starting point: [templates/community-source](marketplace/templates/community-source/) (all `example.org`/`replace-me` values are placeholders)
- Runtime reference: [JSON](marketplace/docs/declarative-plugins.md), [HTML](marketplace/docs/html-source-plugins.md)
- Agents working in a copied template read its `AGENTS.md`; agents working in `marketplace/` read [marketplace/AGENTS.md](marketplace/AGENTS.md).

JSON add-ons support unauthenticated GET requests. The HTML runtime also supports its documented form-login flow and scoped cookies. Other authentication (such as API keys or OAuth), arbitrary headers/POST requests, pagination, regexes or new acquisition types need a runtime change. Open a request describing the source and the missing runtime feature rather than working around the limit.

## Changing the app

Kvekk is a native Android app (Kotlin, Compose, Room, Media3) licensed under the **GNU General Public License v3.0 (GPL-3.0)** (see [LICENSE.md](LICENSE.md)), with brand names and artwork reserved under [TRADEMARKS.md](TRADEMARKS.md). The source repository is remaining private until Google Play release preparation is complete, after which it will open publicly alongside a standard pull-request workflow. Do not assume outside pull requests can be submitted until the repository opens publicly.

### Contributor License Agreement (Inbound License)

To keep Kvekk sustainable across all platforms and distribution channels—including Google Play, future Apple App Store releases, and optional Pro/supporter features—all code, documentation, and asset contributions submitted to this project are subject to the following inbound license:

By submitting a pull request, patch, or other contribution to Kvekk, you affirm that you have the legal right to submit it, and you grant the project maintainer a perpetual, worldwide, non-exclusive, no-charge, royalty-free, irrevocable copyright and patent license to reproduce, prepare derivative works of, publicly display, publicly perform, sublicense, and distribute your contribution under both **GPL-3.0** and any future commercial or App Store terms chosen for official Kvekk distributions. You retain full ownership of your original contribution.

For those who already have access, [AGENTS.md](AGENTS.md) and the [agent workflow](docs/development/agent-workflow.md) cover build, device-safety, verification and release rules. In short: never uninstall or clear a real `no.nixo.kvekk` or former `app.mybooks` install, keep secrets out of Git, report actual test results, and treat published tags and APKs as immutable.

## Report a problem or suggest a feature

Use the [public feedback repository](https://github.com/nixolas1/kvekk-audiobook-library-releases/issues) (or Profile → About & Help → GitHub Issues) for bugs and concrete improvements. Include the app version, phone/Android version, what happened, expected behavior and the actions leading to it. Source and audio-output details help when relevant.

### General feedback and questions

Casual impressions and questions do not need a formal bug report. Describe what you were trying to do, what felt awkward and what would help; a screenshot is optional. Use the same public feedback repository.

Review diagnostics and screenshots before sharing. Never post passwords, cookies, API keys, books or audio files, library backups, recovery archives or private download URLs. About & Help provides a diagnostics preview. The app’s privacy information lives in About & Help; website data handling is described separately on the [website privacy page](https://kvekk-site.vercel.app/privacy/).

For an app-compiled provider protocol that exceeds the manifest limits, start with the [native source extension guide](docs/architecture/source-plugins.md#native-source-extensions). It owns capability registration, scoped authenticated transport, recording identity/lifecycle and fixture-proof requirements. Keep provider-specific behavior in its adapter/composition; do not grow source-ID checks throughout shared UI, downloads or playback. A native adapter is shipped app code, not executable code that users can install through a marketplace manifest.

For a code change, explain the listener problem, keep the change focused, add a regression check where meaningful, and report the commands and results in the pull request. The [pull request template](.github/pull_request_template.md) keeps the objective, reasoning, evidence and limits brief; use N/A with a reason or remove conditional items that do not apply. New add-ons can stay in their own repositories; inclusion in the bundled catalog is optional and reviewed separately.

## Content and licences

Addons discover and link to content; they must not redistribute it. Publishing a manifest grants no rights to a provider's content, API or marks. Follow each provider's terms. Never commit credentials, cookies, tokens or personal data.
