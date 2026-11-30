# PennyWise household mailbox

Cloudflare Worker that carries end-to-end encrypted batches between the phones of one household. It is separate from the AI relay in `relay/` and has its own credentials. Each phone encrypts and signs before upload, and the server never sees a content key.

What it stores, per household (one SQLite-backed Durable Object): each device's signing public key and a SHA-256 hash of its token, how far each device has read, the current epoch number, and the ciphertext batches until every other device has acknowledged them, or for at most 45 days. A second object, `Registry`, holds open registration challenges (5 minutes) and a count of households created today.

What Cloudflare still sees: IP addresses, household ids, request timing and batch sizes. Invocation, request and Logpush logs are off in `wrangler.jsonc`.

- `npm test`: end-to-end tests with simulated phones (registration forgery, cursors, acknowledgement and expiry deletes, quotas, leaving).
- `npm run dev`: local run on :8787.
- `npm run deploy`: deploys the Worker.

## Wire format

Binary values are base64url without padding. Errors are JSON `{ "error": "<code>" }`.

### Registration

Pairing happens in person. One phone asks for a challenge and passes it to the other with the pairing QR, both sign it, and one of them creates the household.

1. `POST /hh/challenge` → `201 { householdId, challenge, expiresIn }`. `householdId` is 32 hex characters, `challenge` is 32 random bytes, valid for 300 seconds and usable once.
2. Each device picks a random 32-byte token, encoded as base64url (43 characters), and keeps it secret. `tokenHash` is the lowercase hex SHA-256 of that 43-character string. It then signs these UTF-8 bytes, lines joined with `\n` and no trailing newline:

   ```
   pennywise-household-register-v1
   <householdId>
   <challenge>
   <tokenHash>
   ```

   with its P-256 signing key, using ECDSA over SHA-256 (Android `SHA256withECDSA`; the signature is DER).
3. `POST /hh` with
   ```json
   { "householdId": "…", "challenge": "…",
     "devices": [{ "publicKey": "<X.509 SubjectPublicKeyInfo>", "tokenHash": "<hex>", "signature": "<DER>" }, …] }
   ```
   with 2 to 8 distinct devices → `201 { householdId, devices: [deviceId, …] }`, in request order. A device id is the first 32 hex characters of SHA-256 over the SPKI bytes. A bad signature, or a challenge that is unknown, expired or spent, gets `401`. When today's global creation cap is reached, the response is `503 capacity`.

A valid registration shows that the devices' keys signed a fresh challenge. It doesn't show that the caller is honest, so creation is also rate limited per IP and capped globally per day.

### Mailbox

Every request needs `Authorization: Bearer <token>`. An unknown token, or a household that was never created or that everyone has left, gets `401`.

| Route | Purpose |
|---|---|
| `PUT /hh/:id/batch` | Upload one batch. Body: the raw ciphertext (`application/octet-stream`), padded to exactly 1, 4, 16, 64 or 256 KiB. Header `X-Epoch: <n>` is the epoch the batch is encrypted under → `201 { seq }` |
| `GET /hh/:id/batch?after=<seq>` | Other devices' batches with `seq > after`, oldest first, about 1 MiB per page → `{ epoch, batches: [{ seq, author, epoch, data }], more }`. `epoch` is the highest epoch seen so far; `author` is a device id. A device never gets its own batches back |
| `POST /hh/:id/ack` | Body `{ "cursor": <seq> }`: this device has everything up to `seq`. The cursor never moves back and can't pass the last `seq` issued → `204` |
| `DELETE /hh/:id/device` | The calling device leaves, and its token stops working. When the last device leaves, the household is deleted → `204` |

- `seq` increases and is never reused, so it is the cursor. Page with `after` = the last `seq` received while `more` is true, then ack it.
- A batch is deleted as soon as every device except its author has acked it. A Durable Object alarm deletes anything older than 45 days. A phone offline longer than that needs a full catch-up from its partner.
- An upload under an epoch older than the household's current one gets `409 { error: "stale_epoch", epoch }`: fetch the newer epoch key, then re-encrypt. The server orders epochs and can't check them; the phones verify every epoch and batch signature themselves.
- Other errors: `400 bad_size` (body not a bucket size), `400 bad_epoch` / `bad_cursor`, `429 rate_limited` (per IP), `429 request_quota` (2,000 requests per household per UTC day), `429 storage_quota` (32 MiB of unacknowledged batches per household).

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
