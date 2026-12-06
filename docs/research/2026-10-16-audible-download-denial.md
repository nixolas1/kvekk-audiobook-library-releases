# Audible download denial: upstream comparison, 2026-10-16

The user successfully downloaded **If This Isn't Nice, What Is?** in the official Audible app on their real phone. The same title in our synced library returned `CustomerThrottled` from the download-licence endpoint. This establishes a difference between the two clients; it does not establish whether the cause is registration, request handling, network, or a restriction scoped to this client. A licence refusal occurs before any audio download or conversion, so the title's small size does not change that failure.

## Repositories checked

| Project | Current evidence | Relevance to this app |
| --- | --- | --- |
| [mkb79/Audible](https://github.com/mkb79/Audible) | v0.13.0, released October 12, adds PKCS#8 device-key support. v0.12.0 changed bearer authentication to `x-amz-access-token`. Current registration still uses the iPhone 3.56.2 recipe. | We already accept PKCS#1 and PKCS#8, use the same registration, and sign library/licence calls with ADP. The bearer-header change does not explain a signed licence denial. |
| [audible-cli](https://github.com/mkb79/audible-cli/blob/274539eba80a/src/audible_cli/models.py) | Current v0.6.0 licence request uses the same legacy body and ADP transport headers, plus a 40-character random uppercase request ID. [Issue 317](https://github.com/mkb79/audible-cli/issues/317) reports the September denial regression but contains no fix. | Our body matches. Our request ID was a 32-character UUID; it now matches the 20-random-byte format. This difference is not established as causal. |
| [Libation / AudibleApi](https://github.com/rmcrackan/AudibleApi) | Current `Api.Download.cs` uses `supported_media_features`, codecs, chapter options, and `tenant_id`. Both Android and iPhone registration profiles are available. [Issue 2021](https://github.com/rmcrackan/Libation/issues/2021) records successful recovery through fresh registrations, with exceptions. | Its Android serial fix does not apply to our iPhone registration. The richer request body is an alternative protocol shape, not proof our audible-cli-compatible body is wrong. No speculative body/DRM switch was added. |
| [Oahu PR 64](https://github.com/DavidObando/Oahu/pull/64) | Moved from Android to iPhone registration and aligned the user agent. Also changed DRM ordering and transport headers. | We already had the registration, order, and headers. We added its iPhone user agent in place of OkHttp's default. [Issue 65](https://github.com/DavidObando/Oahu/issues/65) explicitly says the header/order changes were never independently verified. |
| [BookLibConnect](https://github.com/audiamus/BookLibConnect/blob/865f3bc0eee8/src/Connect.lib.core/AudibleApi.cs) | Latest observed commit is version 0.13.1 from October 2023. Uses the legacy licence endpoint/body and device-bound AAXC voucher decryption. | Useful protocol reference, but not a source of recent September 2026 fixes. |

Direct repository snapshots were inspected in addition to a Claude Sonnet review. Public issue reports are evidence of possible recovery paths, not guarantees for this account.

## Implemented and checked

- Licence requests now send the iPhone user agent matching the registration and a 40-character random request ID. One live retry of the same title still returned `CustomerThrottled`.
- The error no longer declares an account-wide limitation or promises a one-to-two-day reset. Audible supplies no reset time, and the official app works for this user.
- Sources now offers **Reconnect Audible**, starting a fresh OAuth/device registration without discarding the existing connection before success. Library records and files are unaffected. A regression test verifies a new serial is generated, a failed reconnect preserves the old credentials, and a successful reconnect replaces them.
- Debug APK build, JVM checks and lint passed. The reconnect flow was opened in the account emulator for private user sign-in. No tokens, licence payloads, or download URLs were copied into research files.

## Fresh-registration result

The user completed Reconnect Audible successfully. A newly created download job for If This Isn't Nice, What Is? still failed at the licence request with `CustomerThrottled`, before any audio was transferred. The updated user agent and fresh registration therefore did not resolve this account/client's denial. No further automatic retries were made. Official-phone downloading remains user-verified; real Audible downloading in this app remains unverified.

The original repository request was conditional on Audible working. The user later explicitly requested pushing after simplifying the app flow and newest-first sorting instead; publication follows that newer instruction. Audible download remains unresolved.
