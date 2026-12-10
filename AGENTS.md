# Working in Kvekk

Native Android: Kotlin, Compose, Room, Media3. Current package, SDK and version values live in `app/build.gradle.kts`.

## Start here

- Inspect `git status`; preserve unrelated changes and emulator data. Before substantive work, create or select a task branch and enable `.githooks` with `git config core.hooksPath .githooks`. Never commit or push directly to `main` as an agent.
- Read [repo map & commands](docs/development/repo-map.md) first for constants, verified paths and copy-paste commands. Only read [README.md](README.md) when you need user-facing feature wording; use [docs/README.md](docs/README.md) to browse topic guides.
- Read the relevant section of [agent workflow](docs/development/agent-workflow.md) before builds, device work, source changes, delegation or releases. It owns detailed procedures and session lessons.
- Optimize the listener journey: browse → compare → download → play. Follow the canonical [product philosophy](DESIGN.md#product-philosophy) for native flows, discovery and source management. For UI work start with [DESIGN.md](DESIGN.md) and the workflow’s skill routing; inspect both fresh-install and existing-library behavior when affected.

## Fast lookup

| Need | Single home |
|---|---|
| Where files, constants & commands live | [Repo map & commands](docs/development/repo-map.md) |
| Rules, builds, UI critique, delegation & PRs | [Agent workflow](docs/development/agent-workflow.md) |
| Deploy public APK + `kvekk.no` website | [Public distribution](docs/development/public-distribution.md) |
| UI design system & product philosophy | [DESIGN.md](DESIGN.md) |
| iOS scope & parity (Android remains primary) | [iOS plan](docs/future-plans/ios-app.md) · [Parity backlog](docs/development/ios-parity-backlog.md) |
| Standalone source add-ons (no Android edits) | [Marketplace agent instructions](marketplace/AGENTS.md) |

## Invariants

- Never uninstall or clear the real `app.mybooks` (or `no.nixo.kvekk`) installation to fix a signature mismatch. Use a disposable device or isolated QA package for instrumentation; ordinary connected tests can replace/remove the app.
- Verify device serial, APK package and signing identity before installing. Preserve user books, accounts and folder grants.
- Source-specific price, size, narrator and encoding belong to that recording; metadata enrichment must not invent or transfer those facts across offers.
- Keep signing material and account secrets outside Git and tool output. Published tags and APKs are immutable; a binary fix needs a new version.
- One designated worker owns builds, device interaction and publication. Do not run competing Gradle builds or edit sources during a release build.

## Verification and handoff

Batch all received, ongoing changes before a single authorized app release. A Kvekk “deploy” means the signed public Android release, anonymous verification, then the production website with matching version/links and a contextual screenshot. Default to the local [saved pipeline](docs/development/public-distribution.md#saved-deployment-pipeline) (`python3 scripts/deploy.py`) on a real local machine with local signing credentials; use [remote GitHub Actions deployment](docs/development/public-distribution.md#remote-github-actions-deployment) (`.github/workflows/deploy.yml`) on cloud/server environments without local signing keys, or whenever the user explicitly asks to `deploy ci` (for example to close their Mac while CI finishes). Existing explicit deployment authorization covers these steps. For a CI-only request, stop after successful tag push. Do not monitor private CI unless requested. Documentation-only work needs no APK version or release.

Agents stop on their task branch or draft PR until the user explicitly requests merging that work into `main`. Standing exception: release PRs titled `Release Kvekk <version>` merge automatically once their required checks pass, without a per-merge request; see [pull requests and landing](docs/development/agent-workflow.md#pull-requests-and-landing).

For UI work, complete the [design critique and visual verification](docs/development/agent-workflow.md#design-critique-and-visual-verification), including concrete layout/interaction recommendations and a recheck of adopted changes.

Use the change-to-check matrix in the workflow, report actual results and limitations, and identify the commit/artifact tested. A callback firing does not prove playback; injected text does not prove the Mac keyboard works.

The primary agent coordinates and delegates all implementation, testing and documentation work to bounded workers. One designated worker owns builds, devices and publication; if the active harness only exposes read-only subagents or uses a plan/execute split, delegate research/review where supported and perform bounded edits/sequential builds in the active turn while respecting single-owner build/device boundaries; see the [delegation workflow](docs/development/agent-workflow.md#delegation-and-handoff).

Keep reads bounded and avoid rereading unchanged files. Save verbose logs and temporary worker briefs under a task-specific scratch directory; show concise results and actionable failures. When the active harness supports GPT-6.1 Sol (`gpt-6.1-sol`), use it for every subagent rather than substituting Sonnet or another model; when running in a Gemini/Antigravity harness where Sol is unavailable, use native Gemini subagents with the same bounded briefs. Delegate suitable well-defined subtasks following the [delegation workflow](docs/development/agent-workflow.md#delegation-and-handoff).

## Documentation ownership

Each topic has one home; link to it rather than copying its instructions. Keep this file short. Procedures belong in the workflow or the existing area guide, dated evidence records the tested commit, and proposed tooling belongs in [tooling priorities](docs/development/tooling-priorities.md). Versions come from Gradle; do not refresh a verification date without rerunning its checks. Never create `.md` files (verification reports, audits, plans, or notes) in `ios/` root; keep iOS docs under `docs/` and report routine verification results in PRs or chat.
