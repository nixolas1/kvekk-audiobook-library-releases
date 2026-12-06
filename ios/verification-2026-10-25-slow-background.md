# Slow native transfer progress — 0.4.14 (20)

Native continued-task progress previously rounded actual wanted bytes into 8,000 network units. For a 1.51GB recording, useful 16KiB blocks could therefore leave system progress unchanged. The same byte-scale denominator now applies from admission through payload and finishing; a quarter of the selected-byte budget remains reserved for real validation/attachment milestones. Repeated idle polls do not advance progress.

The affected 48-case gate passed 47 cases with one established simulator file-protection capability skip. The new large/slow fixture asserts each 16KiB block advances an admitted task, idle updates stay unchanged, expiration waits for checkpoint completion and does not silently restart. Initial failures were caused by omitted peerHints in the new mock metadata; restoring that required fixture input retained every progress/expiry assertion.

A real native engine received original audio from a controlled loopback peer at one 16KiB block per five seconds. At the timed 60s pause, its checkpoint was 2,250 bytes and its cumulative received counter 180,224. A new session immediately rechecked 172,620 selected bytes, then reached 352,844/352,844 verified bytes in 58.706s. The final file SHA-256 matches the original. The cumulative received counter was 360,448 including piece boundaries; server attempted writes were not interpreted as received bytes or redownload proof.

[Checks](verification-assets/2026-10-25/slow-background/checks.json), [runtime receipt](verification-assets/2026-10-25/slow-background/runtime.json), [before pause](verification-assets/2026-10-25/slow-background/slow-before-pause.log), [after resume](verification-assets/2026-10-25/slow-background/slow-after-resume.log).

The real-engine gate invokes native pause/resume directly; scheduler expiration is separately injected in Store tests. Physical continued-task admission and uninterrupted screen-lock operation were not verified. The OS may still expire work with no useful progress; this change adds neither fake progress nor keepalive audio, and does not establish the exact cause of the user's phone failure.

Artifact: source `4b990b4926b3f451870add0326e041695df78165`, signed optimized Release IPA 12,551,896 bytes, SHA-256 `276eb31732337e1e25f8e2660be02d41781f929943919ded4e755e13bf18d882`. Strict signature, registered-device profile, icon, monolithic executable and final version/background modes verified. [Artifact receipt](verification-assets/2026-10-25/slow-background/artifact.json).

Delivery: anonymous page, manifest, icon, complete IPA and range checks passed before the installer link was sent. [Transport receipt](verification-assets/2026-10-25/slow-background/anonymous-install-transport.json) and [GitHub publication](verification-assets/2026-10-25/slow-background/publication.json) preserve artifact identity without the temporary capability URL. User installation awaits confirmation.
