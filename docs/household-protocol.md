# Household Protocol (v1)

**Status:** draft contract for the household sync layers. It gets an external review before the couple pilot
ships. Code that builds, signs, encrypts or applies household data follows this file; a change to anything
under [Canonical bytes](#canonical-bytes) or [Envelopes](#envelopes) is a protocol version bump.

**Shape:** each phone's Room DB stays the source of truth for its owner's money. A household is a small set of
replicated records that phones exchange through an end-to-end encrypted mailbox. The mailbox stores and
forwards opaque batches; it never holds a content key.

Local tables (`data/database/entity/HouseholdEntities.kt`, schema v75):

| Table | Holds |
|---|---|
| `household` | Household id, name and default split (with their winning lamport and signature; split v78), my member uid, my own sharing mode, current epoch, time zone, mailbox cursor, last sent/received |
| `household_member` | Member uid, display name with its profile revision and signature, role, pinned signing and agreement keys, joined/left |
| `household_membership_log` | Signed log entries exactly as received (`body` + `signatures`) |
| `household_entry` | Shared expenses (owner-only revisions, tombstones, author signature); local-only `origin_transaction_id` |
| `household_category` | Household-owned category set (last writer by lamport, editor signature) |
| `household_outbox` | Records waiting to publish, one row per record, with the owner's delay |
| `household_inbox` | Fetched envelopes not yet applied |
| `household_account_share` | Which of my accounts are shared and their delay (v75; never published) |
| `household_budget` | Household-owned monthly limits, one per household category and currency (v76) |
| `household_choice` | My Mine/Ours choice per transaction, over its account's setting (v76; never published) |
| `household_category_map` | Which household category one of my local categories feeds, when not the one of its name (v76; never published) |
| `household_bill` | Household-owned shared bills: name, amount (or varies) and currency, due rule, assignee (v77) |
| `household_event` | Append-only events keyed by occurrence; `BILL_PAID` marks a bill's occurrence paid or skipped (v77); `SETTLEMENT` and `REVERSAL` record money moved between members and take it back; `CONTRIBUTION` puts money toward a goal, with the original amount when converted (v79) |
| `household_goal` | Household-owned shared goals: name, target and currency, optional deadline (v79) |

None of these enter the JSON backup (`HouseholdBackupExclusionTest`). Deleting the `household` row cascades to
the rest; that is only the explicit "delete household" action, never a leave.

**In-place restore.** Before `BackupImporter` replaces personal rows: stop publishing, cancel household work,
wipe `household_outbox` and clear every `origin_transaction_id`. Publishing resumes only after an in-person
[re-pair](#pairing-in-person) and a full catch-up.

## What never leaves the phone

SMS body, sender, bank reference, account number, balance, notes, receipts, local row ids
(`origin_transaction_id`, any `id` column), my sharing mode, and per-account share and delay settings. Only
`EXPENSE` and `CREDIT` transactions from accounts the owner chose are published. A refund publishes as a
negative entry only when the owner links it to the shared expense.

## Primitives

| Use | Primitive |
|---|---|
| Signing key (per device) | ECDSA P-256 with SHA-256, private key in the Android Keystore |
| Agreement key (per device) | ECDH P-256. Keystore `PURPOSE_AGREE_KEY` on API 31+; below that a software key stored encrypted under a Keystore AES key |
| Key derivation | HKDF-SHA256 (RFC 5869) built on `HmacSHA256`; API 26 has no platform HKDF |
| Content encryption | AES-256-GCM, 128-bit tag, random 96-bit nonce |
| Hash | SHA-256 |

P-256 on both keys keeps everything in the platform JCA on API 26, with no new dependency. **Chosen: platform
JCA, no Tink.** `HouseholdKeystoreTest` (instrumented) runs Keystore ECDSA signing, the sealed software
agreement key, HKDF, AES-GCM, an epoch key wrapped to three devices and a two-member log and batch round trip
on the API 26 AVD. Changing a primitive is a protocol version bump, not a silent swap.

Code: `data/household/` (`HouseholdCrypto`, `KeystoreDeviceKeys`, `MembershipLog`, `HouseholdEnvelope`,
`HouseholdRecords`, `HouseholdApply`, `JointFingerprint`). The software agreement key's PKCS#8 bytes live in
`noBackupFilesDir`, sealed under a Keystore AES-256-GCM key with its public key as the AAD, so neither a backup
nor a device transfer carries a usable identity. A phone that made a software key keeps it after an upgrade to
API 31, because the log pins it.

**Encodings.** Public keys are uncompressed SEC1 points (65 bytes). Every received public key (a member's keys,
an ephemeral wrap key) must be exactly 65 bytes, start with `0x04`, lie on P-256 and not be the point at
infinity; anything else is rejected before it is pinned or used in ECDH (NIST SP 800-56A Rev. 3, 5.6.2.3).
Signatures are ASN.1 DER, as Android produces them. Ids are lowercase UUID v4 strings; where uids are sorted or
compared, it is by their UTF-8 bytes, unsigned. Hashes are stored as lowercase hex and compared as raw bytes.
Amounts are plain decimal strings (`BigDecimal.toPlainString()`, a JSON string, never a JSON number) and always
travel with an ISO 4217 currency code. Times are UTC epoch milliseconds.

**Nonces.** Every AES-GCM encryption draws a fresh 96-bit nonce from `SecureRandom`; any other length is
rejected. Never a counter: several
devices encrypt under the same epoch key and a crash can repeat a counter. At couple and family volume this stays
far below the 2^32 messages-per-key bound, and the key rotates on every leave anyway.

## Canonical bytes

Everything that is hashed or signed is built with one encoding, so two phones always produce the same bytes:

- `u8`, `u32`, `u64`: unsigned, big-endian. For v1 clients, `u64` is limited to 0 through 2^63−1. A boolean is `u8`: 0 false, 1 true.
- `bytes(x)` = `u32(len(x)) || x`. Empty `x` is `u32(0)`.
- `str(s)` = `bytes(UTF-8(s))`. An absent optional field is `str("")`.
- `tag(name)` = `str("pennywise-household/v1/" + name)`. Every message starts with its tag, then its fields in
  the order listed. The names:

| `name` | Signed or hashed by |
|---|---|
| `qr` | QR payloads |
| `pair` | Pairing transcript |
| `sas` | 6-digit confirmation code |
| `register` | Mailbox registration |
| `token` | Mailbox token request |
| `log` | Membership log entry body |
| `wrap` | Epoch key wrap (HKDF info and GCM AAD) |
| `batch` | Envelope signature and GCM AAD |
| `entry` | `entry` record signature |
| `category` | `category` record signature |
| `household` | `household` record signature |
| `profile` | `member_profile` record signature |
| `bill` | `bill` record signature |
| `event` | `event` record signature |
| `goal` | `goal` record signature |
| `fingerprint` | Joint-account fingerprint key (HKDF info) and HMAC input |

The tag makes a signature for one purpose useless for any other.

## Pairing (in person)

Both phones are together and online. A is the inviter, B joins. The protocol version byte below is `1`.

1. A asks the mailbox for a challenge (`POST /hh/challenge`), which also picks the `household_id`, and picks
   its mailbox token. A shows **QR1**:

   `Q1 = tag(qr) || u8(1) || u8(1) || bytes(invite_id) || str(household_id) || bytes(challenge) ||
   u64(issued_at) || str(A.member_uid) || bytes(A.sign) || bytes(A.agree) || bytes(A.token_hash)`

   `challenge` is the mailbox's 32 bytes; `token_hash` is the 32-byte SHA-256 of the token's text, which the
   mailbox registration roster carries (see [Mailbox routes](#mailbox-routes)).

   `invite_id` is 16 random bytes. QR1 is single use; A refuses a QR2 more than 5 minutes after `issued_at` on
   its own clock, and the mailbox challenge expires on the same schedule. B doesn't check clocks.
2. B scans QR1 and builds the transcript `T = tag(pair) || bytes(Q1) || str(B.member_uid) || bytes(B.sign) ||
   bytes(B.agree)`. B computes the genesis log entries 0 and 1 (below; they depend only on `T`), signs entry 1
   and the registration bytes, and shows **QR2**:

   `Q2 = tag(qr) || u8(1) || u8(2) || bytes(invite_id) || str(B.member_uid) || bytes(B.sign) || bytes(B.agree) ||
   bytes(B.token_hash) || bytes(sig_B(entry 1)) || bytes(sig_B(register))`
3. A scans QR2, refuses it for another `invite_id`, and checks both of B's signatures.
4. Both phones show `code = u32(first 4 bytes of SHA-256(tag(sas) || T))` mod 1,000,000, as six digits. Both
   people confirm it matches. A mismatch aborts the pairing on both sides.
5. A writes the genesis log (entries 0, 1, 2), registers the household with the mailbox (`POST /hh`), takes a
   token, and uploads the log. B takes its own token (retrying for up to 5 minutes until the household exists),
   fetches the log, checks that entries 0 and 1 are exactly the ones it computed from `T`, verifies and applies
   the rest, and unwraps the epoch key.

QRs are base64url without padding. Each screen also offers the same text to copy and paste ("enter code
instead"), for a phone without a camera; the 6-digit comparison is what makes that safe. Code:
`data/household/HouseholdPairing.kt` (`HouseholdPairingTest`).

**Re-pair** (a member's lost phone, or a restore). The new phone is a new device identity, B′, with a fresh uid;
it never inherits the lost phone's keys, so no one can take over another member's entries. A, a current adult,
shows a QR1 with kind `3` that carries the current head instead of a challenge:

`Q1 = tag(qr) || u8(1) || u8(3) || bytes(invite_id) || str(household_id) || u64(issued_at) || u64(head_seq) ||
bytes(head_hash) || u64(epoch) || str(A.member_uid) || bytes(A.sign) || bytes(A.agree)`

B′ builds `T` the same way, signs `ADD(B′)` at `head_seq + 1` (`prev_hash = head_hash`, the current `epoch`,
`created_at = issued_at`) and shows a QR2 whose registration signature is empty. After the code matches, A
uploads one log envelope with `ADD(B′)`, `REPLACE(lost uid)` and `EPOCH n+1`; on `409` the ceremony restarts.
B′ takes a token, fetches, checks its `ADD` sits at `head_seq + 1` after `head_hash`, and gets a full
[catch-up](#catch-up). The lost uid's entries stay, read-only.

The QR exchange is the authenticated channel; the code catches a wrong or swapped scan. A holds B's signatures
before the codes are compared, but if B aborts, A can at most register a household B's phone never joins:
nothing of B's flows without B's confirmation. The content key never appears in a QR. The household name, time zone and display names travel in A's and B's first
encrypted batch (`household` and `member_profile` records). Each phone stores its entered names
locally at adoption. Until the first successful upload records their signed revisions, sync retries them
from that stored data, including after a process restart. These setup records do not need outbox rows.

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
- `subject_member_uid` is `""` for `EPOCH`, which has no subject.
- `subject_sign` / `subject_agree` are empty when the kind carries no key, and 65 bytes otherwise.
- `epoch` is the epoch the entry belongs to: the new number for `EPOCH`, otherwise the current one (0 before
  the first `EPOCH`).
- `wraps` is empty for every kind except `EPOCH`, where it is `bytes(SHA-256(epoch_key)) || u32(count)`, then
  per recipient `str(member_uid) || bytes(wrapped_key)`, sorted by `member_uid`. The body always ends with
  `bytes(wraps)`. Each `wrapped_key` is exactly 125 bytes with a valid `eph_public`, or the entry is rejected.
- **Signatures** cover the body only, so the hash doesn't depend on who signed. At most 16. Encoded as `u32(count)` then
  `str(signer_member_uid) || u8(key) || bytes(der_signature)` per signer, sorted by signer uid then `key`; a list
  out of order or with a repeat is rejected.
  `key = 0`: the signer's signing key pinned before this entry. `key = 1`: the entry's `subject_sign`, for a
  subject proving the key the entry introduces.

**Kinds and who must sign:**

| Kind | Meaning | Signed by |
|---|---|---|
| `CREATE` | Genesis, `seq 0`; subject is the creator with their keys | Creator (`key 1`) |
| `ADD` | Subject joins with their keys, in person | An existing adult (`key 0`) and the subject (`key 1`) |
| `EPOCH` | New epoch key, wrapped to every current member | Any current adult (`key 0`) |
| `KEY_CHANGE` | Subject rotates their own keys | Subject's old key (`key 0`) and new key (`key 1`) |
| `REPLACE` | Subject's lost phone retired at a re-pair; it carries no keys and must directly follow the `ADD` of the new phone by the same signer | Another current adult (`key 0`) |
| `LEAVE` | Subject leaves | Subject (`key 0`) |
| `REMOVE` | Subject removed (family only; rules arrive with families) | Reserved; rejected in v1 |

Genesis is always `CREATE(A)` at seq 0, `ADD(B)` at seq 1, `EPOCH 1` at seq 2; any other kind there is
rejected. Entries 0 and 1 use
`created_at = issued_at` from QR1, so B can compute and sign entry 1 before A writes anything.

**Verification.** Apply entries in `seq` order. An entry past the head, or an envelope from an author the log
doesn't show yet, waits in `household_inbox` until the log has been fetched to the end; then it is rejected.
Reject an entry whose `prev_hash` isn't the head's hash, whose required signatures are missing, or whose
signatures fail (`key 0` against the signer's pinned signing key, `key 1` against the body's `subject_sign`),
or whose subject is not a member when the kind requires one. A member's keys change only by `KEY_CHANGE`. An envelope carrying a
`KEY_CHANGE` ends with an `EPOCH` that wraps the new content key to the current agreement keys. A
phone drains batches from its old epoch in mailbox order before retiring the old local agreement
key. After the rotation, catch-up carries any missing released records under the new epoch. The
historical signing keys in the log stay available to verify those original signed records;
`LEAVE` and `REPLACE` retire the member and unpin their keys. An `EPOCH` must wrap to exactly the current
members, so an epoch that drops a pinned key without a `LEAVE`, `REPLACE` or `REMOVE` is rejected, as is any
epoch number that doesn't increase by one.

**No forks.** The mailbox keeps the log and checks every entry of a log envelope against it (chain, signers,
signatures) before it advances the head, all or nothing. An envelope that doesn't extend the head gets `409`,
and the author re-checks the entry against the new head, re-signs it and retries. So every phone sees one chain.
A second entry at an already-applied `seq` that is valid against the log just before that `seq`, inside a log
envelope its author (a current member) signed, and signed by a current member with their current signing key,
means the mailbox showed phones different chains: stop syncing the household and tell the user. Anything else is
rejected and syncing goes on, so junk, or a key retired by `LEAVE`, `REPLACE` or `KEY_CHANGE` (a lost phone),
can't stop the household.

**After `REPLACE`** (which directly follows its `ADD` in the same log envelope) **or `KEY_CHANGE`**, the same
log envelope ends with `EPOCH n+1` wrapped to the updated members, so the old key's epoch key stops being used. A phone that sees itself retired stops publishing and tells its owner.

**Epoch keys.** The epoch key is 32 random bytes. To wrap it for a recipient: generate an ephemeral P-256 key,
`ikm = ECDH(eph, recipient.agree)` as the 32-byte big-endian X coordinate, left-padded with zeros,
`info = tag(wrap) || str(household_id) || u64(epoch) || str(recipient_uid)`,
`kek = HKDF(ikm, salt = 32 zero bytes, info, 32)`, then AES-256-GCM (12-byte random nonce, 128-bit tag) over
the 32-byte epoch key with `AAD = info`. `wrapped_key = eph_public (65) || nonce (12) || ciphertext+tag`. The wrap
is authenticated by the `EPOCH` entry's signature; the unwrapper validates `eph_public` before ECDH. A wrap that
doesn't open, or opens to a key whose SHA-256 isn't the one the entry carries, means a signer handed members
different keys: stop syncing the household as for a fork. Phones
don't store epoch keys in Room; they unwrap them from the log with their agreement key and cache them in memory.

## Envelopes

The unit of upload. Two kinds:

| `kind` | Payload |
|---|---|
| `1` records | AES-256-GCM under the epoch key: owner and household records |
| `2` log | Plaintext, signed log entries. Readable by the mailbox: member uids, public keys, epochs, wrapped keys |

Log envelopes are plaintext because a joining or replaced phone needs them before it holds any epoch key.

**Wire layout:** `u8(version = 1) || u8(kind) || str(household_id) || u64(epoch) || str(author_member_uid) ||
str(batch_id) || bytes(nonce) || bytes(payload) || bytes(signature)`. For a log envelope `nonce` is empty and
`payload` is the log entries (`u32(count)`, then `bytes(body) || bytes(signatures)` each), `epoch` is the
author's current epoch before them, and the receiver checks the signature against the author's keys as the log
stands after them (genesis pins the author; a `LEAVE` retires its own author). A log envelope is applied all or
nothing, and one with a `REPLACE` or `KEY_CHANGE` must end with an `EPOCH`. For records, `payload` is the GCM ciphertext with its
tag.

**Signature:** `sig_author(tag(batch) || u8(version) || u8(kind) || str(household_id) || u64(epoch) ||
str(author_member_uid) || str(batch_id) || bytes(h))`, where `h = SHA-256(bytes(nonce) || bytes(payload))`
over those two length-prefixed wire fields and nothing else. For records the GCM AAD is the same bytes without
`bytes(h)`.

**Plaintext** of a records envelope: `u32(len(json)) || json || zero padding`, padded so the whole plaintext is
the smallest of 1, 4, 16, 64 or 256 KiB that fits; a receiver rejects any other plaintext size. Larger content
splits across envelopes. The JSON is
`{"v":1,"records":[…]}`, each record tagged by `type`. Byte fields (`sig`) are base64url without padding; an
absent optional field is `""`.

| `type` | Fields |
|---|---|
| `entry` | `uid, author, revision, tombstone, amount, currency, merchant, category, occurred_at, paid_by, split_rule, fingerprint, sig` |
| `category` | `uid, name, lamport, edited_by, tombstone, sig` |
| `household` | `name, time_zone, lamport, edited_by, split, sig` (household-owned); typed `household_split` when `split` isn't `""` |
| `member_profile` | `member_uid, display_name, revision, sig` |
| `budget` | `uid, category, currency, amount, lamport, edited_by, tombstone, sig` (household-owned) |
| `bill` | `uid, name, amount, currency, first_due, every_months, assignee, lamport, edited_by, tombstone, sig` (household-owned) |
| `event` | `uid, kind, author, skipped, amount, currency, at, sig, original_amount, original_currency` (append-only, keyed by occurrence); typed `event_fx` when the original isn't `""` |
| `goal` | `uid, name, amount, currency, deadline, lamport, edited_by, tombstone, sig` (household-owned) |
| `catchup_request` | `request_id` |
| `snapshot_part` | `request_id, snapshot_id, for, part, of, records` (full catch-up) |

Every record but the last two carries its writer's `sig`, so a full catch-up can relay it without the sender
vouching for it:

- `entry`: `tag(entry) || str(household_id) || str(uid) || str(author) || u64(revision) || u8(tombstone) ||
  str(amount) || str(currency) || str(merchant) || str(category) || u64(occurred_at) || str(paid_by) ||
  str(split_rule) || str(fingerprint)`. `category` is the `household_category` uid. `fingerprint` is `""` unless
  the entry comes from a joint account (see [Joint accounts](#joint-accounts)). `paid_by` is `""` for the author,
  the only payer v1 writes. `split_rule` is the payer's share in whole percent (`"60"`), `"joint"` for joint money
  (no one owes), or `""` for half each; see [Settle-up](#settle-up).
- `category`: `tag(category) || str(household_id) || str(uid) || str(name) || u64(lamport) || str(edited_by) ||
  u8(tombstone)`.
- `household`: `tag(household) || str(household_id) || str(name) || str(time_zone) || u64(lamport) ||
  str(edited_by) [|| str(split)]`. `split` is the household's default split, `{member uid}:{percent}` that member
  bears (`0`–`100`, no leading zeros), or `""` for half each; `""` is left out of the signed bytes, so a name
  signed before the split existed still verifies. A record with a split goes as type `household_split`, which
  builds from before the split skip as unknown instead of failing its signature and dropping the whole batch.
- `member_profile`: `tag(profile) || str(household_id) || str(member_uid) || str(display_name) || u64(revision)`.
- `budget`: `tag(budget) || str(household_id) || str(uid) || str(category) || str(currency) || str(amount) ||
  u64(lamport) || str(edited_by) || u8(tombstone)`. `category` is the `household_category` uid; `amount` is the
  month's limit, a plain decimal like an entry's.
- `bill`: `tag(bill) || str(household_id) || str(uid) || str(name) || str(amount) || str(currency) ||
  str(first_due) || u32(every_months) || str(assignee) || u64(lamport) || str(edited_by) || u8(tombstone)`.
  `amount` is `""` when it varies; `first_due` is an ISO date (`2026-01-31`) in the household time zone, and the
  bill is due then and every `every_months` months after (a day past a short month's end falls on its last day:
  31 Jan, 28 Feb, 31 Mar). `assignee` is the member uid whose phone reminds.
- `event`: `tag(event) || str(household_id) || str(uid) || str(kind) || str(author) || u8(skipped) || str(amount) ||
  str(currency) || u64(at) [|| str(original_amount) || str(original_currency)]`. The original pair is in the signed
  bytes only when either isn't `""`, so an event signed before goals still verifies, and such a record goes as type
  `event_fx`, which builds from before goals skip as unknown instead of failing its signature and dropping the
  batch. `uid` names the occurrence and depends on `kind` (later layers add theirs):
  - `BILL_PAID`: `bill:{bill uid}:{due date}`. The bill's amount when fixed; a skip has `skipped` set and `amount`
    and `currency` empty.
  - `SETTLEMENT`: `settle:{from member uid}:{to member uid}:{random uuid}`, "from paid to" a positive `amount` in
    `currency`, whole in its minor unit (no fraction of a fil or cent), money that already moved in the bank or
    as cash. Either member may record it.
  - `REVERSAL`: `reversal:{settlement uid}`, or `reversal:{contribution uid}:{member uid}`, with no amount.
    Both members may undo a settlement and converge on one reversal. A goal contribution is only undone by a
    reversal signed by its contributor, even if the reversal arrives first.
  - `CONTRIBUTION`: `goal:{goal uid}:{random uuid}`, a positive `amount` in the goal's `currency`, whole in its
    minor unit, that its author put toward the goal. One made in another currency carries what was put in as
    `original_amount` and `original_currency`; `amount` is then its conversion, made and frozen by the author's
    phone, so every phone shows the same saved figure.
- `goal`: `tag(goal) || str(household_id) || str(uid) || str(name) || str(amount) || str(currency) || str(deadline) ||
  u64(lamport) || str(edited_by) || u8(tombstone)`. `amount` is the target; `deadline` an ISO date or `""`.

  An event carries an amount only, never a transaction, merchant or account.

Unknown record types and fields are ignored, so later layers can add their own.

**Receiving** an envelope, in mailbox order:

1. Drop it if `household_id` isn't ours. `household_inbox` is keyed by `batch_id`, so a batch fetched twice is
   stored once; one fetched again after it was applied is harmless because applying is idempotent.
2. Verify the signature against the author's current signing key: one rotated away by `KEY_CHANGE` signs nothing
   new. Unknown author: wait (see [Verification](#membership-log)). Bad signature: reject.
   An author retired by `LEAVE` or `REPLACE` is accepted only for envelopes before that log entry in mailbox
   order.
3. Records envelope with an unknown epoch: keep it in `household_inbox` until the log catches up (checked before
   the signature, since a key brought in by `KEY_CHANGE` comes with a new epoch). A past epoch is rejected: the
   mailbox refuses uploads under a retired epoch, so in mailbox order a batch after the rotation can't use one.
4. Decrypt and apply, then delete it from the inbox.

**Apply rules:**

- Every record names its writer (`author`, `edited_by`, `member_uid`). A record sent directly must be signed
  by the envelope author's current pinned signing key. An active member relaying a `snapshot_part` can
  include a record signed by any key that the log once pinned for that original writer, including retired
  writers and keys. A historical signing key never authorizes a new envelope.
- `entry` is owner-only. A uid first seen with one author never changes author. A member learns a uid only
  from its author's batch, so in mailbox order the author is always first; a copy of the uid under another
  author is ignored on every phone. A higher `revision` replaces
  the wire fields (local-only columns such as `origin_transaction_id` stay), a lower one is ignored, and an equal
  one replaces the row only when its signature bytes are higher (unsigned), so two different bodies at one
  revision resolve the same everywhere and a replay is a no-op. Deletes are tombstone revisions. So duplicate, replayed and out-of-order delivery all
  converge. An entry is ignored unless `amount` is a plain decimal that re-encodes to itself (at most 18
  integer and 8 fraction digits, no leading zeros), `currency` is three upper-case letters and `occurred_at` is
  not negative, so a stored row always re-signs to the same bytes.
- `category`, `household` and other household-owned records: highest `(lamport, edited_by, signature bytes)` wins. A phone's next
  lamport is one more than the highest it has seen. The time zone comes from the creator's first `household`
  record. A phone keeps that signed creation record even after a rename, so catch-up relays it before
  the winning name. Every later `household` record must repeat the established zone.
- `member_profile`: owner-only; a higher `revision` wins (ties as for `entry`), and the first is 1.
- `budget`: household-owned, as `category`. It is ignored unless its `uid` is the one derived from its `category`
  and `currency` (below), so one line can't split into rival rows, and its `amount` is a canonical, non-negative
  plain decimal with a three-letter currency.

- `bill`: household-owned, as `budget`, so a reassign or an end made offline settles to one assignee on every
  phone. Ignored unless its name is 1–80 characters, `amount` is `""` or a canonical non-negative plain decimal,
  `currency` three letters, `first_due` an ISO date with a four-digit year that re-encodes to itself and
  `every_months` 1–12. Ending a
  bill is a tombstone; its events stay.
- `event`: append-only. Of two records for one occurrence (both phones marked it offline) a payment beats a skip,
  then the earliest `at` wins, then the lower author uid, then the higher signature, so every phone keeps the same
  one. A `SETTLEMENT` or `CONTRIBUTION` is the exception: only its author mints its random uid, so the first one
  stored stands and any later record for that uid is ignored (undoing it is a `REVERSAL`). Only a `CONTRIBUTION`
  may carry an original amount: a positive canonical decimal in another three-letter currency than `currency`. Ignored when `kind` is unknown, `uid` doesn't fit the kind (above; a settlement naming one member twice
  doesn't), the amount and currency don't come together (none for a skip or a reversal; a positive one, whole in
  its currency's minor unit, for a settlement), or `at` is before 2026-01-01T00:00Z (a clock that never set would
  win forever).
- `household`'s `split`, when not `""`, must be `{uuid}:{0–100}`, or the record is ignored.
- `goal`: household-owned, as `bill`. Ignored unless its name is 1–80 characters, `amount` a canonical positive
  plain decimal, `currency` three letters and `deadline` `""` or an ISO date as a bill's `first_due`; a record that
  changes a stored goal's `currency` is ignored. Removing a goal is a tombstone: it is no longer shown, its
  contributions with it, though their events stay.

**Derived uids.** A category a phone creates from one of its own category names has
`uid = UUID v3("pennywise-household/category/" || lowercase(trim(name)))`, so two phones that both share
"Groceries" make one category, not two; the first `lamport` is 1 and ties settle as for any household-owned
record. A budget line's `uid = UUID v3("pennywise-household/budget/" || category_uid || "/" || currency)`.
Categories made any other way may use any uid.
- Applying never touches personal tables. A partner's entry never enters my totals, budgets, analytics, AI
  context or the MCP relay.

## Joint accounts

Bank SMS for a joint account can reach one phone, or both minutes apart. One member publishes each joint account;
the fingerprint is the safety net when both did, or one SMS came in two wordings.

- **Key:** `fk = HKDF(epoch_key, salt = 32 zero bytes, info = tag(fingerprint) || str(household_id), 32)`,
  from the epoch key current when the entry is first published, never the epoch key itself.
- **Value:** lowercase hex `HMAC-SHA256(fk, tag(fingerprint) || str(lowercase(trim(bank))) || str(last4) ||
  str(amount) || str(currency) || str(direction))`, where `amount` is the parsed amount with trailing zeros
  stripped (so `Rs.500` and `Rs.500.00` match), `currency` is upper case and `direction` is the parsed
  transaction type (`EXPENSE`, `CREDIT`). It travels only inside the ciphertext, signed with the entry, and is
  computed once: later revisions repeat it. It hides the bank and last 4 from the mailbox, not from members: a
  member holding the epoch key can test guesses. That is why it is set only for a joint account, whose bank and
  last 4 its owners already share.
- **Match:** two live entries by *different* members with the same fingerprint and `occurred_at` (the parsed
  time) within 60 minutes are a *suggested duplicate*. Nothing is merged automatically, and one member's own
  entries are never paired: their phone has already de-duplicated its SMS, so two of them are two purchases.
- The time window is checked on `occurred_at`, not hashed into buckets, so two reports straddling a bucket edge
  still match. Entries first published under different epochs don't match; rotations happen only at a leave or
  re-pair, so that only costs a suggestion.

`JointFingerprintTest` runs the synthetic fixture through the real parsers: the same SMS on both phones minutes
apart and two wordings of one debit are suggested; one member's two identical purchases and a missing SMS are
not; two genuine identical purchases on one joint card, one by each member, are suggested too, which is why
nothing is merged.

## Publishing

- My own entry is written to `household_entry` and queued in `household_outbox` with `not_before` set by the
  account's delay: now, 15 minutes, or null, which holds it until the owner taps. Only rows with `not_before` set
  and passed upload. One outbox row per record; a later edit replaces it.
- Each upload attempt seals a new batch (new `batch_id`, current epoch, the records' current state, each entry's
  `revision` bumped and re-signed), stamps that `batch_id` on the rows it took, uploads, then deletes rows with
  that `batch_id`. Stamping is conditional on the queue row that supplied the sealed revision. An
  edit replaces that queue row, so a late stamp or acknowledgment cannot consume the edit. The mailbox's `batch_id` idempotency covers resending those exact bytes. A batch that landed
  twice under two ids is harmless: applying is idempotent. A later edit replaces the row with `batch_id`
  cleared, so it goes in a later batch and a stale ack can't delete it.
- A rejected attempt does not count as publication. If no upload could have reached the relay, a deleted
  draft is dropped. After an acknowledgment or an unknown outcome, a redacted tombstone removes any
  copy the relay might have delivered.
- Only the current epoch encrypts. Batches are sealed at upload time, so a rotation needs no resealing; a `409`
  for a retired epoch means sealing again.

## Settle-up

Who owes whom, per currency, from the household tables alone, so both phones agree:

- Each live, counted entry (the month's rules: not my unsent ones, not the later of a suggested duplicate) is paid
  by `paid_by` (the author when `""`). The other member owes the rest of it after the payer's share, rounded down
  to the currency's minor unit, so the payer keeps the remainder. `"joint"`, or a rule this version can't read,
  owes nothing.
- A `SETTLEMENT` that isn't reversed moves its amount the other way. Every figure stays in its own currency: no
  conversion, no blended total.
- A new entry takes the household default as the payer's share when it's first queued; changing the default
  never reprices an entry already made. The author can override one entry's split (our default, half each, or
  joint money), which re-sends it like an edit.
- **Changed after settling:** `household_entry.edited_at` (local only, v78) is when this phone stored a change of
  an entry's amount, currency, payer or split after it had left its author's phone. An entry dated before the
  latest settlement in its currency and changed after it is shown as "changed after settling"; a later
  settlement clears that.

## Shared goals

- A goal's saved amount is the sum of its `CONTRIBUTION` events that aren't reversed and are in the goal's
  currency; one in any other currency (only a malformed peer sends one) is left out, never converted or summed.
  The same sum per author is what each member put in, shown to every adult.
- Conversion happens once, on the contributing phone, with the app's exchange rate at that moment, rounded once to
  the goal currency's minor unit (as a settlement's). The phone records it only when the result is an amount the
  partner's phone accepts, so both count it. No phone converts a contribution it received.
- The goal's currency is chosen when it is made and never changes, so contributions keep counting.
- The goal's name is shared as typed; saving a goal with nothing changed sends nothing, so it can't undo a
  partner's edit or removal.

## Leave

Leaving works offline and needs nobody's approval.

1. Stop publishing at once, in one transaction: set `left_at` on my member row, wipe `household_outbox`, and
   queue a signed `LEAVE` as its only row. Cancel household work and abandon in-flight uploads.
2. Upload the `LEAVE` when online. On `409`, re-sign it against the new head and retry. The mailbox revokes
   this device's token as it accepts the `LEAVE`. The household rows stay, so the leaver keeps what was already
   decrypted. Shared data can't be recalled, and setup says so.
3. Peers that apply the `LEAVE` stop accepting the leaver's envelopes and hold their own publishing until the
   next `EPOCH` (sealing refuses while a rotation is due), so nothing new is sealed under a key the leaver holds. If two or more members remain, the one
   with the lowest member uid appends `EPOCH n+1` wrapped to the rest (a `409` loser drops its own).
4. If one member remains, the household has ended: that phone stops publishing, wipes its outbox, keeps what it
   has read and offers to delete it, which also deletes the mailbox household.

## Catch-up

- **Ordinary:** fetch after the stored cursor until `has_more` is false, apply, then ack the last cursor.
- **Offline past expiry:** the mailbox drops records envelopes 45 days after upload, or once every device acked.
  Log envelopes are never dropped, so the log can always be fetched in full. A fetch with an expired cursor gets
  `410 {resume}`, a cursor just before the oldest batch still held. The phone stores `resume` as its cursor,
  sends a `catchup_request` with a fresh `request_id`, and keeps fetching normally. The answer is uploaded after
  the request, so it arrives past `resume`. The phone re-sends the request on each sync until every part of one
  `snapshot_id` for its `request_id` is applied.
- **Full catch-up** (re-paired phone or expired cursor): the answering peer seals one snapshot under a fresh
  `snapshot_id`: `snapshot_part` records (`for` = the requester) with every released entry and household-owned
  record and every profile, tombstones included, under the current epoch, each relayed exactly as signed. A
  held first upload is left out. A held edit does not replace the last mailbox-confirmed signed record
  in the snapshot. The receiver establishes the time zone from the creator-signed initial household record
  before any later household metadata. A paused or departed phone answers nothing. The receiver applies the records
  through the normal rules, so a partial or repeated snapshot is harmless. That a retired author's entry
  revision predates their retirement is the sender's word; it can only replay or withhold what the author
  really signed.
- **Scope comes from the log, not the request:** a member present since genesis, or re-paired (an `ADD`
  directly followed by a `REPLACE`), gets everything. Anyone else gets household-owned records and their own
  entries; the family rule for later adults arrives with families.
- **Lost phone:** re-pair the new phone in person with a surviving member (see
  [Pairing](#pairing-in-person)), who appends `ADD`, `REPLACE` and `EPOCH n+1` and sends a full catch-up; the
  mailbox revokes the lost phone's token as it accepts the `REPLACE`. If every phone is gone, the shared log is
  gone. There are no recovery codes.

## Mailbox routes

A separate Worker from the AI relay (`household-relay/`, whose README is the wire reference), one SQLite-backed
Durable Object per household. The server sees household ids, mailbox device ids, sizes, timing and IP addresses, along with membership metadata in plaintext log envelopes. The content key and spending records stay encrypted. The mailbox address is set like the AI relay's
(PennyWise's, or a self-hosted one); debug builds use a local `npx wrangler dev` at `http://10.0.2.2:8787`.

How the phone uses it (`HouseholdMailbox`, `HouseholdSync`):

| Route | Use |
|---|---|
| `POST /hh/challenge` | Pairing: the mailbox picks the `household_id` (32 hex characters) and a challenge |
| `POST /hh` | Pairing: each phone picks its own bearer token and signs the roster of `device id + SHA-256(token)` under the challenge; the token is kept sealed under a Keystore key (`household.mailbox_token`) |
| `PUT /hh/:id/batch` | One envelope as `u32(len) \|\| envelope \|\| zero padding`, exactly 1, 4, 16, 64 or 256 KiB; `X-Epoch` is the envelope's epoch. A records batch carries at most 60 KiB of JSON so its framed envelope fits the largest bucket |
| `GET /hh/:id/batch?after=` | Pages until `more` is false; the cursor is the last `seq` received, stored in `household.mailbox_cursor`. A device never gets its own batches back |
| `POST /hh/:id/ack` | After everything fetched is applied |
| `DELETE /hh/:id/device` | Leave, after the `LEAVE` is uploaded; the token stops working |

Differences from the routes this doc first sketched, and what the phone does instead:

- **No `410 {resume}`.** Expiry is detected on the phone: if the last complete fetch (`household.last_received_at`,
  or the household's creation when there was none) was 44 or more days ago, it opens a `catchup_request` before
  recording the new fetch and sends it on every sync until one snapshot for it is applied.
- **Log envelopes expire too.** The mailbox can't tell them apart, so a phone offline past 45 days can miss a
  `LEAVE`. In a couple that only strands it publishing to a mailbox nobody else reads (the leaver's token is
  revoked and unread batches are pruned); a durable log route is needed before families (M6).
- **No server-side log check or `409`.** The mailbox stores log envelopes like any other. Two members appending
  at one `seq` at the same moment show up as a fork and stop the household on both phones. In a couple this needs
  both to leave at once; the check must move into the mailbox before families (M6).
- **No add-device route.** A re-paired phone can't get a token for an existing household, so the kind-3
  re-pair above isn't built. Until the mailbox has that route, a replacement phone (or one stopped by a
  restore) pairs again from scratch: the remaining member leaves, both remove the ended household and pair a
  new one. What was shared before stays only on the phones that still have it until they remove it.
- A `401` once the log exists means the token is gone (I left, or the household was deleted): syncing stops.

## Sync client

- **Account settings** (`household_account_share`, local only, never published or backed up): per account
  (`bank_name`, last 4; `""` for transactions without one), shared or not and the delay `NOW`, `DELAY_15` or
  `ASK`. All off by default. Turning sharing on records `shared_since`; only transactions created after it (and
  after joining the household), dated no more than a day before it, are published, so a rescan of old SMS isn't
  backfilled.
- **Publishing** compares my shared `EXPENSE`/`CREDIT` transactions with my live entries whenever the
  transactions table changes, instead of hooking each write path (`HouseholdPublisher`). An edit to a published
  entry goes out at once; a delete, or a change to a type that never publishes, is a tombstone. Turning an
  account off drops what it still holds (pending edits included) and recalls nothing; a new delay applies to what
  hasn't gone out yet, counted from when it was queued (`ASK` holds it; what `ASK` held stays held after a switch
  to a shorter delay, each waiting for its own tap). Pairing a
  new household starts every account off. A merchant goes out with every word of 4+ digits masked, so a reference
  or account number in a narration doesn't leave the phone. An entry keeps its signature only once the mailbox
  took that revision, so catch-up never relays one that didn't go out. The Play build shares only rows that came
  from no SMS or bank notification until Play allows more; F-Droid and debug builds share both. CSV imports and
  recurring posts pass that gate too, so a positive manual-entry mark is needed before a Play pilot.
- **Mine / Ours** (`household_choice`, local only): one transaction marked Ours goes now whatever its account's
  setting (behind the same Play gate, and never while paused), one waiting for "ask me" included; marked Mine it
  is dropped if it never left and tombstoned if it did. An "ask me" hold raises a notification that names no
  amount, merchant or person; the choice is made on the Household screen or the transaction.
- **Categories:** each entry carries the household category its local category maps to: the one of the same
  name (derived uid) unless `household_category_map` says otherwise. Changing the map re-sends my live entries
  with the new category. A category this phone made goes out, signed, in its own batch just before the first
  entry or budget that names it; one only a held entry names stays on the phone.
- **Budgets** are edited by either adult: a new `lamport` one past the highest this phone has seen, queued like
  an entry (outbox kind `BUDGET`, due now). When the upload finds that a partner's later edit replaced mine, it
  sends nothing for it.
- **Bills** are added, edited, reassigned and ended by either adult like budgets (outbox kind `BILL`, due now).
  Mark paid / skip writes the occurrence's `event` (outbox kind `EVENT`, due now) unless one is already stored;
  one a partner's earlier mark replaced is not sent. Bills go out while paused, like budgets; marks don't (a
  payment is mine to share): none can be made, and one queued before waits for resume.
  The next due occurrence is the latest one up to today if nobody marked it (overdue when before today), else the
  next unmarked one; an older unmarked one is left behind. **Reminders:** each phone works out its own from the
  replicated rows; the daily check at 9 AM household time posts one notification on the assignee's phone for
  its unmarked bills due tomorrow in the household time zone, naming no bill, amount, merchant or person. After
  every fetch, and after a local mark or edit, the reminder is updated or removed, and from 9 AM household time it is posted for
  an occurrence this phone hasn't reminded about yet (a hand-over), so once both phones synced a reassign leaves
  exactly one. Leaving, a restore or removing the household takes it away. A bill's name goes out with account
  and reference numbers masked, as a merchant does. The bills say when the last complete fetch is over an hour old, or a catch-up is still arriving.
- **Settle-up** (see [Settle-up](#settle-up)): marking a balance settled writes a `SETTLEMENT` event, undoing it a
  `REVERSAL` (outbox kind `EVENT`, due now, held while paused like a bill mark). Changing the default split
  re-sends the `household` record with a new lamport (outbox kind `HOUSEHOLD`), as an edit of a budget would. A
  joiner can't change it before the inviter's name arrived, which a record with an empty name would blank. Whether
  this phone shows settle-up is my own choice, kept on the phone: on by default, off when my mode is one pot.
- **Goals** are added, edited and removed by either adult like bills (outbox kind `GOAL`, due now; they go out
  while paused). A contribution or its undo is an `event` (outbox kind `EVENT`, due now, held while paused like a
  bill mark: it is mine to share).
- **Fixes on the Household screen:** "Add a missing charge" writes a household-only entry with no transaction
  behind it (`household_entry.manual`, local), sent now. "This is a duplicate" takes back one of my own entries
  like Mine. Of two entries suggested as duplicates (see [Joint accounts](#joint-accounts)) the later by
  `(occurred_at, uid)` isn't counted in the month until one owner tombstones theirs or publishes a revision
  without the fingerprint. The month follows the household time zone; totals are per currency, never blended.
  My entries that never left the phone (`revision` 0, still queued: held or waiting out a delay) aren't counted
  either, so both phones show the same month and Mine can still take them back.
- **Pause** (local, quiet): account settings and the outbox stay on the phone. Previously queued spending keeps
  its approval state. Paused phones do not publish live expenses or answer catch-up. Resume moves the sharing
  boundary forward while retaining eligible queued spending, and requests a sync even if no account shares
  automatically. A mode of "one pot" turns every account on, each keeping its delay; an account first seen
  later starts off like any other. The mode is never published.
- **Joiner's first log:** B keeps the hashes of entries 0 and 1 it computed at pairing; a log that opens with
  anything else stops syncing as a fork (step 5 of [Pairing](#pairing-in-person)).
- **Setup records:** the first sync after pairing sends my `member_profile` (revision 1), and the inviter's
  `household` record (name and time zone, lamport 1), once each.
- **When:** a sync as soon as something is due (expedited on Android 12+, ordinary work below), one at a delayed entry's due time (which starts the
  expedited one), on every app open, and every 15 minutes. Failures back off exponentially (WorkManager).
- **Fork, identity, restore, end** stop syncing for good on this phone (`household.sync_stopped`): a fork; keys
  or token that aren't the ones that paired (a device transfer); an in-place restore; or being replaced or the
  last member left. Only a re-pair resumes.
