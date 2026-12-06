# Documentation

Procedures live in the relevant guide; this index only routes. Proposed tooling stays explicitly marked until its command exists and has been verified.

## Active guides & references

| Category | Need | Start here |
|---|---|---|
| Core & Operations | Repo layout, constants, commands & gotchas | [Repo map & commands](development/repo-map.md) |
| Core & Operations | Working safely, building, testing, PRs & delegation | [Agent workflow](development/agent-workflow.md) |
| Core & Operations | Assigning bounded work to a worker | [Worker brief](development/agent-task-template.md) |
| Core & Operations | Simplifying build, install, device test & release | [Tooling priorities](development/tooling-priorities.md) |
| Core & Operations | Current user-facing app behavior | [Project README](../README.md) |
| Design & UI | Canonical native visual system & reference captures | [DESIGN.md](../DESIGN.md) · [Reference provenance](design/reference/README.md) |
| Design & UI | Repeatable design captures & UI critique | [Design capture harness](development/agent-workflow.md#repeatable-design-captures) · [Design critique](development/agent-workflow.md#design-critique-and-visual-verification) |
| Design & UI | Interface direction & listener redesign plan | [Design](development/design.md) · [Listener redesign](development/listener-redesign.md) |
| Distribution | Public APK releases, remote Actions deploy & `kvekk.no` | [Public distribution](development/public-distribution.md) |
| Distribution | Signed releases & phone updates | [Phone updates](development/phone-updates.md) |
| Distribution | Opt-in Google Play internal testing | [Play internal testing](development/play-internal-testing.md) |
| Product & Sources | Implemented features & remaining work | [Implementation status](development/implementation-status.md) |
| Product & Sources | Provider verification scope | [Provider verification](development/provider-verification.md) |
| Product & Sources | Backup, bookmarks, playback settings, support & licenses | [Library care](development/library-care.md) |
| Product & Sources | Personal discovery, follows, series & optional Jev ranking | [Current behavior](development/personal-discovery.md) · [Research](research/2026-10-17-personal-discovery.md) |
| Product & Sources | Kobo account connection & local audio backup | [Kobo setup and limitations](development/kobo-backup.md) |
| Product & Sources | Optional community LitRPG scoring in the book picker | [Series picks](development/series-picks.md) |
| Product & Sources | Source/core boundaries & plugin authoring/hosting | [Source plugin architecture](architecture/source-plugins.md) · [Marketplace guide](../marketplace/README.md) |
| iOS & Roadmap | Native iPhone direction & implementation gaps | [iPhone plan](future-plans/ios-app.md) · [iOS parity backlog](development/ios-parity-backlog.md) |
| iOS & Roadmap | Proposed future features | [Future plans](future-plans/README.md) |

## Historical verification archive

Dated snapshots describing their stated commit or version—not current policy or feature inventories. Record the source commit and environment when adding evidence.

| Snapshot | Evidence |
|---|---|
| 2 December 2026 public release 2026.12.02 | [Public release receipt](development/verification-2026-12-02-public-release.md) |
| 1 December 2026 Libby multi-card and Hoopla Digital | [Libby multi-card & Hoopla verification](development/verification-2026-12-01-libby-multicard-hoopla.md) |
| 26 November weekly document backups and public deployment | [Weekly backup acceptance](development/verification-2026-11-26-weekly-backup.md) · [Public release receipt](development/verification-2026-11-26-public-release.md) |
| 19 November compact recording cards, prices, chapter labels and download progress | [Android recording-card verification](development/verification-2026-11-19-recording-cards.md) |
| 19 November completion, source cards, summaries and saved-book identity | [Android listener verification](development/verification-2026-11-19-listener-fixes.md) |
| 16 November Libro.fm, source order and live purchase refresh | [Integration verification](development/verification-2026-11-16-libro-source-order.md) |
| 16 November recording previews, bookseller recommendations and Downloads actions | [Android verification](development/verification-2026-11-16-recording-extras.md) |
| 14 November simplified Kobo downloads, covers and chapter names | [Current native verification](development/verification-2026-11-14-kobo-downloads.md) |
| 13 November native Kobo/Downpour search, saved-book downloads and screenshot gallery | [Acquisition verification](development/verification-2026-11-13-native-store-acquisition.md) |
| 13 November signed-in Downpour library follow-up (unreleased) | [Scoped live verification](development/verification-2026-11-13-downpour-empty-library.md) |
| 13 November public release 2026.11.13, store catalogs and author-support insight | [Public release verification](development/verification-2026-11-13-public-release.md) |
| 11 November listener discovery and settings branch | [Native verification](development/verification-2026-11-11-listener-discovery-settings.md) |
| 10 November public release 2026.11.10.1 | [Public release verification](development/verification-2026-11-10-public-release.md) |
| 9 November public release 2026.11.09.1 and live Web Analytics | [Public release verification](development/verification-2026-11-09-public-release.md) |
| 9 November public release, listener review and ordinary Libby download/playback | [Review verification](development/verification-2026-11-09-listener-review.md) |
| In-app Libby loans, source redesign and 7 November public release | [7 November verification](development/verification-2026-11-07-libby.md) |
| Compact book details, saved library actions and 6 November public release | [6 November verification](development/verification-2026-11-06-book-details.md) |
| Stable Library shelves, series preservation, night fireflies and 3 November public release | [3 November verification](development/verification-2026-11-03-library-series-artwork.md) |
| Audible format choices, backup wording and source cleanup | [2 November download/copy verification](development/verification-2026-11-02-download-choices-copy.md) |
| Restore audio reconnection, snooze confirmation, compact Sources and website refinements | [2 November verification](development/verification-2026-11-02-restore-snooze-sources.md) |
| Audiobookshelf feature-branch checks and limits | [29 October verification](development/verification-2026-10-29-audiobookshelf.md) |
| 29 October compact EQ, speaker loudness, discovery read actions and media icon | [Verification](development/verification-2026-10-29-listener-refinements.md) |
| 28 October folder import, native Explore topics, speed and real-phone upgrade | [Verification](development/verification-2026-10-28-listener-tools.md) |
| Native iOS follow-up player/discovery/manual-audio checks | [24 October follow-up](../ios/verification-2026-10-24-followup.md) |
| Current bounded native iOS parity checks | [24 October verification](../ios/verification-2026-10-24-parity.md) |
| Discover series read selection checks | [24 October series selection](../ios/verification-2026-10-24-series-read.md) |
| Initial iOS foundation checks and limitations | [23 October verification](../ios/verification-2026-10-23.md) |
| Session efficiency findings and applied rules | [21 October workflow review](development/workflow-review-2026-10-21.md) |
| Goodreads metadata and public shelf endpoint evidence | [21 October 2026 research](research/2026-10-21-goodreads.md) |
| Production readiness, Play policy and plugin distribution assessment | [20 October 2026 audit](research/2026-10-20-production-readiness.md) |
| v0.11.6 compact series shelves and cover actions | [Verification](development/verification-0.11.6.md) |
| v0.11.5 clickable library series headings | [Verification](development/verification-0.11.5.md) |
| v0.11.4 compact library header and navigation | [Verification](development/verification-0.11.4.md) |
| v0.11.3 compact history and contextual returns | [Verification](development/verification-0.11.3.md) |
| v0.11.2 output-specific EQ and permission checks | [Verification](development/verification-0.11.2.md) |
| v0.11.1 actionable timeline and pre-action return checks | [Verification](development/verification-0.11.1.md) |
| v0.11.0 details, series shelves, listening log and OLED checks | [Verification](development/verification-0.11.0.md) |
| v0.10.0 hardening, settings and add-on authoring checks | [Verification](development/verification-0.10.0.md) |
| v0.9.0 series picks, offline catalog and upgrade checks | [Series picks verification](development/verification-0.9.0.md) |
| v0.8.1 player controls, discovery cache and upgrade checks | [UX verification](development/verification-0.8.1.md) |
| v0.8.0 release and in-place emulator upgrade checks | [Release verification](development/verification-0.8.0.md) |
| Sleep and playback-speed bottom-sheet checks | [Player sheets verification](development/verification-2026-10-17-player-sheets.md) |
