# Shared player artwork — 0.4.13 (19)

Library, player and system Now Playing metadata now share one bounded cached image loader. The former player used an independent ephemeral image request, so it could show a placeholder despite a cached Library image. Shared requests retain HTTPS/redirect checks, byte/pixel limits and cancellation. Metadata refresh keys include author/cover changes without restarting audio.

Nine focused checks passed: four cache, URL-change, noncooperative cancellation and URL-policy cases plus five existing player presentation cases. The initial cache fixture assumed point size equaled pixel size; its renderer now explicitly uses scale1, preserving assertions.

Actual normal-text isolated QA [Library](verification-assets/2026-10-25/player-artwork/library-known-cover.png) and [paused player](verification-assets/2026-10-25/player-artwork/player-known-cover.png) show the same public-domain Jabberwocky image. This image is presentation test data over original audio, not a claim that the fixture audio is that recording. [Checks](verification-assets/2026-10-25/player-artwork/checks.json) and [fixture boundary](verification-assets/2026-10-25/player-artwork/fixture.json).

Cache survival under failed networking and changed-URL refresh are injected loader tests, not a physical offline phone check. The actual Faebound cover URL was unavailable; its exact phone failure was not independently reproduced. No audio engine, physical installation or VoiceOver speech was tested.

Artifact: source `fd1a6aee5ebe62d25bc48310ee6cfb4907b5e4f0`, signed optimized Release IPA 12,550,732 bytes, SHA-256 `3e1e096c12515788ec058f388eb037752694adadf6f2f4629705a22f1e205838`. Strict signature, registered-device profile, icon, monolithic executable and version/background modes verified. [Artifact receipt](verification-assets/2026-10-25/player-artwork/artifact.json).

Delivery: anonymous page, manifest, icon, complete IPA and range checks passed before the installer link was sent. [Transport receipt](verification-assets/2026-10-25/player-artwork/anonymous-install-transport.json) and [GitHub publication](verification-assets/2026-10-25/player-artwork/publication.json) preserve exact artifact identity without the temporary capability URL. User installation awaits confirmation.
