# Backup & Restore Format

PennyWise exports the full local database + user preferences to a single JSON
file and can restore it later, on the same or a newer app version. This
document is the **contract** for that format: how it stays compatible across
versions, and the rules you must follow when you change anything it touches.

> TL;DR: every backup-serialized field **must have a Kotlin default value**.
> That single rule is what makes old backups restorable forever. A CI test
> (`BackupSchemaGuardTest`) enforces it twice: once for the wrapper models, and
> once against a pinned required-fields baseline for every Room entity — so an
> entity that gains a new non-defaulted column fails CI too.

## Where it lives

| File | Role |
|------|------|
| `data/backup/BackupModels.kt` | The wrapper schema (`PennyWiseBackup`, `DatabaseSnapshot`, `PreferencesSnapshot`, …). All `@Serializable`, all fields defaulted. |
| `data/backup/BackupSerializers.kt` | The `backupJson` instance + custom serializers for `BigDecimal` / `LocalDate` / `LocalDateTime`. The one source of truth for serialization behavior. |
| `data/backup/BackupExporter.kt` | Reads the DB → builds `PennyWiseBackup` → `backupJson.encodeToString`. |
| `data/backup/BackupImporter.kt` | `backupJson.decodeFromString` → inserts into the DB (MERGE or REPLACE_ALL), remapping foreign keys and skipping bad rows. |
| `data/backup/BackupReceipts.kt` | Receipt photos: collect (export), path-safety check + restore (import). |
| `data/database/entity/*.kt` | The Room entities are serialized **directly** (each is `@Serializable`). |
| `test/.../backup/BackupModelsTest.kt` | Round-trip + backward/forward compatibility regression tests. |
| `test/.../backup/BackupSchemaGuardTest.kt` | CI guard: every wrapper-model field has a default. |

## The compatibility contract

The backup is (de)serialized with **kotlinx.serialization**, configured in
`BackupSerializers.kt` to be tolerant in both directions:

- **Backward compatible** (old backup → newer app): a key the older app didn't
  write is simply **missing**. Because every field has a Kotlin default,
  kotlinx fills the default instead of throwing. `coerceInputValues = true`
  also turns a present-but-`null` value on a defaulted field into the default.
- **Forward compatible** (new backup → older app): a key the newer app added is
  **unknown** to the older app. `ignoreUnknownKeys = true` drops it silently.

