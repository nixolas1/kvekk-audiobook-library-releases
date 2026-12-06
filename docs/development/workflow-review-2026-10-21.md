# Session and workflow review — 21 October 2026

The largest avoidable cost was waiting for deployments and repeatedly setting up the same work. Keep the device/data safeguards and meaningful playback tests; reduce polling, context duplication, unnecessary verification and release fragmentation.

## Evidence and limits

Reviewed this chat's local session record through the start of this review, commits `c24e271` through `9eea575`, the v0.11.0–v0.11.6 verification records, current agent guidance and retained local logs. A bounded Claude Code Sonnet audit provided a second view. No CI monitoring was performed for this review.

The session record contains 53 sleep requests totaling 36.0 minutes of **requested** sleep, not measured deployment-only delay; sleeps can end early and some had other purposes. There were 38 tool-call blocks containing `ci-watch.log`, eight containing `gh run watch`, and nine containing a full `cat docs/development/agent-workflow.md`. These are pattern counts, not unique operations or proof that every check ran. Six returned text blocks exceeded 25,000 characters; one broad tool discovery reported 61,984 original tokens before truncation. Image payload sizes were excluded. These measurements are evidence of avoidable work, not a billing estimate.

Seven versioned batches were prepared today. Three consecutive library iterations became v0.11.4, v0.11.5 and v0.11.6. Their local signed Gradle builds took 56, 52 and 56 seconds; their selected Android suites took 35.837, 13.006 and 35.829 seconds. Hosted waits were much longer than these local checks. Later user feedback cannot be predicted: batching applies to work already received or actively delegated, not an indefinite wait for future requests.

## Findings and changes

| Priority | Observed problem | Implemented rule | Expected benefit |
|---|---|---|---|
| 1 | Repeated CI polling and nearly identical progress messages kept the chat occupied. The workflow still demanded monitoring after the user explicitly changed that preference. | Batch received changes; once local checks pass, commit/tag/push an authorized app release and stop. Report **handed off**, not **published/verified**. No watcher, scheduled monitor or background verifier unless requested. | Removes the deployment-wait loop from the active chat. |
| 2 | Small UI follow-ups repeatedly incurred release preparation. Existing release documentation encouraged a post-publication notes edit. | Integrate all known pending work before one version bump and final build. Do not publish a batch with outstanding workers. Use existing generated release notes unless another notes path is explicitly needed. | Fewer builds, versions and publication chores. |
| 3 | Verification scope varied without a decision rule. The 12-test suite for compact shelves included unrelated history behavior. JVM tests also run inside the release script. | Select checks by affected behavior; use existing checks for cosmetic changes; reserve new tests for logic/races. Let the final release script own its JVM/lint gate instead of reflexively running it twice. | Keeps useful evidence while cutting unrelated checks. |
| 4 | Broad discovery dumped tool schemas, and full guidance was reread after minor follow-ups. A broad config search returned a large unrelated instruction string. | Discover tool names first, fetch only required schemas, read bounded sections and summarize logs. Read unchanged guidance once per uninterrupted context; refresh only changed or missing facts. Search config keys structurally or with anchored patterns. | Fewer tokens and less distraction from relevant evidence. |
| 5 | Helpers lived in dated `/tmp` paths; later work copied them and risked stale IDs/versions. Screenshots were copied after Argent cleanup had already removed them. | Keep a compact batch ledger with exact commands, artifacts and ownership. Verify helper inputs before reuse; copy wanted evidence before teardown. Prioritize a reusable QA helper as future tooling, not a claimed existing command. | Fewer setup mistakes and lost evidence. |
| 6 | Repeated waiting, speculative retries and all-context handoffs can exceed the actual task cost. | Give bounded work to Sonnet with explicit owned files and a short result. Keep tiny edits local. After two identical failures, diagnose the cause or escalate the scope instead of repeating the same attempt. | Lower coordination cost and fewer loops. |
| 7 | Tooling proposals incorrectly stated that main pushes trigger builds; the actual workflow is tag/manual only. | Correct the proposal and link current operational rules to their single owner. Add a short Claude entry point rather than copying policy into another agent file. | Prevents future agents acting on stale guidance. |

## What worked and must remain

- One coordinator controlled Gradle, devices and publication; file ownership enabled useful parallel work on details and playback.
- Actual Sonnet work was useful for OLED changes, bounded tests and audits. Tiny clickable-title and shelf edits were appropriately kept local.
- Isolated QA packages preserved the real library. Package/signature/device checks, imported-file protection and immutable tags are not optional cost reductions.
- Real Media3 checks exposed meaningful problems: decoder pause settling, idle-loaded history commands and chapter metadata tied to startup events. These checks earned their cost.
- Visual inspection caught an OLED chip-contrast issue; populated and empty-state checks caught different concerns. A seeded-library check is not proof of an APK upgrade or physical Bluetooth behavior.

## Delegation decisions

Use one bounded Sonnet worker for an independent mechanical edit, fixture, documentation task or focused audit when its work will exceed briefing/review overhead. Give only the relevant context and exact files. Parallelize independent ownership; serialize shared orchestration, Gradle and device work. Keep architecture, ambiguous behavior, data deletion, security and final integration with the coordinator; escalate a worker only with a concrete blocker. A smaller available ChatGPT worker can handle similarly bounded work when appropriate, but model identity must be accurate and current price claims require evidence.

Do not delegate a two-line change just to appear parallel, create an audit per release, or send the whole chat to every worker. Do not treat worker confidence as verification. The Sonnet audit for this report contained useful findings but also unsupported inferences: separate scratch directories do not prove setup was recreated; reports added after a build were not necessarily added after a tag; estimated JVM run counts were not measured. Its suggestion to drop ChatGPT workers contradicted the user's requested mix and was rejected.

Queued user messages are not available to the coordinator until the app delivers them. Steering delivers input during work; it does not itself start another worker. Incorporate delivered additions into the pending batch and delegate only the independent pieces.

## Applied scope and follow-up

This change updates root agent entry points, the canonical workflow, a reusable worker brief, the tooling proposal and the documentation index. It does not change app behavior, signing, Gradle variants, CI triggers or historical verification claims. No APK build/version/tag is needed for this documentation-only change.

Next tooling priority is a guarded QA build/install/test helper using existing Gradle and release functions. It needs explicit device/package checks and useful failure tests before adoption; it is not implemented by this policy change. Avoid a broad new orchestration framework.

For the next few batches, record only: source/batch, selected checks and timings, repeated failures and causes, worker scope/result, and deployment handoff. Success means fewer duplicate operations and no loss of relevant verification. No promised percentage or monetary saving is justified by the available data.
