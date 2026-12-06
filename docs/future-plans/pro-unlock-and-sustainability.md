# Kvekk Pro Unlock & Sustainability Plan

Proposal for sustainable funding once Kvekk launches publicly on Google Play (and later the Apple App Store), without harming the core **"Gather all your audiobook sources in one app"** experience. This is a planning document, not a shipped feature.

## Core Free Philosophy

Everything needed to browse, connect core sources, download/import audiobooks, and listen comfortably remains **free with no ads and no tracking**:
- Unlimited local SAF folder listening, chapter navigation, speed control, sleep timer, bookmarks, and Android Auto
- Built-in Play-compliant sources (LibriVox, Open Library, Libby lookup/handoff, 1 Audiobookshelf/OPDS server, etc.)
- Manual library backup export & restore

## Planned One-Time "Kvekk Pro" Unlock (Play Billing)

Audiobook listeners strongly prefer a fair one-time purchase (e.g. ~$5–$8 USD) over subscriptions for an offline-capable player:
- **Per-output audio profiles:** Save EQ, pitch, and L/R balance per Bluetooth device / wired / USB output
- **Sleep Mode EQ** and advanced dynamic pause-duration rewind presets
- **Offline cover background cutout editor** + extra themes & automatic OLED night mode
- **365-day Listening Insights** & detailed session stats
- **Scheduled automatic weekly backups**
- **Unlimited self-hosted / OPDS / remote addon connections** (1 server free)
- **Series release calendar & reminders**

*(Optionally paired with a voluntary Supporter tip jar / cosmetic pond & frog unlocks via Play Billing in-app, and GitHub Sponsors / ethical website links strictly outside the Play app.)*

## Phase 2: Optional Cloud Sync Subscription (Android ↔ iOS)

Once the native iPhone app ships, offer an optional low-cost subscription covering actual cloud sync infrastructure (encrypted listening positions, bookmarks, shelves, and release alerts synced across devices without needing to self-host Audiobookshelf).

## Commercial Licensing Prerequisite

Before launching any paid/monetized Play Store release, audit all third-party/upstream terms—specifically **AudiobookDB** (currently documented as personal/noncommercial use in `AudiobookDbSource.kt`), either securing commercial permission or swapping/gating it to a commercially clear metadata provider.
