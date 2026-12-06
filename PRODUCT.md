# Kvekk

<!-- impeccable:product-schema 1 -->

## Platform

adaptive

Android is primary. Android and iPhone use native screens and follow their own platform conventions. The [iPhone plan](docs/future-plans/ios-app.md) owns iOS scope; the [parity backlog](docs/development/ios-parity-backlog.md) tracks implementation differences.

## Users

Personal audiobook listeners who want to find books they like, compare available recordings, and keep listening in their own way. Support each listener’s interests, library, series, and discovery habits rather than forcing one discovery method.

## Product Purpose

Make the journey from finding an appealing book to listening straightforward: browse → compare → download → play. Success means listeners can find something they want, understand the available recording, and reliably resume it.

## Positioning

A personal-first audiobook library and player combining local audio with discovery and acquisition through installed sources. Local storage and listening do not require a backend of the listener’s own. Sources discover and resolve content; the app owns transfers, library storage, and playback.

## Operating Context

Listeners browse personal recommendations, authors, series, topics, and source catalogs; compare recordings; save audio to their device; and listen in the foreground or background. Existing libraries, listening progress, accounts, and storage access must survive ordinary updates. The [README](README.md) owns the current feature inventory.

## Capabilities and Constraints

- Keep source-specific recording facts truthful: size, encoding, narrator, price, and availability can differ between offers. Unknown facts remain unknown.
- Downloaded audio should attach to the existing saved book and lead directly to Play. Deleting downloaded audio and removing a library entry are distinct actions.
- Preserve listening history and imported originals when deleting managed downloads.
- Native screen quality and performance are product requirements. Android behavior is primary; native iOS parity is tracked explicitly rather than assumed.
- Provider support and verification have limits. Use the [provider verification guide](docs/development/provider-verification.md) for evidence rather than implying every provider or account works.

The [agent workflow](docs/development/agent-workflow.md) owns development, verification, device safety, and release procedures.

## Brand Commitments

The short product name is **Kvekk**; the full name is **Kvekk Audiobook Library**. Keep existing Android/iOS application identifiers, repository URLs, source-install links and backup contracts stable. The angular K is the shared brand mark. The Android Profile tab currently uses the frog artwork. It should be simple yet powerful, with high quality, performant native screens. Use plain listener-facing language. The root [DESIGN.md](DESIGN.md) remains the authority for visual identity; this product record does not replace it.

## Evidence on Hand

The repository contains working native implementations, local fixtures, and dated verification reports linked from the [documentation index](docs/README.md). Reports establish only their stated artifact and environment; do not turn them into broader playback, provider, or release claims.

## Product Principles

1. Help listeners find books they personally like, through several useful paths.
2. Make frequent listening actions simple while keeping powerful controls available when needed.
3. Treat native behavior, responsiveness, and reliable playback as part of quality.
4. Preserve the listener’s library and distinguish factual recording differences.
5. Keep discovery, comparison, downloading, and playback connected.
