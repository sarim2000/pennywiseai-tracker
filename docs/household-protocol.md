# Household Protocol (v1)

**Status:** draft contract for the household sync layers. It gets an external review before the couple pilot
ships. Code that builds, signs, encrypts or applies household data follows this file; a change to anything
under [Canonical bytes](#canonical-bytes) or [Envelopes](#envelopes) is a protocol version bump.

**Shape:** each phone's Room DB stays the source of truth for its owner's money. A household is a small set of
replicated records that phones exchange through an end-to-end encrypted mailbox. The mailbox stores and
forwards opaque batches; it never holds a content key.

Local tables (`data/database/entity/HouseholdEntities.kt`, schema v74):

| Table | Holds |
|---|---|
| `household` | Household id, name, my member uid, current epoch, time zone, mailbox cursor, last sent/received |
| `household_member` | Member uid, display name, role, my own sharing mode, pinned signing and agreement keys, joined/left |
| `household_membership_log` | Signed log entries exactly as received (`body` + `signatures`) |
| `household_entry` | Shared expenses (owner-only revisions, tombstones); local-only `origin_transaction_id` |
| `household_category` | Household-owned category set (last writer by lamport) |
| `household_outbox` | Records waiting to publish, one row per record, with the owner's delay |
| `household_inbox` | Fetched envelopes not yet applied |

None of these enter the JSON backup (`HouseholdBackupExclusionTest`). Deleting the `household` row cascades to
the rest.

## What never leaves the phone

SMS body, sender, bank reference, account number, balance, notes, receipts, local row ids
(`origin_transaction_id`, any `id` column), my sharing mode, and per-account share and delay settings. Only
`EXPENSE` and `CREDIT` transactions from accounts the owner chose are published.

## Primitives

| Use | Primitive |
|---|---|
| Signing key (per device) | ECDSA P-256 with SHA-256, private key in the Android Keystore |
| Agreement key (per device) | ECDH P-256. Keystore `PURPOSE_AGREE_KEY` on API 31+; below that a software key stored encrypted under a Keystore AES key |
| Key derivation | HKDF-SHA256 (RFC 5869) built on `HmacSHA256`; API 26 has no platform HKDF |
| Content encryption | AES-256-GCM, 128-bit tag, random 96-bit nonce |
| Hash | SHA-256 |

P-256 on both keys keeps everything in the platform JCA on API 26, with no new dependency. If the API 26
spike rules that out, the replacement is a protocol version bump, not a silent swap.

**Encodings.** Public keys are uncompressed SEC1 points (65 bytes). Signatures are ASN.1 DER, as Android
produces them. Ids are lowercase UUID v4 strings. Amounts are plain decimal strings (`BigDecimal.toPlainString()`)
and always travel with an ISO 4217 currency code. Times are UTC epoch milliseconds.

**Nonces.** Every AES-GCM encryption draws a fresh 96-bit nonce from `SecureRandom`. Never a counter: several
devices encrypt under the same epoch key and a crash can repeat a counter. At couple and family volume this stays
far below the 2^32 messages-per-key bound, and the key rotates on every leave anyway.

## Canonical bytes

Everything that is hashed or signed is built with one encoding, so two phones always produce the same bytes:

- `u8`, `u32`, `u64`: unsigned, big-endian.
- `bytes(x)` = `u32(len(x)) || x`.
- `str(s)` = `bytes(UTF-8(s))`.
- A message starts with `str(tag)`, then its fields in the order listed. Tags are ASCII constants:

| Tag | Signed or hashed by |
|---|---|
| `pennywise-household/v1/pair` | Pairing transcript |
| `pennywise-household/v1/sas` | 6-digit confirmation code |
| `pennywise-household/v1/register` | Mailbox registration |
| `pennywise-household/v1/token` | Mailbox token request |
| `pennywise-household/v1/log` | Membership log entry body |
| `pennywise-household/v1/wrap` | Epoch key wrap (HKDF info and GCM AAD) |
| `pennywise-household/v1/batch` | Envelope signature and GCM AAD |

The tag makes a signature for one purpose useless for any other.

## Pairing (in person)

Both phones are together and online. A is the inviter, B joins.

1. A asks the mailbox for a challenge (`POST /hh/challenge`) and picks a random `household_id`. A shows **QR1**:
   `version, invite_id (16 random bytes), household_id, challenge, issued_at, A.member_uid, A.eph, A.sign,
   A.agree`. `eph` is a fresh P-256 key used only for this pairing. QR1 expires 5 minutes after `issued_at`
   and is single use.
2. B scans QR1 and builds the transcript

   `T = tag(pair) || bytes(invite_id) || str(household_id) || bytes(challenge) || u64(issued_at) ||
   str(A.member_uid) || bytes(A.eph) || bytes(A.sign) || bytes(A.agree) ||
   str(B.member_uid) || bytes(B.eph) || bytes(B.sign) || bytes(B.agree)`

   B computes the genesis log entries 0 and 1 (below; they depend only on `T`), signs entry 1 and the
   registration bytes, and shows **QR2**: `invite_id, B.member_uid, B.eph, B.sign, B.agree, sig_B(log 1),
   sig_B(register)`.
3. A scans QR2 and checks both of B's signatures.
4. Both phones show `code = u32(first 4 bytes of SHA-256(tag(sas) || T))` mod 1,000,000, as six digits. Both
   people confirm it matches. A mismatch aborts the pairing on both sides.
5. A writes the genesis log (entries 0, 1, 2), registers the household with the mailbox (`POST /hh`), takes a
   token, and uploads the log. B takes its own token (retrying for up to 5 minutes until the household exists),
   fetches, verifies and applies the log, and unwraps the epoch key.

The QR exchange is the authenticated channel; the code catches a wrong or swapped scan. The content key never
appears in a QR. The household name, time zone and display names travel in A's and B's first encrypted batch
(`household` and `member_profile` records).

## Membership log

An append-only chain of signed entries. It alone decides who is a member, which keys are pinned, and which epoch
keys exist. It is never last-writer-wins.

**Body** (what is hashed and signed):

```
tag(log) || str(household_id) || u64(seq) || bytes(prev_hash) || str(kind) ||
str(subject_member_uid) || bytes(subject_sign) || bytes(subject_agree) ||
u64(epoch) || u64(created_at) || bytes(wraps)
```

- `prev_hash` is the 32-byte SHA-256 of the previous body, empty for `seq = 0`. Stored hex-encoded as
  `household_membership_log.hash` / `prev_hash`.
- `subject_sign` / `subject_agree` are empty when the kind carries no key.
- `epoch` is the epoch the entry belongs to: the new number for `EPOCH`, otherwise the current one (0 before
  the first `EPOCH`).
- `wraps` is empty except for `EPOCH`: `u32(count)`, then per recipient `str(member_uid) || bytes(wrapped_key)`,
  sorted by `member_uid`.
- **Signatures** cover the body only, so the hash doesn't depend on who signed. Encoded as `u32(count)` then
  `str(signer_member_uid) || bytes(der_signature)` per signer, sorted by signer uid.

**Kinds and who must sign:**

| Kind | Meaning | Signed by |
|---|---|---|
| `CREATE` | Genesis, `seq 0`; subject is the creator with their keys | Creator |
| `ADD` | Subject joins with their keys, in person | An existing adult and the subject |
| `EPOCH` | New epoch key, wrapped to every current member | Any current adult |
| `KEY_CHANGE` | Subject rotates their own keys | Subject's old signing key and new signing key |
| `REPLACE` | Subject's lost phone replaced, in person; old keys revoked | Another current adult and the subject's new key |
| `LEAVE` | Subject leaves | Subject |
| `REMOVE` | Subject removed (family only; rules arrive with families) | Reserved; rejected in v1 |

Genesis is always `CREATE(A)` at seq 0, `ADD(B)` at seq 1, `EPOCH 1` at seq 2. Entries 0 and 1 use
`created_at = issued_at` from QR1, so B can compute and sign entry 1 before A writes anything.

**Verification.** Apply entries in `seq` order. Reject an entry whose `prev_hash` doesn't match, whose required
signatures are missing or invalid against the keys pinned *before* that entry, or whose subject is not a member
when the kind requires one. A key changes only by `KEY_CHANGE` or `REPLACE`. An `EPOCH` must wrap to exactly the
current members, so an epoch that drops a pinned key without a `LEAVE` or `REMOVE` is rejected, as is any
epoch number that doesn't increase by one.

**Forks.** Two members can append at the same `seq`. Keep the entry with the lower hash; the author of the other
re-checks it against the new head and appends it again if it still applies. A `LEAVE` is always re-appended.

**Epoch keys.** The epoch key is 32 random bytes. To wrap it for a recipient: generate an ephemeral P-256 key,
`ikm = ECDH(eph, recipient.agree)`, `info = tag(wrap) || str(household_id) || u64(epoch) ||
str(recipient_uid)`, `kek = HKDF(ikm, salt = empty, info, 32)`, then AES-256-GCM with a random nonce and
`AAD = info`. `wrapped_key = eph_public (65) || nonce (12) || ciphertext+tag`. The wrap is authenticated by the
`EPOCH` entry's signature. Phones don't store epoch keys in Room; they unwrap them from the log with their
agreement key and cache them in memory.

## Envelopes

The unit of upload. Two kinds:

| `kind` | Payload |
|---|---|
| `1` records | AES-256-GCM under the epoch key: owner and household records |
| `2` log | Plaintext, signed log entries. Readable by the mailbox: member uids, public keys, epochs, wrapped keys |

Log envelopes are plaintext because a joining or replaced phone needs them before it holds any epoch key.

**Wire layout:** `u8(version = 1) || u8(kind) || str(household_id) || u64(epoch) || str(author_member_uid) ||
str(batch_id) || bytes(nonce) || bytes(payload) || bytes(signature)`. For a log envelope `nonce` is empty and
`payload` is the log entries (`u32(count)`, then `bytes(body) || bytes(signatures)` each).

**Signature:** `sig_author(tag(batch) || u8(kind) || str(household_id) || u64(epoch) || str(author_member_uid) ||
str(batch_id) || bytes(SHA-256(nonce || payload)))`. For records the GCM AAD is the same bytes without the
payload hash.

**Plaintext** of a records envelope: `u32(len(json)) || json || zero padding`, padded so the whole plaintext is
the smallest of 1, 4, 16, 64 or 256 KiB that fits. Larger content splits across envelopes. The JSON is
`{"v":1,"records":[…]}`, each record tagged by `type`:

| `type` | Fields |
|---|---|
| `entry` | `uid, author, revision, tombstone, amount, currency, merchant, category, occurred_at, paid_by, split_rule, fingerprint` |
| `category` | `uid, name, lamport, edited_by, tombstone` |
| `household` | `name, time_zone, lamport, edited_by` (household-owned; the time zone is fixed at creation) |
| `member_profile` | `member_uid, display_name` (sent only by that member) |
| `catchup_request` | none |
| `snapshot_part` | `part, of, records` (full catch-up) |

Unknown record types and fields are ignored, so later layers can add their own.

**Receiving** an envelope, in mailbox order:

1. Drop it if `household_id` isn't ours. `household_inbox` is keyed by `batch_id`, so a batch fetched twice is
   stored once; one fetched again after it was applied is harmless because applying is idempotent.
2. Verify the signature against the author's *currently pinned* signing key. Unknown author or bad signature:
   reject. A member who left, or a key that was replaced, is no longer pinned, so their later envelopes fail here.
3. Records envelope with an unknown epoch: keep it in `household_inbox` until the log catches up. A past epoch
   from a current member is accepted (it was in flight during a rotation).
4. Decrypt and apply, then delete it from the inbox.

**Apply rules:**

- `entry` is owner-only: `author` must equal the envelope author. A uid first seen with one author never changes
  author. A higher `revision` replaces the row, an equal one is a no-op, a lower one is ignored. Deletes are
  tombstone revisions. So duplicate, replayed and out-of-order delivery all converge.
- `category` and other household-owned records: highest `(lamport, edited_by)` wins. A phone's next lamport is
  one more than the highest it has seen.
- Applying never touches personal tables. A partner's entry never enters my totals, budgets, analytics, AI
  context or the MCP relay.

## Publishing

- My own entry is written to `household_entry` and queued in `household_outbox` with `not_before` set by the
  account's delay (now, 15 minutes, or only after the owner taps). One outbox row per record; a later edit
  replaces it.
- The upload worker builds the batch from current row state, stamps `batch_id` on the rows it took, uploads,
  then deletes rows with that `batch_id`. A retry resends the same `batch_id`; the mailbox treats it as
  idempotent.
- An entry the owner takes back before its first upload is deleted outright; after that it is a tombstone.

## Leave

Leaving works offline and needs nobody's approval.

1. Stop publishing at once: cancel household work, abandon in-flight uploads, wipe `household_outbox`.
2. Append a signed `LEAVE` and queue it as the only outbox row; upload it when online, then revoke this device
   at the mailbox.
3. Peers that apply the `LEAVE` stop accepting the leaver's envelopes. If two or more members remain, the one
   with the lowest member uid appends `EPOCH n+1` wrapped to the rest (forks resolve as above). A peer that
   sees the `LEAVE` before the leaver's own revocation call revokes the device with the signed `LEAVE` as proof.
4. If one member remains, the household has ended: that phone keeps what it has read and offers to delete it,
   which also deletes the mailbox household.

The leaver keeps what was already decrypted. Shared data can't be recalled, and setup says so.

## Catch-up

- **Ordinary:** fetch after the stored cursor until `has_more` is false, apply, then ack the last cursor.
- **Offline past expiry:** the mailbox drops batches 45 days after upload, or once every device acked. A fetch
  with an expired cursor gets `410`; the phone sends a `catchup_request` record, and a peer answers.
- **Full catch-up** (replacement phone or expired cursor): the answering peer uploads a log envelope with the
  whole log, then `snapshot_part` records with every entry and household-owned record, tombstones included,
  under the current epoch. The receiver applies them through the normal rules, so a partial or repeated
  snapshot is harmless.
- **Lost phone:** pair the new phone in person with a surviving member, who appends `REPLACE` and sends a full
  catch-up; the old key is revoked. If every phone is gone, the shared log is gone. There are no recovery codes.
- **New member** (families only): the catch-up carries household-owned records only, never another adult's
  entries.

## Mailbox routes

A separate Worker from the AI relay, one SQLite-backed Durable Object per household. The server sees
household ids, member uids, public keys, sizes, timing and IP addresses; never a content key or plaintext record.
Requests after registration carry `Authorization: Bearer <token>`; the server stores only token hashes.

| Route | Body → result | Notes |
|---|---|---|
| `POST /hh/challenge` | → `{challenge}` | 32 random bytes, single use, 5-minute expiry |
| `POST /hh` | `{household_id, challenge, devices: [{member_uid, signing_key, signature}] ×2}` → `201` | Both signatures over `tag(register) \|\| bytes(challenge) \|\| str(household_id) \|\| bytes(A.sign) \|\| bytes(B.sign)`. Allocation is capped per IP, globally in storage, and per household |
| `POST /hh/:id/token` | `{member_uid, challenge, signature}` → `{token}` | Signature over `tag(token) \|\| bytes(challenge) \|\| str(household_id) \|\| str(member_uid)` by a registered key |
| `PUT /hh/:id/batch` | envelope bytes → `{cursor}` | Idempotent by `batch_id`; size bucket and quota checked |
| `GET /hh/:id/batch?after=cursor` | → `{batches, cursor, has_more}` | `410` when the cursor is past expiry |
| `POST /hh/:id/ack` | `{cursor}` | Lets the server delete batches every device has acked |
| `POST /hh/:id/device` | `{member_uid, signing_key, challenge, signature, replace_entry}` | Registers a replacement phone; the signed `REPLACE` entry is the proof |
| `DELETE /hh/:id/device/:member_uid` | `{leave_entry}` | Revokes a device; the signed `LEAVE` (or `REPLACE`) is the proof, so a peer can send it too |
| `DELETE /hh/:id` | | The last member ends the household |
| `PUT /hh/:id/device/push` | `{push_token}` | Reserved for a later push wake-up; pushes carry no content |

Cursors are opaque strings; clients store them as received (`household.mailbox_cursor`). Invocation and
request logs stay off.
