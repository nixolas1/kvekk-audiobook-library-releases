# Repository skills

## UI Unslop

[Unslop](unslop/SKILL.md) by Damir Sokolovsky ([@heydamir](https://x.com/heydamir)) is installed unchanged from [heydamir/unslop](https://github.com/heydamir/unslop/tree/a6f121eee5f29c2f74976b75456feae8b66afb3a/skills/unslop), commit `a6f121eee5f29c2f74976b75456feae8b66afb3a`, under CC BY 4.0. Its attribution remains in the upstream skill. Installed with the system skill-installer helper:

```sh
python3 ~/.codex/skills/.system/skill-installer/scripts/install-skill-from-github.py --repo heydamir/unslop --path skills/unslop --ref a6f121eee5f29c2f74976b75456feae8b66afb3a --dest ~/project/myaudiobooks/.agents/skills
```

The helper refuses an existing destination. Review upstream changes before replacing this pinned copy. The skill is available on the next turn after installation.

This is the repository's UI Unslop skill. The separately installed `pstack-plugin:unslop` edits prose; name the intended skill explicitly when the distinction matters.

Unslop supplies a targeted checklist for repetitive decoration, spacing, icons and copy. Impeccable supplies the broader native design workflow and context. Their combined routing and verification limits live in the [agent workflow](../../docs/development/agent-workflow.md#design-critique-and-visual-verification). The web token and hero recommendations are not Kvekk's native design system.

The website can use the web audit and helpers with its existing brand and page decisions. Native Android token constraints apply to the app, while website changes follow the website's own source and visual context.

The included `scripts/snapshot.mjs` and `scripts/story.mjs` are optional web helpers, not installation hooks or Android verification tools. Both require Playwright; story rendering also requires ffmpeg. Snapshot writes HTML and a screenshot from a URL. Story serves supplied HTML on localhost, replaces the adjacent `.story-frames` directory, writes the requested video and removes those frames. Run story work in a task-owned scratch directory. Installing this skill alone does not install these dependencies or run either script. The website now has pinned local helper dependencies and wrappers; see [website helper setup](../../website/README.md#ui-unslop-web-helpers) and its actual smoke-test evidence.

Existing local Argent skill directories remain ignored. Only these pinned skills and this provenance file are tracked here.

## Feature Audit

[Feature Audit](feature-audit/SKILL.md) is Kvekk's repository-owned post-implementation UI and logic verification pass. Run it on changed user-facing flows before finalizing a feature batch, marking a PR ready to merge, or cutting a release; its checklist lives solely in `SKILL.md` and is routed from the [agent workflow](../../docs/development/agent-workflow.md#builds-and-verification).
