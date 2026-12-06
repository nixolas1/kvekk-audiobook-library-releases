# AudiobookBay source

AudiobookBay now runs exclusively as the installable `declarative-html` plugin in `examples/sources/audiobookbay.source.json`. The native adapter was removed in version 0.5.0.

See [HTML runtime and authentication](html-source-plugins.md), [source architecture](../architecture/source-plugins.md), and [marketplace verification/handoff](plugin-marketplace-handoff.md).

The source ID (`audiobookbay`), book paths and encrypted session key remain stable. The app migrates a legacy verified session only for its exact former origin, then binds it to its cookie hosts. Users do not need to sign in again for the migration if their session remains valid.

Search is public. Optional form sign-in verifies the protected member page; passwords are not saved. CSS extraction, login form handling, cookie scoping and infohash/magnet resolution are configured by the plugin and executed by the generic runtime. Core handles native torrent or TorBox downloads and ordinary audio files in the selected folder.

Regression coverage lives in `app/src/test/java/app/mybooks/sources/plugins/html/`; the same runtime is also tested against a differently shaped synthetic provider.

## Native iOS

The generic iOS HTML runtime accepts the unchanged [bundled manifest](../../marketplace/plugins/audiobookbay.source.json). Public search and recording details resolve a torrent identity; the separate native torrent queue loads metadata, asks which audio files to download, verifies pieces and decodes audio before attaching it to the selected recording. A result or resolved magnet is not downloaded audio. See the [native guide](../../ios/README.md) for the listener route and [dated evidence](../../ios/verification-2026-10-23-parity.md) for tested artifacts and checks.

Provider magnets are rebuilt from the normalized info hash, bounded display name and validated trackers. Webseeds, alternative-source URLs, direct-peer hints and other page parameters are not forwarded. Final detail URLs must identify the requested recording; same-site redirects to another book are refused. Canonical slash/encoding equivalence is compared without rewriting stored book IDs.

Optional sign-in uses the provider's actual form in an ephemeral native browser. Top-level navigation stays on declared source hosts; ordinary HTTPS resources and child frames may come from third parties inside that browser. Only approved cookie-host cookies enter an independent protected-page check. Only confirmed sessions are saved in Keychain; passwords and third-party browser cookies are not persisted by the app or backed up. Origin/authentication changes invalidate the session boundary. Cancelled or failed replacement preserves the prior verified account; sign-out keeps library books and audio.

Native verification deliberately declines ambiguous pages: explicit login forms/redirects mean anonymous, challenges are inconclusive, and an unknown password-only form remains inconclusive even beside “Log out.” This is stricter than Android's positive-navigation exception for some change-password pages. Absence of a login form alone never confirms authentication.

Live public parsing and the controlled original-audio source→torrent→playback journey have separate evidence. Neither proves real ABB account acceptance, arbitrary recordings or physical iPhone behavior; those remain untested. No arbitrary protected recording was downloaded for verification.
