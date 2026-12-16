# Website storage and endpoints

The frontend is static Astro. Two dependency-free Node.js Vercel Functions are staged beside the built pages. Do not deploy the private Android repository. No email is sent by this implementation; stored addresses are unverified requests for an iOS launch notification, not verified subscribers, and signups are closed.

## Deployment owner

The current production store is **kvekk-community** in personal Vercel scope `nico-eltonapps-projects`, connected only to `kvekk-site` production. Open its [private Vercel storage dashboard](https://vercel.com/nico-eltonapps-projects/~/stores/integration/store_VBPVvRKAAAlinLK7) while signed in to the owning account. Verified provisioned settings: Free plan, Frankfurt primary region, automatic upgrades off, eviction off and paid production pack off.

After `bun run build`, run `node backend/stage.mjs`, then deploy **dist/** using the existing `kvekk-site` project. Staging copies only the two API files, their runtime helpers and a minimal ESM package/config. It does not copy maintenance tools, tests, credentials or other private source. Do not deploy the static-only FTP archive as if it provided these APIs.

Required production environment variables (never public or browser-prefixed):

- `KV_REST_API_URL` and `KV_REST_API_TOKEN`, or `UPSTASH_REDIS_REST_URL` and `UPSTASH_REDIS_REST_TOKEN`, provided by the project’s Upstash integration.
- `KVEKK_SIGNUP_SECRET`: a cryptographically random secret of at least 32 characters. Keep stable so email deduplication and existing cancellation receipts keep working. Rotate only with a migration/deletion plan.

Use a project-owned **Free** Upstash Redis database with automatic upgrades **off**, eviction **off**, and no paid production pack. A private Vercel/Upstash account owns it. Provider terms acceptance may need the account owner; an unclaimed temporary database is unsuitable. Free-tier quotas or archival can make storage unavailable; do not claim the service is working until real writes/read-back have passed. Upstash documents persistent storage and free-tier inactivity archival/recovery; maintain private exports if the service matters.

## API contracts

iOS interest signup is closed. `POST /api/ios-interest` is rejected with 405 `{ok:false,error:"method_not_allowed"}` and `Allow: DELETE` before the body is read or storage is opened, so stale forms and automated signups record nothing.

`DELETE /api/ios-interest`, same-origin JSON `{receipt}`. An opaque receipt can remove the signup originally created with that receipt. There is no public lookup or listing by email. A duplicate from another browser cannot obtain or cancel the original record. DELETE always returns `{ok:true}` for a valid withdrawal request, whether or not the receipt matched a record. The browser says “Any registration linked to this browser has been removed.” This prevents a withdrawal from revealing whether another browser had registered the address. Errors return `{ok:false,error}` with 400 invalid data, 403 disallowed Origin, 413 oversized body, 415 unsupported content type, 429 abuse limit or 503 storage unavailable; show a truthful retry message on failure. The home page offers **Remove my iOS launch email** only to a browser that still holds its receipt in local storage. No address was verified, no notification has been sent and no automated campaign is configured; the launch notification is sent by the owner from a private export.

`GET /api/download` redirects to the official immutable universal APK. It records aggregate **download-link uses**, not completed downloads or installs. HEAD and recognized prefetch requests are excluded; a short-lived HMAC-IP key deduplicates repeated GETs for 60 seconds. The link still redirects when storage is missing or fails. No email, IP, referrer, user agent or request-level download history is recorded in the app store.

The current APK URL is in `api/download.js`; update it only after the corresponding public release asset is verified. There is no public count or subscriber endpoint.

## Privacy and abuse controls

Email is trimmed, lowercased, validated and deduplicated by a secret HMAC identifier. Private records contain the email, explicit consent, consent version, timestamp, source, expiry and hashed cancellation receipt. Each expires after 365 days; remove earlier after launch notification or on withdrawal. Any future email sending needs its own authorization and unsubscribe process.

Abuse protection accepts only known site origins, JSON up to 1 KB and transient HMAC client-IP limits (fifteen withdrawal requests/hour). Only Vercel’s edge-supplied client-IP header is used. IP-derived keys expire within an hour for withdrawal and 60 seconds for click deduplication; input IPs are not logged or stored raw. No analytics cookie is added. Host/provider ordinary access logging remains subject to their privacy practices.

Redis REST credentials and the HMAC secret remain server-side. Application code does not log emails, receipts or request bodies. Access the database through the account’s private Vercel Storage/Upstash dashboard, not a public route. The data browser contains personal information; do not screenshot or share it publicly. Do not put production credentials into build output, FTP exports or issue reports.

## Owner export and counts

Maintenance script `backend/owner.mjs` runs locally with the production storage environment loaded privately. Use `node --env-file=/absolute/private/env-file backend/owner.mjs counts` for aggregate link-use counts, the cumulative anonymous iOS registrations recorded before signups closed and the current number of unverified email opt-in records. These counters are separate metrics, not installations or verified people. Use the `export /absolute/private/ios-interest.json` action to write opt-in records to a **new**, mode-0600 file outside the website directory. It prints only the record count, never email addresses, and sends no email. Handle and delete exports as personal data. You can remove a subscriber key directly through the private database dashboard; no public email deletion/lookup route exists.

## Validation

Run `node --test backend/backend.test.mjs`. Local tests use an in-memory REST double and no real email delivery. Deployment verification must separately exercise the rejected signup, invalid and valid withdrawal and the fail-open download redirect. Use only task-owned synthetic addresses and delete their records afterward. Never log a real address or credential while checking.

References: [Vercel Node functions](https://vercel.com/docs/functions/runtimes/node-js), [Marketplace storage](https://vercel.com/docs/marketplace-storage), [Upstash REST API](https://upstash.com/docs/redis/features/restapi), [durability](https://upstash.com/docs/redis/features/durability), [free-tier FAQ](https://upstash.com/docs/redis/help/faq).
