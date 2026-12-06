# Audible / LibriSync investigation — 2026-10-17

## Findings and evidence

[Promises/LibriSync](https://github.com/Promises/LibriSync) is an Android app with an Expo UI, Rust API core and Kotlin download/conversion bridge. Its latest release is [v0.0.31, October 2](https://github.com/Promises/LibriSync/releases/tag/v0.0.31). The useful change is [0f36674](https://github.com/Promises/LibriSync/commit/0f36674f87229bd297e9b2fbdcf81f9eea5bb3bd): after a modern licence denial it uses Audible's separately authenticated legacy AAX service, then account activation bytes and FFmpeg. The author reports a full 13h53m conversion on a throttled account, not just a successful API response.

Libation also contains the AAX route, but its fallback does not handle every HTTP-200 licence denial. LibriSync explicitly handles that case. Its later [iPhone registration fix](https://github.com/Promises/LibriSync/commit/0eebd717ecfbc9bf0ab76b9d874604fc82649756) already matches our existing profile; copying that change would not introduce a new recovery path.

Three Claude Sonnet workers checked current Libation/AudibleApi issues (including all pages of issue 2021), other clients and our protocol. Important additional evidence:

- [AudibleApi PR 84](https://github.com/rmcrackan/AudibleApi/pull/84): Android registration requires a 10-byte/20-hex serial, not the former 20-byte/40-hex serial. iPhone remains 16-byte/32-hex. Android also has different login callback, registration metadata and FRC.
- [Libation issue 2096](https://github.com/rmcrackan/Libation/issues/2096): fresh reports through October 17 include failure after correct registrations and with both profiles. The September fix is not proof that every account now works.
- [Libation issue 2062](https://github.com/rmcrackan/Libation/issues/2062): some users recovered after removing stale devices. Repeated re-registration is not a guaranteed fix. Our reconnect now retires only its superseded registration after the replacement is saved.
- [Audible issue 906](https://github.com/mkb79/Audible/issues/906): a new device-code login is being discussed, but no published implementation was available to copy during this investigation.
- BookLibConnect has no recent protocol fix. Audible-cli and Oahu use essentially our existing iPhone recipe. Audible-rs also uses an access-token request path; there is no evidence it resolves this account's denial.

Protocol details were independently implemented in Kotlin; no upstream application code was copied. LibriSync/Libation sources are GPL-3.0; mkb79/Audible is AGPL-3.0. Account keys, activation data, licence bodies and signed download URLs are absent from this repository.

## Live results on the existing account registration

All requests ran inside the signed-in app on emulator-5554. The other emulator is reserved for disposable instrumentation. No accounts or files were cleared.

| Test | Result |
|---|---|
| Existing production AAXC request, If This Isn't Nice, What Is? (`B00CO7D5IQ`) | `CustomerThrottled` |
| Exact modern Libation request body with only ADP authentication | Same denial |
| AAX metadata + CDE redirect for that title | Metadata and 302 succeeded; the actual audio GET returned `No Library Record Found for user.` as 33 bytes of text |
| Alternate legacy `aax` codec for that title | `File Assembly error: Invalid Audio Format.` — not audio |
| AAX metadata + CDE redirect for The Dispatcher (`B01KKPH1VA`) | HTTP 200, `audio/vnd.audible.aax`, 133,836,604 bytes; MP4/AAX `ftyp` verified |
| Signed activation request | HTTP 200, `application/audible-activation`; activation blob parsed in process |

The first probe used a ranged GET, which CDS rejected with 403. The production preflight uses an ordinary GET, reads only the 12-byte container header, and closes it. A 302 or even HTTP 200 alone is not evidence of an audiobook: content type and container must be checked.

The older service's response does not establish that the account lacks current rights to the smaller title. The official app works according to the user; the legacy service and the modern library can disagree. Do not describe this as a universal Audible fix.

## Implemented behaviour

1. Request AAXC using the saved registration. A successful licence follows the existing per-book key/IV pipeline.
2. Only `CustomerThrottled` triggers the AAX fallback. HTTP 401/403/429, ordinary eligibility denials, invalid vouchers and malformed replies are not blindly retried.
3. A one-hour cooldown, encrypted and bound to the device serial, prevents queued titles from repeating a denied modern licence request. During that hour they try the separately authenticated AAX route first. If it cannot serve a different title, that title gets one standard licence attempt; an already throttled title does not repeat the request. No background retry loop is added.
4. Query the signed-in library for the exact ASIN and its available codecs; prefer the highest advertised AAC-LC encoding. Obtain the CDE URL with redirects disabled.
5. Validate the exact CDS hostname and localize only that hostname. Follow audio redirects without account headers, validate HTTPS and inspect content type/header. Reject error pages before caching activation data.
6. Obtain activation bytes from the signed activation endpoint. The core stores them encrypted and temporary, as it already does with AAXC keys.
7. Download, remux to M4B on the phone, decode the entire result, then publish to the user's chosen folder. Wrong keys or corrupt audio never become a finished library item.

An alternate Android sign-in profile follows AudibleApi PR 84 and the Android licence request shape. The user completed its fresh real-account sign-in; the previously failing smaller title then downloaded successfully. See the results below.

## Completed end-to-end verification

The normal Discover → Audible → The Dispatcher → Download audio flow reached **Ready** on emulator-5554. It downloaded 133,836,604 AAX bytes and published `Audiobooks/The Dispatcher/The Dispatcher (2).m4b` (131,833,787 bytes). The existing 65,953,220-byte TorBox copy was preserved. All 314 library records remain.

The first conversion fully decoded but failed the platform `MediaMetadataRetriever` duration check. The converter now uses FFprobe as a duration fallback after successful full decoding. Resuming reused the encrypted download and completed conversion/publication. Media3 then played the new **126 MiB Audible library item**, showing 2:18:25 duration; playback advanced beyond 13 seconds, and a +30-second seek advanced to 0:57 with `PLAYING`, speed 1.0 and no player error. Playback was paused after verification.

At that checkpoint: 428 JVM tests passed, lint reported zero errors/54 warnings, and all four synthetic AAXC conversion tests passed on disposable emulator-5556. Subsequent chapter work has its own verification record.

## Android recovery result

After the user completed Android recovery sign-in on October 17, the normal library → If This Isn't Nice, What Is? → Download audio flow completed. The 66.7 MiB transfer passed full decoding and published `Audiobooks/If This Isn't Nice, What Is/If This Isn't Nice, What Is.m4b` (68,521,749 bytes). This title had failed both routes under the earlier registration. The result validates the new registration and acquisition flow for this account; it does not guarantee every title or account. No licence body or decryption parameters were retained as diagnostic artifacts.

Media3 played the smaller title after an in-place update to 0.6.0. Its timeline is 2:23:54 with 14 embedded, named chapters. Selecting chapter 4 jumped to 17:27 and preserved paused playback. All 314 books remained after restart. At the chapter checkpoint: 464 JVM tests passed; zero lint errors (56 warnings); 16 relevant device tests passed on the disposable emulator.
