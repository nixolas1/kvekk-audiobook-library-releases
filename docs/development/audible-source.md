# Audible source

`app.mybooks.sources.audible` provides public catalog search, authenticated library sync and protected audio acquisition. Owned entries resolve to `AcquisitionPlan.Ready` with an opaque `audible:<ASIN>` reference; public catalog entries open the Audible product page. Discover maps a catalog ASIN to the saved owned entry when available.

The Kotlin implementation uses protocol facts from [mkb79/Audible](https://github.com/mkb79/Audible) (AGPL-3.0), [AudibleApi](https://github.com/rmcrackan/AudibleApi) ([AGPL-3.0](https://github.com/rmcrackan/AudibleApi/blob/master/LICENSE)) and [LibriSync](https://github.com/Promises/LibriSync) (GPL-3.0). Their application code is not included. See the [October 17 investigation](../research/2026-10-17-audible-librisync.md) for commits, current live results and limitations.

## Storefronts

Android offers all 11 distinct Audible storefronts: United States, United Kingdom, Germany, Canada, Brazil, France, Italy, Spain, Australia, India and Japan. Choose the store where the account's books were purchased. Countries that share a storefront use that store rather than a separate regional sign-in.

The storefront list follows [Audible's country selector](https://www.audible.com/ep/country-selector?ipRedirectOverride=true). Domain suffixes, country codes and marketplace IDs follow the [mkb79/Audible locale table](https://github.com/mkb79/Audible/blob/master/src/audible/localization.py). Each entry supplies its Amazon sign-in and registration domain, Audible callback and API domain, marketplace ID and device language. Existing US, UK and German account IDs remain unchanged.

The sign-in picker already scrolls and reads this same list. Catalog, library, metadata, licensing, token refresh and sign-out derive their host from the selected or restored account's storefront. A storefront being selectable does not establish successful live sign-in or downloads for every region.

## Sign-in and device profiles

The app asks users only to choose their Audible store. New sign-ins default to the Android method that resolved the tested account's download denial. **Trouble signing in? → Use alternate sign-in** selects the iPhone method without exposing device-profile terminology. Existing saved registrations keep their original identity; opening or cancelling the dialog never replaces them. The default does not guarantee downloads for every account/title.

`beginLogin(marketId, profile)` creates a single-use in-memory PKCE session. The password and MFA code are entered only on Amazon's page. `completeLogin(callbackUrl)` validates the exact callback host/path, HTTPS/default port, absence of userinfo and exactly one non-empty authorization code, then registers the device. The verifier is never persisted.

| | Alternate (iPhone) | Default (Android) |
|---|---|---|
| Device type | A2CZJZGLK2JJVM | A10KISP2GWF0E4 |
| Serial | 16 random bytes / 32 uppercase hex | 10 random bytes / 20 lowercase hex |
| Login host | www.amazon.<market> | www.amazon.<market> |
| Callback host | www.amazon.<market> | www.audible.<market> |
| App version | 3.56.2 | 2090263407 |
| Registration | iPhone device fields | Android metadata, DeviceLegacy, global authentication, encrypted FRC |

The Android profile follows AudibleApi PR 84, using the handset's Build metadata. FRC contains local device/network properties and is gzip/AES-CBC encoded with a PBKDF2-derived key and HMAC. The sign-in WebView does not seed additional cookies; upstream's external-browser flow also omits them. Real account sign-in and a complete download were verified on October 17.

Registration uses `POST api.amazon.<market>/auth/register` and stores returned ADP token, device RSA key, bearer/refresh tokens, serial, customer ID and device type under encrypted `audible.registration.v1`. It retains the returned device type, with the sent type as a fallback.

Reconnect preserves the existing registration if sign-in fails. After successfully storing its replacement, it best-effort deregisters only the superseded device (`deregister_all_existing_accounts=false`). Refreshing that old token for cleanup cannot overwrite the new stored registration. Sign-out also deregisters only the current device, then removes local credentials. These operations never delete library records or downloaded files.

Token refresh uses the saved profile's app name/version. Library and licence calls use ADP RSA-SHA256 signing of `METHOD\nPATH?QUERY\nDATE\nBODY\nADP_TOKEN`; an expired bearer does not prevent those signed calls. Both PKCS#1 and PKCS#8 private keys are accepted. No tokens, licence bodies, activation bytes or signed audio URLs belong in logs.

## Download flow

`requestDownload(asin)` serializes licence resolution and returns `AudibleDownload`:

- AAXC: URL + 32-hex per-book key and IV; activation is null.
- AAX: URL + 8-hex account activation; key/IV are empty.

The standard iPhone request preserves the audible-cli body and headers. The Android profile uses Libation's `supported_media_features`, `tenant_id`, AAC-LC/Adrm body with ADP authentication; it never sends the iPhone identity headers.

AAXC requires `content_license.status_code=Granted` and a matching ASIN. The voucher uses SHA-256(deviceType + serial + customerId + ASIN), split into a 16-byte AES key and IV; the resulting per-book key and IV are validated before use. All URLs must be HTTPS DNS hosts, default port, no userinfo or fragment.

Only `CustomerThrottled` triggers `AudibleAax`. An encrypted `audible.aax-cooldown.v1` record binds a one-hour modern-licence cooldown to the device serial. During that window subsequent downloads try the separately authenticated AAX service first. If it cannot serve a different title, that title gets one standard licence attempt; an already throttled title does not repeat the standard request. Unreadable optional cooldown state cannot invalidate the saved registration. Other ownership/eligibility denials, HTTP errors and malformed vouchers are not retried as AAX.

AAX steps:

1. Signed library lookup for the exact ASIN and advertised codecs.
2. Signed CDE request to `cde-ta-g7g.amazon.com/FionaCDEServiceEngine/FSDownloadContent`, redirects disabled.
3. Validate the returned CDS URL; localize the exact hostname for the current market. An unsigned ordinary GET verifies audio content type and the MP4 `ftyp` header. Redirects are bounded and never carry account headers. No ranged preflight: CDS can reject Range requests.
4. Signed `www.audible.com/license/token` request; require the activation MIME type and a bounded blob. Read the little-endian activation value at `length - 0x238`.
5. Return transient acquisition details to the core. The core stores them encrypted temporarily, downloads and converts entirely on the phone, fully decodes the result, and then publishes a normal M4B to the selected folder.

See [conversion](audible-conversion.md). Legacy storage names (`AAXC`, `transfer.aaxc.*`, `protected.aaxc`) remain internally for resume compatibility; the UI labels both formats **Audible**.

## Native protected audio

Book details show separate **Download HQ** and **Download M4B** choices with their reported sizes (or an explicit unavailable size), ordered by the preference below. Each new explicit choice persists with its job across retries/resume; a conflicting queued format must finish or be cancelled before switching. HQ remains protected inside Kvekk, while M4B is converted for export. Preparation appears immediately. An AAXC **Download M4B** is playable as soon as its encrypted file is complete: the library takes it as an app-private `audible-encrypted:` track, the converting Downloads row offers **Start listening** or **Continue listening**, and FFmpeg conversion and validation continue in the background. The converted M4B then replaces the temporary track in one library transaction; a player holding the temporary track swaps to the converted file at its live position, after which the encrypted staging and its key are removed. Classic AAX still needs FFmpeg's key derivation before playback, and HQ exposes no Play before its complete validation gate. See [current batch evidence](verification-2026-11-02-download-choices-copy.md).

**Enhanced Audible audio** in Profile → Downloads is off by default. Enabling it lets new Android downloads try a provider-authorized Widevine/xHE-AAC representation before portable AAXC/AAX. The listener-facing description states that it is saved in this app and cannot be exported or cast. This changes storage/portability only for newly accepted native packages; existing M4Bs and legacy partial/conversion jobs are preserved. Turning it off does not strand completed or pending native jobs.

The current native route requires Android 10+, Widevine and a platform xHE decoder. It accepts a bounded static DASH manifest with one complete progressive encrypted audio file and verifies actual decoded AAC object type 42 at 32 kHz or above. For legacy preference-driven jobs, segmented/live/ambiguous layouts, unsupported codecs or unavailable offline grants use the existing portable path once. An explicit HQ choice reports unavailability instead of silently changing to M4B. Authorization failures, entitlement denials, rate limits and cancellation stop rather than bypassing provider policy. A compatible representation is not guaranteed for any title or account.

Ciphertext remains in app-private storage; Android MediaDrm retains decryption inside the platform and only an encrypted opaque offline handle is persisted. Neither raw content keys nor a plaintext M4B are produced. Readiness requires a complete download, durable grant and actual secure decoder output. Account/recording identity binds resumed ranges and cached grants. Pause keeps pending ciphertext/grants; explicit cancellation/removal cleans that job's private package. Chapters, size and duration survive transfer-to-library restart. Native media is rejected both when starting Cast and when loading a protected book into an existing Cast session.

Native device provisioning follows the current Media3 JSON POST contract: `signedRequest` is in an escaped JSON body, preserving the CDM-provided endpoint/query. Unsigned media/provisioning HTTP 401/403 does not establish that the Audible sign-in expired: errors identify manifest, file or device setup and retain the numeric HTTP status without exposing response bodies, signed URLs or challenges. A media-link failure suggests Retry to request a fresh link; repeated reauthentication is not a general repair. Local request timeouts are visible retryable failures, while user pause/cancellation remains cancellation and keeps resumable data.

Healthy offline playback and paused startup restoration do not renew over the network. If protected playback access expires, open Player settings → **Renew offline access**. Renewal is explicit, preserves the selected book/position, replaces the opaque handle transactionally and leaves playback paused. The provider may deny renewal; failure preserves the saved book and listening data.

The format/protocol rationale comes from [Libation’s format notes](https://github.com/rmcrackan/Libation/blob/master/docs/features/audio-file-formats.md), the primary [AudibleApi download implementation](https://github.com/rmcrackan/AudibleApi/blob/master/AudibleApi/Api.Download.cs) and [DRM response model](https://github.com/rmcrackan/AudibleApi/blob/master/AudibleApi.Common/DrmLicenseDtov10.cs), together with [Android Media3 DRM support](https://developer.android.com/media/media3/exoplayer/drm). These are implementation references, not an official Audible compatibility or entitlement guarantee. No upstream application/decryption implementation is embedded.

On October 26, 2026, the user reported that the enhanced download of **Portal to Nova Roma: Empire** succeeded and sounded better on Android 0.12.21. This is a user-reported functional and listening result for that title/account/device, not a blinded comparison or a new measured spectrum/codec test. Other titles, accounts and devices, and successful license renewal remain unverified. Earlier local checks separately established public Widevine AAC-LC offline restoration and clear xHE playback through the production renderer; they do not replace those live-provider boundaries. See the [dated follow-up](verification-2026-10-26-audio.md#user-reported-empire-success--01222-code-53), including the historical renewal-policy failures.

## Supported markets and limits

US (`com`), UK (`co.uk`), Germany (`de`). API/sign-in hosts are derived only from this fixed table. API responses and activation blobs are bounded; automatic account-bearing redirects are disabled.

The legacy service does not cover every title the library API lists. It can return an error page behind HTTP 200, which must never be treated as downloaded audio. Switching sign-in methods needs a new user sign-in; changing a flag on an existing registration cannot convert its profile. Neither the fallback nor a new registration guarantees acceptance for every title/account.


## Native iOS account adapter

The native implementation is [Accounts/Audible](../../ios/MyAudiobooks/Accounts/Audible), with Keychain storage under [Accounts](../../ios/MyAudiobooks/Accounts) and hosted sign-in/library views under [UI/Accounts](../../ios/MyAudiobooks/UI/Accounts). It is an independent Swift implementation of the protocol facts, using the existing Android behavior as its baseline; it embeds no Python, Rust CLI or upstream AGPL/GPL application implementation.

The initial native profile is **iPhone only**, for US/UK/Germany. A pending PKCE attempt lives in memory, expires after ten minutes and is consumed exactly once before callback validation/networking. Return URLs require the exact marketplace Amazon host and encoded `/ap/maplanding` path, HTTPS/default port, no userinfo/fragment and exactly one nonempty code. Password/MFA entry occurs on Amazon-hosted content in a nonpersistent WebKit view; the app does not inspect fields or persist web cookies. Explicit cancellation invalidates and cancels pending registration so it cannot replace local credentials; a normal successful sheet dismissal does not cancel the adopted account. A server-side registration may already have completed when a network request is cancelled. A replacement account is adopted only after registration, native RSA-key validation and successful Keychain storage. Keychain service namespaces isolate QA credentials; records use `AfterFirstUnlockThisDeviceOnly`, with no iCloud synchronization. Sign-out removes only the selected account, best-effort deregisters that device and never deletes saved books/audio.

Native Security RSA-SHA256 signing accepts PKCS#1 and PKCS#8; access-token refresh is single-flight. Library pagination is bounded and fails explicitly instead of publishing a truncated result. Chapter metadata has a separate signed request. License resolution requires an explicit matching marketplace, validates a granted license's ASIN/URL and decrypts its AES-CBC voucher to transient sixteen-byte content key/IV values. These values and signed URLs must not enter task descriptions, backups, persisted commands or logs. Canonical source IDs remain `audible`/`audible.owned` plus ASIN; nonsecret `sourceMarketplace` records provenance separately. A restored book with no marketplace needs an actual selected authenticated owned-library match, not a default-market assumption.

Refreshing the native owned library merges the entire fully paginated snapshot into the main Library in one transaction. The `audible` and `audible.owned` aliases match by ASIN; new owned entries are added and existing metadata refreshed while preserving local audio, listening progress, completion, bookmarks and history. Remote listening state is not imported and sync does not start downloads. A failed persistence step keeps the prior library and does not report sync success.

Current upstream research: [mkb79/Audible](https://github.com/mkb79/Audible) and [AudibleApi](https://github.com/rmcrackan/AudibleApi) are mature AGPL references; [Oahu](https://github.com/DavidObando/Oahu) and [AAXClean](https://github.com/Mbucari/AAXClean) provide GPL workflow/container references. [MIT audible-rs](https://github.com/mkb79/audible-rs) is explicitly alpha and calls external conversion tools; it is not an iOS-ready decryptor. Only its synthetic signer/voucher fixtures are copied, unchanged and pinned, with [provenance and MIT license](../../ios/MyAudiobooksTests/Fixtures/Audible/README.md). Tests use invented account/device data, not real account material.

The native adapter returns explicit denied/throttled/unsupported outcomes. It does **not** implement the Android recovery registration profile, Widevine, protected progressive playback or an unlimited download guarantee. [Libation's current troubleshooting](https://github.com/rmcrackan/Libation/blob/master/docs/advanced/troubleshoot.md) documents September 2026 registration changes and some Widevine-only titles that iPhone registration cannot handle. Full protected-file download, conversion and decode validation belong to the transfer pipeline before attaching playable M4B. Compile/synthetic tests, rendered account/login controls, real user sign-in, full-title acquisition and physical locked/background behavior are separate evidence gates; none should be inferred from another.

Native RSA test boundary: the unchanged MIT upstream fixture is valid RSA and imports successfully through the native parser/Security framework, but its direct private-sign operation returns `errSecParam (-50)` on the tested simulator. Its1088/960-bit prime widths are a notable property, not a proven universal cause. The original expected signatures remain strict native public-verification goldens; a separately generated balanced fixture has independent OpenSSL expected signatures for native PKCS#1/PKCS#8 signing. Registration validates an actual local signature before replacing prior credentials and returns an actionable unsupported-key error if signing is unavailable. Actual Audible device-key compatibility still requires a user-driven sign-in; synthetic success does not prove it.

The native legacy AAX acquisition follows the shipped Android request contract: provider-reported `CustomerThrottled` starts a one-hour, registration-serial-bound cooldown in Keychain. During that window AAX is tried first; an already throttled title never repeats the modern license request. A different title can make one modern attempt only when legacy AAX is unavailable. An explicit alternate acquisition can carry a previously observed throttle across an app upgrade without another modern request. Neither path changes the iPhone registration or signs the user out. Fixed authenticated library/CDE/activation requests are separate from unsigned, redirect-validated content probes; probes request no range, retain only 12 bytes and cancel the stream. Activation parsing converts the provider's little-endian value to four activation bytes. Legacy availability and real full-title acquisition remain separate provider/device evidence gates; synthetic request and conversion checks do not prove entitlement.