This is why the historic bug (issue #414) happened and why it's now fixed:
the old code used **Gson**, which constructs objects with
`Unsafe.allocateInstance` and **ignores Kotlin default values entirely**. An
older backup missing a newer non-null column (e.g. `subscription.billingCycle`,
`subscription.direction`) deserialized that field as `null` under a non-null
type, and the insert then crashed — aborting the whole restore. kotlinx honors
the defaults, so the same backup now restores cleanly.

### Wire-format details (do not change without a version bump)

The custom serializers emit **byte-identical** output to the legacy Gson
adapters, so backups remain readable across the Gson→kotlinx switch in both
directions:

| Type | JSON representation |
|------|---------------------|
| `BigDecimal` | plain decimal string, `toPlainString()` (e.g. `"499.00"`) |
| `LocalDateTime` | `ISO_LOCAL_DATE_TIME` string (e.g. `"2024-01-02T10:15:30"`) |
| `LocalDate` | `ISO_LOCAL_DATE` string (e.g. `"2024-01-02"`) |
| enums | the constant **name** (e.g. `"EXPENSE"`) |
| entity field keys | the Kotlin **property name** (camelCase, e.g. `merchantName`) |
| wrapper-model keys | explicit `@SerialName` (snake_case, e.g. `merchant_mappings`) |

Format string lives in `PennyWiseBackup.CURRENT_FORMAT` (`"PennyWise Backup v1.3"`).
Imports accept any `PennyWiseBackup.COMPATIBLE_PREFIX` (`"PennyWise Backup v1"`).

## Deleted SMS transactions (#1690)

A FULL export also writes each soft-deleted transaction that has an `smsBody`
into `database.transactions`, as an ordinary row with `"isDeleted": true`. Its
links are cleared (`loanId`, `loanContribution`, `lentSharesTotal`,
`receiptPath`, `groupId`, `transferPairId`, `reimbursementStatus`,
`reimbursedById`, `refundedTotal`, `refundLinkedTotal`). It keeps its `DELETED_<id>_` hash, `smsBody`, `smsSender`
and `dateTime`, which the rescan uses (`getAnyBySms`) to skip an SMS the user
deleted. Without the record, "Scan all messages again" after a restore would book
the SMS again. Deleted manual rows are not exported: a rescan can't recreate them.
MASKED and ANONYMOUS exports redact `smsBody`, so they don't include deleted rows.

- Statistics, the date range, child tables (splits, tags, rule applications,
  loan shares) and receipts cover live rows only.
- Import writes these rows as deleted, after the live rows. They aren't counted,
  and no child, reimbursement link, goal contribution or merged balance row is
  mapped to them. A full restore keeps the row id, as for every row. A merge uses
  a new id. A repeated merge is ignored by the unique hash.
- Older apps also restore the row as deleted: since the first backup version
  (2.15.x), the importer has inserted the decoded entity unchanged, including `isDeleted`. Their
  "imported" count includes these rows. The iPhone reader rejects `isDeleted` rows,
  so the iPhone import preview counts them as skipped.

## Receipt photos (v1.3, #839)

Receipt images are embedded in the same JSON file, so there is still exactly
one file format and every v1.x app can read it (older apps ignore the key):

```json
{
  "_format": "PennyWise Backup v1.3",
  "metadata": { "statistics": { "total_receipts": 1 } },
  "database": { "transactions": [ { "receiptPath": "receipts/receipt_1727.jpg" } ] },
  "receipts": [
    { "path": "receipts/receipt_1727.jpg", "data_base64": "/9j/4AAQ..." }
  ]
}
```

- `path` is the transaction's `receiptPath` (relative to `filesDir`);
  `data_base64` is the file's bytes, standard Base64. Both defaulted to `""`.
- **Export** includes receipts only when the caller opts in and only for `FULL`
  exports. Settings has one toggle per path: *Include receipts* for
  manual export (pref `export_include_receipts`, default **on**) and for
  Automatic Folder Backup (pref `folder_backup_include_receipts`, default
  **off**: it runs daily). Missing/unreadable files are skipped and logged.
  A receipt is a JPEG photo or a PDF (`receipts/receipt_<ms>_<n>.pdf`, copied as
  is). Photos always go in, with no size cap, as before PDFs. A PDF over 5 MB
  (`ReceiptFiles.MAX_RECEIPT_BYTES`), or one that would take the backup past
  50 MB of PDFs (`BackupReceipts.MAX_TOTAL_BYTES`), is left out, and the export
  message (or, for the daily folder backup, its "Last backup" line) says how many.
- **Import** treats `path` as untrusted: only `receipts/<name>` that resolves
  (canonically) directly inside `filesDir/receipts` is written. Absolute paths,
  `..`, nested dirs and backslashes are rejected. A receipt is written only if a
  transaction in the DB after the import points at that path (so a merge
  restores exactly the photos of the rows it kept), and an existing file is
  never overwritten. Runs after the DB transaction commits. A PDF over 5 MB is
  skipped: by its `data_base64` length before decoding, then by its decoded
  size. The import message counts it only when no file is already at that path
  (a merge onto the same phone keeps the copy it has). Photos restore at any size.
- A transaction whose `receiptPath` file is missing shows "Receipt photo not
  included in this backup" on its detail screen.

### iPhone receipt files

The iPhone app stores one receipt per transaction in its private Application
Support directory. Photos are resized and saved as JPEG without location or
camera metadata. The app accepts unlocked PDFs up to 5 MiB and 300 pages. The receipt can
only be opened while amounts are visible. Removing an attachment leaves the
transaction intact.

Native iPhone v12 backups can carry a `receipts` array with `transactionIndex`
and base64 `data`. The index refers to the zero-based position in the file's
transaction list. Room row IDs and filenames never appear in the archive.
Exports include at most 5 MiB per receipt and 50 MiB of receipts total and
report any omitted files. The share copy uses iOS file protection and is
removed from temporary storage when sharing finishes.

The import preview validates the attachment content and its unique, in-range
transaction index before writing anything. After the ledger commits, the app
uses the new transaction IDs in insertion order to restore files and remove
attachments for the rows replaced. A failed ledger transaction leaves the
current receipt files intact. A filesystem error after a successful ledger
restore is reported separately. An older iPhone backup has no receipt bytes
to restore.

Android merge accepts JPEG and PDF receipts linked to an imported or existing
live transaction. The original Android path is used only as an archive
reference. PennyWise writes into its private receipt store under the matching
iPhone row ID. JPEGs are normalized to remove camera metadata, and PDF and
file-size limits also apply during Android import. The preview reports
unmatched or invalid attachments. Re-importing an archive can fill a missing
attachment, while an existing attachment remains on the device. Portable
Android export embeds supported receipts with stable source-specific paths.
Android Merge can import these files for new transactions. A conflicting Android
transaction with the same hash keeps its existing record and receipt path.

### Importing Android profiles on iPhone

Open the destination ledger in PennyWise on iPhone, then choose **Import
Backup**. If the file contains multiple populated Android profiles, the
iPhone asks you to choose one before previewing or writing any records. The
preview identifies the source and the destination. To migrate another
profile, open its destination ledger and import the same backup again.

The reader uses the Android `database.profiles` catalog (`id`, `name`,
`sortOrder`) and the entity field `profileId`. A legacy transaction without
an owner uses the latest matching bank and account checkpoint, then falls
back to Personal when no checkpoint identifies a profile. Subscriptions
use the same account match. Legacy checkpoints and recurring templates
default to Personal. Conflicting ownership and masked accounts that cannot
be matched are reported and skipped.

The merge keeps links and receipts for the selected rows. Cross-profile
transfer legs stay in their respective profiles, and account balance
details from other profiles are omitted. Each profile includes categories,
tags, splits, trips and goal links needed by its records. **Include shared
items** also lets the backup contribute global budgets, categories, merchant
display names, unlinked planning records and supported preferences such as
taught bank templates. The preview lists skipped and unsupported records.
Re-importing the same source profile preserves matching transactions and
can fill a missing attachment.

### Merchant display names on iPhone

Native iPhone v13 backups include an optional `extras.merchantAliases`
collection. Each record carries `merchantName`, `alias`, and
`updatedAtEpochMillis`. The app matches a whole merchant name after trimming
outer whitespace and comparing case-insensitively. The same match applies to
existing and future manual, bank-message, and statement transactions.

Alias edits affect transaction and merchant report labels in the app and
transaction search. Stored merchant names, amount calculation, classification
rules and duplicate checks use the original data. CSV exports, portable
Android ledger exports, downloadable reports, widgets and automation
notifications keep original merchant names.

Restoring a v13 alias collection replaces the current collection. Older
iPhone backups leave it unchanged. When merging an Android backup, an alias
already on the iPhone wins. Portable Android ledger exports report omitted
alias records. Use a native iPhone backup to preserve them.

### Saved merchant categories on iPhone

Native iPhone backups can include `extras.merchantMappings` with the original
merchant name, category and creation and update timestamps. Older backups
without the collection keep the iPhone’s saved categories. An explicitly
empty collection clears them during a native restore.

Portable Android v1.3 backups carry these records in `database.merchant_mappings`.
When merging on iPhone, an existing saved category wins for a matching
merchant. Multi-profile imports without **Include shared items** keep
mappings for the merchants present in the selected profile and include their
target categories. A mapping applies to future eligible captures. Restoring
it leaves the categories of existing transactions as stored in the archive.

### iPhone folder backups

Choose a folder in Files, then save the folder backup settings. **Back Up Now**
writes a new native iPhone archive there. If you enable the daily option, a due
backup runs when you next open and unlock PennyWise. Folder backups use
encryption by default and keep the passphrase in this device’s Keychain.
Receipt inclusion is optional. Every successful run writes a new file atomically,
so previous backups stay available. Your Files provider may sync the files you save there.

If Files access expires or is revoked, choose the folder again. Forgetting the
folder removes the saved bookmark and its Keychain entry from PennyWise. Keep
the passphrase to restore existing encrypted archives. [Apple directory access](https://developer.apple.com/documentation/uikit/providing-access-to-directories)

Native iPhone archives store custom category order on the category rows. Emoji
overrides are optional preferences keyed by category name. Restore validates
each override as a single emoji grapheme. An older archive without that
preference keeps the iPhone’s current overrides.

Native iPhone v14 archives store a subcategory’s parent by name in
`categories[].parentName`. Earlier iPhone backups restore flat categories.
On Android imports, PennyWise resolves each `parentId` against the archive
before writing the new iPhone category IDs. An existing local category
keeps its parent on merge. Android exports remap each supported link to
the portable file’s category IDs.

Native iPhone v15 archives keep credit limits, statement day, payment due day,
and the latest entered statement’s date and amount in the card’s currency.
They also keep the active profile’s main account and Home visibility
selections. Android stores card settings on its balance checkpoints. Portable
export writes settings only where it has a matching credit-card checkpoint.

Native iPhone v16 archives keep account capture routes in
`extras.accountCaptureAliases`. A route belongs to the profile that created
it and names a source bank, numeric account suffix and currency, with its
live destination account. PennyWise validates both ends before restoring.
Replacing the ledger with an older archive clears its prior routes. Android
portable backups do not transfer these iPhone routes.

Native iPhone v17 archives store a bank-reported available credit amount
and capture time on the card. The amount uses the card's currency. Native
archives can restore it alongside the user's entered limit and statement
schedule. Restore drops observations dated after the restore time. Older iPhone
archives have no observation. Android portable
exports report the omission of this observation.

Native iPhone v18 archives keep `direction` on income subscription schedules.
An omitted direction identifies a regular expense subscription. Income
schedules preserve their dates and status and supply Payday Projection without
posting transactions. Android imports keep income schedules. Android portable
exports store active income schedules as hidden and report this change so
Android's autopay cannot post missed deposits after restore.

Native iPhone v19 archives keep the optional `lowBalanceThresholdMinor` in
the account’s own currency. Older archives leave the alert off. An Android
checkpoint carries the equivalent `lowBalanceThreshold` as a decimal amount.
The iPhone restores supported values on deposit accounts, without sending a
notification during restore. A bank-reported balance must cross the threshold
from above using the same currency and a current checkpoint to trigger a notice.

Native iPhone v20 archives keep `extras.cardStatementPayments`. Each payment links
to the card by bank and last four digits and to its debit and optional matching
card receipt by zero-based transaction positions. Restore checks the currency,
amount and links before remapping them to the restored ledger rows. An older
archive restores no statement payment links. Android portable exports keep the
transactions and report the omitted links.

## Budgets limited to accounts or a profile

`budgets[].scopeAccounts` (account keys, `bankName_last4`) or `scopeProfileId` limit what a
budget counts. Both are absent or null in older backups, which count everything.
`BackupImporter` maps the profile id like every other one, in both strategies. If the profile
isn't there, the budget restores with no accounts and counts nothing, so it never widens.
iPhone budgets count every account, so the iPhone import skips a limited budget and reports it
under `account_or_profile_budgets`.

## Goals for one profile

`goals[].profileId` (#1695) only decides where a goal is listed; absent or null, as in older
backups, means every profile. `BackupImporter` maps the id in both strategies, and a profile that
isn't there leaves the goal listed everywhere. iPhone goals have no profile: a full import lists
them all, and importing one profile brings its own goals whole and leaves out goals made for another.
A profile that only has a goal can still be chosen there. Money from a deleted transaction is left out, and
if that leaves more withdrawn than saved, the goal arrives with nothing saved instead of being dropped.

## Investment budget buckets on iPhone

Native iPhone v21 archives preserve an investment bucket's transaction type
along with its name and limit. Ordinary category budgets from earlier archives
retain category-based matching. An ordinary category and a transaction-type
bucket can have the same name and independent limits.

Android archives can carry `matchType: "INVESTMENT"` on a budget category.
The iPhone import preview counts transaction-type buckets it cannot represent.
If no bucket remains for a budget scoped to specific buckets, the import
skips that budget to avoid broadening its scope. Portable export assigns a
distinct wire label when Android requires unique names within a budget.
If an iPhone reads that portable export, it restores the original matching name.

## Transaction calendar evidence for iPhone rules

Native iPhone transactions can carry an optional `ruleLocalTimestamp`, either
an ISO civil date or that date followed by a known local hour and minute.
Restores keep the value independently of the ledger timestamp and device
time zone. Older archives omit it. Those rows can match rules on the ledger
date without inventing a transaction clock. Portable Android exports retain
the existing transaction timestamp.

## Manual exchange rates and portable trip exclusions

iPhone v22 backups store the profile’s manual exchange rates by directed currency pair.
The rate is an exact integer in millionths of the destination unit for one source unit.
A native restore replaces the manual rates when the section is present, including
clearing them for an empty list. Older backups leave the profile’s manual rates in place.
Other cached rates remain unless a restored manual rate takes that same pair.

Android Ledger export and Android-to-iPhone import preserve explicit custom rates
with up to six meaningful decimal places. Merge keeps an existing pair on the
destination. Market caches and custom rates that cannot be represented exactly
are counted in the Android import preview. Android requires a dated rate expiry.
The iPhone’s non-expiring manual rates use a far-future expiry in the Android
archive, and the iPhone recognizes its own archive’s no-expiry marker.

A portable trip exclusion carries the exported trip ID and the same hash written
on the excluded transaction. For a hashless iPhone row it uses that row’s stable
portable hash. The export counts exclusions with missing or ambiguous trips or
transactions, and contradictions with explicit trip membership. Android may
also skip an exclusion if its destination group cannot remain a trip.

## Savings goals (#914)

Two tables, both in `DatabaseSnapshot` with defaulted lists, plus defaulted
`total_goals` / `total_goal_contributions` counters. Older backups lack the
keys and decode to empty lists; older apps ignore them.

```json
"goals": [ { "id": 4, "uid": "…", "name": "Insurance", "targetAmount": "24000.00",
             "currency": "INR", "dueDate": "2027-03-31", "alreadySaved": "5000", … } ],
"goal_contributions": [ { "id": 8, "uid": "…", "goalId": 4, "amount": "-41.50",
             "originalAmount": "-0.50", "originalCurrency": "USD", "transactionId": 3, … } ]
```

- `amount` is signed, in the goal's currency (negative = Withdrawal).
  `originalAmount`/`originalCurrency` keep the pre-conversion amount; for a
  transaction-linked row it is the share of that transaction.
- **Export:** `FULL` only, like loans and recurring templates (names/notes are
  user text; contributions point at transaction ids).
- **REPLACE_ALL:** goals are cleared (cascading contributions) and re-inserted
  with their ids, goals before contributions. A contribution whose
  `transactionId` didn't restore keeps its money but loses the link.
- **MERGE:** goals dedup on `uid` (a local goal with the same uid wins);
  contributions dedup on their `uid`, so a repeat merge is idempotent while
  contributions made on another device still arrive. `goalId` is remapped to
  the local goal; `transactionId` goes through the same old→local map as tag
  cross-refs (new rows and hash duplicates), and an unmapped link is cleared.
  Each touched transaction's linked shares are then capped to its amount.
  If a uid-matched local goal now has a different currency (an empty goal can
  change currency), that goal's backup contributions are skipped and counted —
  amounts are never converted implicitly.

## Split bills (#346)

One table, `loan_shares`, in `DatabaseSnapshot` as a defaulted list, plus a
defaulted `total_loan_shares` counter, the nullable `lentSharesTotal` on each
transaction, and `preferences.app.upi_id`. Older backups lack the keys and
decode to no shares; older apps ignore them.

```json
"loan_shares": [ { "id": 7, "transactionId": 3, "loanId": 5, "amount": "333.33", "createdAt": "…" } ]
```

- A share is one person's part of a bill: money owed to you on loan `loanId`,
  in the bill's currency. `lentSharesTotal` is the sum of a bill's shares.
- **Export:** `FULL` only, like loans. `upi_id` too.
- **Export** includes only shares whose bill is exported. A soft-deleted
  bill isn't exported, and its debt stays on the loan's principal, as it does
  for a loan-linked bill.
- **Import (both strategies):** every transaction is inserted with
  `lentSharesTotal = null`. A share is restored only onto a loan that this
  import inserted, because that loan's principal was sized with the share.
  Its bill can be new or an existing one with the same hash, but the bill
  must still be an unlinked expense in the loan's currency, have room left in
  its amount, not already be split with that person, and be under the
  five-person limit. Any other share is skipped and counted. Loans are never
  changed on import, so a skipped share's debt stays on its restored loan
  and a restore can't erase money someone owes. Each touched bill's total is
  rebuilt from its rows afterwards.
- **MERGE:** a matched local loan wins as it is, like a local goal with the
  same uid. That makes a repeat merge a no-op, and the unique
  `(transaction_id, loan_id)` index backs this up.
- **Portable iPhone export and Android MERGE:** the v1.3 wire shape uses
  existing `loan_shares`, `loanId`, and `loanContribution` fields. An open loan
  is exported when Android can reconstruct its remaining amount from complete
  repayment evidence. The current Android importer can attach a repayment to
  a compatible unallocated local transaction matched by stable hash, with the
  same currency, type, amount, and profile scope. It preserves the underlying
  transactions when conflicts force it to skip a portable loan. A settled loan
  with incomplete evidence can retain its recorded settlement without partial
  loan or share links. The iPhone portable preview reports those omissions.
- `upi_id` fills in a missing one and never replaces one set on this device.
- `loanCredit` (#1757, schema 80) is the part of a repayment the app capped off a
  split bill's balance, offered to a later bill for that person. Nullable; older
  backups lack it and restore with nothing to offer. It is kept only with the
  row's restored `loanId`, and cleared on a deleted-row record.

## Chosen account currency (#1865)

`currencyChosen` on each balance row (schema 81, default `false`) says the user
picked the account's currency, so it is shown whatever the newest row's source
type. A backup from before schema 81 lacks it: before writing anything, the
importer applies MIGRATION_80_81's rule to the backup's own rows
(`withCurrencyChosenBackfilled`), flagging each backed-up account no SMS wrote a
balance to that has a MANUAL or OPENING row. Local accounts are not touched. A merged row that lands on a
local row keeps the local flag unless both are in the same currency.

## Reimbursable expenses (#1389)

Two nullable columns on each transaction, no new table. Older backups lack
the keys and restore as not reimbursable; older apps ignore them.

```json
"transactions": [ { "id": 3, "reimbursementStatus": "REIMBURSED", "reimbursedById": 9, … } ]
```

- `reimbursementStatus` is `PENDING`, `REIMBURSED` or absent (not
  reimbursable). An unknown name decodes to absent rather than failing the file.
- `reimbursedById` is the id of the incoming payment that paid it back, or
  absent when the user marked it reimbursed without one. Several expenses can
  point at one payment.
- **Import (both strategies):** every transaction is inserted without the
  link, then each row this import inserted is pointed at its payment through
  the old→local id map once all rows are in (`reimbursementLinks`). A payment
  that didn't restore leaves the row reimbursed, unlinked. In a MERGE the
  payment may be a local hash duplicate; a matched local expense keeps its own
  state.
- Since #1525 the app writes `reimbursedById` no more, but an existing one
  stays: MIGRATION_75_76 and a restore both keep it as it is, so no past
  totals change until the user links something (below).

## Money back (#1525)

One table, `refund_links`, in `DatabaseSnapshot` as a defaulted list, plus a
defaulted `total_refund_links` counter and two nullable totals on each
transaction. Older backups lack the keys and decode to no links; older apps
ignore them (and restore the purchases at their full amount).

```json
"refund_links": [ { "id": 4, "purchaseId": 3, "refundId": 9, "amount": "450", "createdAt": "…" } ]
```

- A link says incoming transaction `refundId` paid `amount` of purchase
  `purchaseId` back. `refundedTotal` (purchase side) and `refundLinkedTotal`
  (incoming side) are the sums of a row's live links.
- **Export:** every mode, like `reimbursedById` (ids and amounts only), so a
  restore never counts a linked pair at its gross again. Only links whose two
  rows are exported live rows.
- **Import (both strategies):** every transaction is inserted with both totals
  null. A link is restored through the old→local id map once goals and loan
  shares are in, when at least one of its rows is new to this device and it
  still passes the linking rules (`RefundLinkDao.link`: purchase and refund
  types, same currency, no split, loan or goal on the purchase, no loan or
  transfer leg on the refund, within what is left on both). Any other link is
  skipped and counted. Totals are rebuilt as links go in.
- **MERGE:** a link between two matched local rows is the user's own already;
  the unique `(purchase_id, refund_id)` index backs this up. A backup row can
  also match a local row that has links: a goal contribution restored onto it
  is kept without its transaction, and a split-bill share onto it is skipped
  and counted, as the app allows neither on a linked row. A portable loan
  repayment never matches a linked row: that loan's evidence is incomplete,
  so an open loan isn't restored and a settled one keeps only its recorded
  settlement.

## Resilience

Beyond schema tolerance, the importer skips and **counts** a row it can tell
is unusable **before** inserting it (`insertEachCounting`), instead of letting
it abort the whole restore. This is applied to every entity insert loop in both
`MERGE` and `REPLACE_ALL` (and the merge helpers). The skipped count surfaces to
the user ("N rows could not be imported").

- **Skipped and counted:** a row whose parent didn't map or restore (a rule
  application, split, tag link, budget category or goal contribution of a
  deleted transaction/budget/goal) is rejected by a check before the DAO call
  (`checkNotNull` / a membership test), and rows that fail a Kotlin check. The
  foreign key is never left to throw.
- **Aborts the import:** any SQL failure from a DAO call (a constraint
  violation, a unique-index clash). On Room's `AndroidSQLiteDriver` a failed
  write marks the whole import transaction rollback-only, so the COMMIT silently
  becomes a ROLLBACK while the counters still claim success (#1513). So
  `insertEachCounting` and the snapshot `try/catch` blocks rethrow
  `android.database.SQLException`: the import returns an error and nothing is
  saved. A new child table must therefore add its parent check, not rely on the
  foreign key.

Schema drift is handled upstream by the field defaults, not here.

The one deliberate exception is `importProfilesAndBuildMap`: its inserts build
the profile id-remap map that transactions/balances depend on, so it stays
strict (a profile failure should surface, not be silently swallowed).

## Encrypted backups

*Export Data (Encrypted)* (Settings → Data) wraps the same JSON in a
passphrase envelope (`data/backup/BackupCrypto.kt`). The file keeps the
`.pennywisebackup` extension; the JSON inside is unchanged, so everything
above still applies once it's decrypted. That passphrase is never stored. The passphrase is normalized to Unicode NFC before key derivation.

| Bytes | Field |
|-------|-------|
| 5 | magic `PWENC` (ASCII) |
| 1 | envelope version, `1` |
| 1 | KDF id, `1` = PBKDF2WithHmacSHA256, 256-bit key |
| 4 | iterations, big-endian int (310 000 when written; readers accept 100 000–2 000 000 and reject the rest before deriving) |
| 16 | random salt |
| 8 | random nonce prefix |

Then frames until the one marked last:

| Bytes | Field |
|-------|-------|
| 1 | `isLast`: `1` on the final frame, else `0` |
| 4 | ciphertext length, big-endian int (16 to 64 KiB + 16) |
| n | AES/GCM/NoPadding ciphertext + 128-bit tag of up to 64 KiB plaintext |

- Nonce = nonce prefix ‖ frame index (4 bytes, big-endian, from 0).
- AAD = the 35 header bytes ‖ frame index ‖ `isLast`. A changed header,
  reordered or dropped frames, a moved `isLast` flag, a missing last frame or
  bytes after it all fail.
- The writer always ends with a frame marked last (empty for an empty input).
- **Export** streams the JSON straight into the encryptor, frame by frame, so
  no plain copy is written. A write that fails leaves no last frame.
- **Import** sniffs the first 5 bytes. A plain backup takes the usual path,
  unless a passphrase was given: then the file must be encrypted. An encrypted
  one asks for the passphrase, is decrypted in full to a temp file in
  `cacheDir/backup_restore/` and parsed **before the database is touched**, so a
  wrong passphrase (the first frame fails) or a damaged file changes nothing.
  The temp file is deleted whatever happens, and that folder is swept at the
  start of every import and export (`DecryptedBackupFiles`). A decrypted backup
  that won't parse gives a fixed error: parser messages quote the plaintext.
- A new KDF or cipher needs a new envelope version; readers reject versions
  they don't know.
- **Automatic folder backups** (*Encrypt Automatic Backups*) use the same
  envelope. The switch and the passphrase are kept on the device in their
  own Preferences DataStore (`data/backup/FolderBackupPassphrase.kt`), which
  no backup file carries; Android backup is off (`allowBackup="false"`) and
  `data_extraction_rules.xml` excludes it from device-to-device transfer. The passphrase is sealed with an
  Android Keystore key under a fresh alias each time it's entered, stored
  beside it. A backup is written plain only when that store reads "off": a
  read error, or a passphrase the Keystore can't unlock (opening never
  creates a key), writes nothing, the worker retries later, and Settings
  asks for the passphrase again. Nothing is marked on disk when an unlock
  fails; Settings tries the unlock itself each time it reads the setting, so
  a key lost while the app was closed shows too. A store file that can't be
  parsed is reset to "on, no passphrase", which asks for it again. Turning
  encryption off asks first: the next backup replaces the encrypted file
  with a plain one. The switch can be turned on before automatic backups, and turning
  them on waits for a passphrase still being saved, so the first file is
  already encrypted. One lock in `worker/FolderBackupRunner.kt` keeps backups
  and encryption changes from overlapping. Restore them like any encrypted
  backup.

## How to change the format safely

### Adding a column to an existing entity
1. Add the column to the entity **with a Kotlin default** and a Room
   `defaultValue` (Room migration as usual). The default is mandatory — without
   it, older backups that lack the key become un-importable.
   ```kotlin
   @ColumnInfo(name = "new_flag", defaultValue = "0")
   val newFlag: Boolean = false   // <-- the default is load-bearing
   ```
2. If the field type is `BigDecimal` / `LocalDate` / `LocalDateTime`, mark it
   `@Contextual`. If it's an enum, make the enum `@Serializable`.
3. Done — no importer change needed. Add an assertion to the round-trip test if
   it carries meaningful data.

### Adding a whole new entity / table to the backup
1. Make the entity `@Serializable` (+ `@Contextual` on special-typed fields,
   `@Serializable` on its enums).
2. Add a `List<NewEntity> = emptyList()` field to `DatabaseSnapshot` (with a
   `@SerialName`).
3. Populate it in `BackupExporter` and insert it in `BackupImporter`
   (mind foreign-key ordering — parents before children).
4. Add a stat counter to `BackupStatistics` (defaulted to `0`).

### Adding a field to a wrapper model
Always give it a default. `BackupSchemaGuardTest` fails the build otherwise.

### Things you must NOT do
- ❌ Remove a default from any backup-serialized field.
- ❌ Rename an entity property without keeping the old JSON key (a rename
  silently drops that data from older backups — they still carry the old key).
  If you must rename, add `@SerialName("oldKey")` to preserve it.
- ❌ Change a `BigDecimal`/date/enum's wire representation.
- ❌ Add a non-defaulted field to a wrapper model.

## Testing

`BackupModelsTest` covers round-trip, the loans/groups regression (#386), the
#414 backward-compat regression (`oldBackupMissingNewerFields_*`), forward-compat
(`newerBackupWithUnknownKeys_isIgnored`), missing sections, null coercion, and
savings goals (`oldBackupMissingGoals_*`, `goals_roundTrip*`).

`BackupSchemaGuardTest` enforces the compatibility invariant on two layers:
- **wrapper models** — every field must have a default; and
- **entities** — the set of *required* (non-defaulted) fields is pinned to a
  baseline (`KNOWN_REQUIRED_ENTITY_FIELDS`). Adding a new non-defaulted field to
  any backed-up entity — the exact #414 footgun — grows that set and fails the
  build, telling you to add a default (or, rarely, update the baseline for a
  field guaranteed present in every existing backup).

Run them:
```bash
./gradlew :app:testStandardDebugUnitTest --tests "com.pennywiseai.tracker.data.backup.*"
```

When you touch the backup format, **add a regression test that decodes an
older-shaped JSON fixture** (a raw string missing your new key) and asserts the
default is applied — that's the only thing that protects real users' old files.

## Taught message templates (#279)

`preferences.app.taught_templates` is a defaulted list of `TaughtTemplate` (FULL
exports only: its text names the bank and whatever a message always says). Fields
and enums travel by name. A template this version can't fully understand stays in
the list, and in the next export, but reads nothing. Restore is additive by `id`.

## Email reading (`email_used`)

`email_used` (default `false`) is true once bank emails were ever read on the
source phone. Balances and subscriptions those emails moved carry no mark of
their own, so restoring such a backup turns on the same limits on AI access
there. A restore only ever sets it, never clears it.

## Account order (#1395)

`preferences.app.account_order` is a defaulted list of account keys
(`"${bankName}_${accountLast4}"`, the `ignored_accounts` format) in the order
the user dragged them into. FULL exports only: the keys name banks and account
digits. On device it lives in the `account_prefs` SharedPreferences file under
`account_order`, as a JSON array string. Restore replaces the device's order
when the list is non-empty; an older backup without the key leaves it alone.
Keys that match no account are ignored when sorting.

## Settings (`preferences.settings`)

Every portable setting travels in one defaulted, nullable `SettingsSnapshot`,
keyed by its on-device DataStore name in typed maps (`booleans`, `ints`,
`longs`, `strings`, `string_sets`), plus a few settings kept elsewhere:
`webhook_interval_hours`, `app_language` (BCP 47 tags, `""` = follow the
device; Android 13+), and FULL-only `tracked_notification_apps` and
`learned_senders`.

```json
"settings": {
  "booleans": { "is_amoled_mode": true, "dark_theme_enabled": null },
  "strings": { "theme_style": "BRANDED", "user_name": "…" },
  "string_sets": { "hidden_nav_tabs": ["chat"] },
  "app_language": "ar"
}
```

- **Which keys:** `UserPreferencesRepository.SettingsBackup`. Every key in
  `PreferencesKeys` is in exactly one bucket: a typed allowlist (backed up),
  `IN_LEGACY_SECTIONS` (still carried by `theme`/`sms`/`developer`/`app` with
  their own merge rules), or `DEVICE_ONLY` (nudge/"seen" flags, delivery
  watermarks, caches, one-shot migrations, App Lock, onboarding, the folder
  backup's SAF grant). `SettingsBackupTest` fails on a new unclassified key.
- **Privacy:** `SettingsBackup.FULL_ONLY` (name, AI prompt, account keys,
  statement mappings) is left out of MASKED/ANONYMOUS exports. A profile
  photo is a file on the old phone, so only a built-in `avatar://` choice
  travels.
- **Restore:** applied after the older sections, so the backup's value wins.
  A present key is written, a present `null` resets it to the default, a
  missing key is left alone (so a masked export never wipes the FULL-only
  ones). Only allowlisted keys of the right type are read. `selected_profile_id`
  goes through the import's profile-id map (unmapped = all profiles). Settings
  then re-syncs the daily/weekly recap workers and redraws the widgets, and the
  app language is applied last.
- **Not backed up:** webhook profiles, logs and cursors (headers can hold
  credentials, and a restore would start posting data), AI relay pairing,
  voice-input language/consent, GPU fallback, widget caches.
