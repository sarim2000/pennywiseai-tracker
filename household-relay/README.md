# PennyWise household mailbox

Cloudflare Worker that carries end-to-end encrypted batches between the phones of one household. It is separate from the AI relay in `relay/` and has its own credentials. Each phone encrypts and signs before upload, and the server never sees a content key.

What it stores, per household (one SQLite-backed Durable Object): a SHA-256 hash of each device's token, how far each device has read, the highest epoch number seen, and the ciphertext batches until every other device has acknowledged them, or for at most 45 days (never served after that; the physical delete runs from a Durable Object alarm, which Cloudflare can deliver late). A second object, `Registry`, holds open registration challenges (5 minutes) and a count of households created today. Those limits apply to the live mailbox: Cloudflare's point-in-time recovery can restore a Durable Object's storage from any moment in the previous 30 days, so a deleted batch can outlive its deletion by up to 30 days in Cloudflare's recovery history.

What Cloudflare still sees: IP addresses, household ids, request timing and batch sizes. Invocation, request and Logpush logs are off in `wrangler.jsonc`.

- `npm test`: end-to-end tests with simulated phones (registration forgery and retries, cursors, acknowledgement and expiry deletes, quotas, leaving).
- `npm run dev`: local run on :8787.
- `npm run deploy`: deploys the Worker.

## Wire format

Binary values are base64url without padding. Errors are JSON `{ "error": "<code>" }`.

### Registration

Pairing happens in person. One phone asks for a challenge, the phones swap the challenge, public keys and token hashes while pairing, each signs the same roster, and one of them creates the household.

1. `POST /hh/challenge` → `201 { householdId, challenge, expiresIn }`. `householdId` is 32 hex characters, `challenge` is 32 random bytes, valid for up to 300 seconds and usable for one roster. The relay can evict it earlier at capacity. If registration returns `401 bad_challenge`, request a new challenge and have every device sign the new roster.
2. Each device picks a random 32-byte token, encoded as base64url (43 characters), and keeps it secret. `tokenHash` is the lowercase hex SHA-256 of that 43-character string. Every device then signs the same UTF-8 bytes, lines joined with `\n` and no trailing newline:

   ```
   pennywise-household-register-v1
   <householdId>
   <challenge>
   <deviceId> <tokenHash>
   <deviceId> <tokenHash>
   …
   ```

   with one `<deviceId> <tokenHash>` line per device in the household, sorted, and its P-256 signing key, using ECDSA over SHA-256 (Android `SHA256withECDSA`; the signature is DER). A device id is the first 32 hex characters of SHA-256 over the device's SPKI bytes. Because each signature covers the whole roster, the phone that submits can't add, drop or swap a device.
3. `POST /hh` with
   ```json
   { "householdId": "…", "challenge": "…",
     "devices": [{ "publicKey": "<X.509 SubjectPublicKeyInfo>", "tokenHash": "<hex>", "signature": "<DER>" }, …] }
   ```
   with 2 to 8 distinct devices → `201 { householdId, devices: [deviceId, …] }`, in request order. A bad signature, a signature over a different roster, or a challenge that is unknown, expired or spent on another roster, gets `401`. Resending the same request can recover a lost response while the challenge is valid and the household still exists. With a valid challenge, an ended household returns `410 household_ended`. An expired challenge returns `401 bad_challenge` first. The relay retains an empty deletion marker under the random household ID to prevent an old registration retry from restoring its tokens. When today's global creation cap is reached, the response is `503 capacity`.

A valid registration shows that the devices' keys signed a fresh challenge. It doesn't show that the caller is honest, so creation is also rate limited per IP and capped globally per day.

### Mailbox

Every request needs `Authorization: Bearer <token>`. An unknown token, or a household that was never created or that everyone has left, gets `401`. Every request with a body needs a `Content-Length` header (no chunked uploads): JSON bodies (`POST /hh`, `POST /hh/:id/ack`) may be at most 8 KiB, otherwise `413 too_large`.

| Route | Purpose |
|---|---|
| `PUT /hh/:id/batch` | Upload one batch. Body: the raw ciphertext (`application/octet-stream`), padded to exactly 1, 4, 16, 64 or 256 KiB. Header `X-Epoch: <n>` is the epoch the batch is encrypted under → `201 { seq }`. `Content-Length` must equal the bucket size |
| `GET /hh/:id/batch?after=<seq>` | Other devices' batches with `seq > after`, oldest first, about 1 MiB per page → `{ epoch, batches: [{ seq, author, epoch, data }], more }`. `epoch` is the highest epoch seen so far; `author` is a device id. A device never gets its own batches back. An `after` past the last `seq` this device was sent counts as that `seq` |
| `POST /hh/:id/ack` | Body `{ "cursor": <seq> }`: this device has everything up to `seq`. The cursor never moves back and can't pass the last `seq` this device was sent by `GET` → `204` |
| `DELETE /hh/:id/device` | The calling device leaves, and its token stops working. It never counts against the request quota. When the last device leaves, the household is deleted → `204`. Fetch and upload the leave batch first: after this, the device's uploads get `401` |
| `DELETE /hh/:id` | Deletes the household and every token in it, e.g. so a lost phone's token stops working after the survivor re-paired. Never counts against the request quota → `204` |

- `seq` increases and is never reused. The cursor is the last `seq` a `GET` returned, never the `seq` from a `PUT`. Page with `after` = the last `seq` received while `more` is true, then ack it.
- A batch is deleted as soon as every device except its author has acked it, and isn't served once it's 45 days old, read or not. Gaps in `seq` are normal (a device never gets its own batches), so a phone can't spot an expired batch from the sequence. Instead, before recording a new fetch: if its previous complete fetch (`more` false) was 44 or more days ago, it may have missed batches and needs a full catch-up from its partner. Anything it missed was uploaded after that previous fetch.
- The server can't verify epochs. It stores each batch's `X-Epoch` and reports the highest seen; the phones verify every epoch and batch signature and reject stale or unproven epochs themselves.
- Other errors: `409 no_recipients` (an upload has no remaining recipients), `400 bad_size` (body not a bucket size), `400 bad_epoch` / `bad_cursor`, `413 too_large`, `429 rate_limited` (per IP), `429 request_quota` (2,000 requests per household per UTC day), `429 storage_quota` (32 MiB of unacknowledged batches per household).

## Self-hosting

Anyone can run their own mailbox so household batches never pass through PennyWise's. You need a Cloudflare account (the free plan is enough for a few households; it stops answering at its daily request limit instead of billing) and Node 22.12+.

1. `cd household-relay && npm ci`
2. `npx wrangler login`
3. In `wrangler.jsonc`, add a `routes` entry for your own domain, e.g. `"routes": [{ "pattern": "household.example.com", "custom_domain": true }]`, or leave it out to use `*.workers.dev`.
4. The rate-limit `namespace_id`s must be unique in your account; change them if they clash with another Worker (the AI relay uses 840101–840103).
5. Optionally lower or raise `vars.MAX_NEW_HOUSEHOLDS_PER_DAY` (default 200).
6. `npm run deploy`
7. On the paid plan, set a billing notification in the Cloudflare dashboard as a spending alarm.

Every phone in a household must use the same mailbox address.
