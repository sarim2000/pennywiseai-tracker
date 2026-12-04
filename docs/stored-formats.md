# Stored formats

The exact bytes PennyWise keeps on disk and in backups, and the forms it reads. This is
the **oracle** for porting the converters to common code: a ported converter must write
these bytes and read these forms, with the same value or the same failure. It is not
`toString()` of whatever type replaces `java.time` or `BigDecimal`.

Two golden tables in `core/decimal/src/commonTest/golden/` hold this page's claims as
data. Both are written on the JVM and checked on Android (host) and the iOS simulator:

| Table | Written from | Checked by | Covers |
|---|---|---|---|
| `stored-formats.tsv` (~9.8k rows) | the app's `Converters` and `BackupSerializers`, copied verbatim into `core/decimal/src/androidHostTest/.../jvmoracle/AppConverters.kt` | `StoredFormatsGoldenTest` | DB TEXT writes, DB reads (stored shapes, edge cases, 2,500 fuzzed strings), backup JSON writes and reads |
| `decimal.tsv` (~11k rows) | `java.math.BigDecimal` | `DecimalGoldenTest` | `toString`, `toPlainString`, parsing, arithmetic, rounding, scale |

Regenerate either with `GOLDEN_REGEN=1 ./gradlew :core:decimal:testAndroidHostTest --tests '*GoldenGenerator*'`.

## 1. Android database (Room, `PennyWiseDatabase`)

### Amounts: `BigDecimal` as TEXT

| | Rule | Code |
|---|---|---|
| Write | `BigDecimal.toString()` | `Converters.kt:28-31`; SQL written by migrations does the same (`PennyWiseMigrations.kt:689`) |
| Read | `BigDecimal(String)`: an optional sign, digits with at most one `.`, an optional `e`/`E` exponent. Any Unicode decimal digit counts (`"١٢٣"` reads as 123). Anything else throws, so the row fails to load | `Converters.kt:33-36` |

`toString()` keeps the scale (`450.00` stays `450.00`, never `450`). It uses
**scientific notation** when the scale is negative, or when the adjusted exponent
(`precision - scale - 1`) is below -6:

| Value (unscaled, scale) | Stored TEXT | How such a value arises |
|---|---|---|
| 45000, 2 | `450.00` | Parsers and amount fields: always a scale ≥ 0 |
| 1, -3 | `1E+3` | `BigDecimal("1000").stripTrailingZeros()`, or input text `"1e3"` through `toBigDecimalOrNull()` |
| 45, -1 | `4.5E+2` | `stripTrailingZeros()` of `450` |
| 1, 7 | `1E-7` | Arithmetic below a millionth (`0.0000001`) |
| 0, -2 | `0E+2` | A zero with a negative scale. There is no negative zero: `-0E+2` reads back as `0E+2` |
| 0, 7 | `0E-7` | |

No writer today is known to store a negative-scale amount: the statement importer
resets the scale to 2 after `stripTrailingZeros()` (`StatementTable.kt:268`). But
nothing prevents one, so **readers must accept every form above**. SQL compares amounts
with `CAST(amount AS REAL)` (`TransactionDao.kt:87,669`), which reads every form.

### Date-times: `LocalDateTime` as TEXT

**Write**, `Converters.kt:38-41`: `DateTimeFormatter.ISO_LOCAL_DATE_TIME`.

- **Seconds are always written**: `2026-11-01T10:00:00`. `LocalDateTime.toString()` would write `2026-11-01T10:00`.
- The fraction has as many digits as it needs, up to 9, with trailing zeros dropped: `.5`, `.12`, `.000000001`. `toString()` pads to groups of three (`.500`).
- The year has four digits. Past 9999 it takes a `+` (`+10000-01-01T00:00:00`). Negative years take a `-` and are padded (`-0001-…`).

**Read**, `Converters.kt:43-54`: the fast path `parseStoredDateTime` (`Converters.kt:180-218`).
For anything it doesn't take, `ISO_LOCAL_DATE_TIME` is tried (STRICT), then
`ofPattern("yyyy-MM-dd HH:mm:ss")` (strict parsing, SMART resolving). If both fail, the
read **throws**. The app's `StoredDateTimeParseTest` pins the fast path to that chain.

Forms that are really in databases, and where they come from:

| Form | Example | Written by |
|---|---|---|
| ISO, seconds, minimal fraction | `2026-11-01T10:00:00`, `…:00.5` | `Converters.fromLocalDateTime`: every entity write |
| ISO with milliseconds, local time | `2026-11-01T10:00:00.123` | DAO SQL `strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')`, e.g. `CategoryDao.kt:102`, `TransactionDao.kt:142`, `LoanDao.kt:106` |
| Space-separated, **UTC** | `2026-11-01 10:00:00` | DAO SQL `datetime('now')`: `SubscriptionDao.kt:56`, `RecurringTransactionDao.kt:40`, `BudgetDao.kt:86`, `DatabaseModule.kt:322`, `PennyWiseMigrations.kt:818`. These `updated_at` values are UTC while the app's own writes are device-local time. Faithfully reproduce, don't "fix", during a port |
| ISO without seconds | `2026-11-01T10:00` | Older writers (`toString()`). Read by the fast path |

What the reader does with each shape (all rows are in `stored-formats.tsv`):

| Input | Result | Why |
|---|---|---|
| `2026-11-01T10:00` / `…T10:00:00` / `…T10:00:00.123456789` | read as written | fast path |
| `2026-11-01 10:00:00` | read | fast path |
| `2026-11-01t10:00:00` (lower-case t) | read | ISO parse is case-insensitive |
| `2026-11-01T10:00:00.` (bare point) | 10:00:00 | ISO fraction allows zero digits |
| `2026-10-31 24:00:00` | **2026-11-01T00:00** | SMART resolving: 24:00:00 is the next midnight (`2026-12-31 24:00:00` → 2027-01-01) |
| `2026-02-30 10:00:00`, `2026-04-31 10:00:00` | **2026-02-28**, **2026-04-30** | SMART clamps the day to the month's end (leap years respected: `2024-02-30` → 02-29) |
| `+10000-01-01 00:00:00`, `+10000-01-01T00:00` | year 10000 | A sign allows more than 4 year digits |
| `-0001-01-01T00:00:00`, `0000-01-01T10:00:00` | year -1, year 0 | ISO `YEAR` is proleptic |
| `2026-10-31T24:00:00`, `2026-02-30T10:00:00` | **throws** | ISO is STRICT, and the space pattern needs a space |
| `2026-11-01 10:00`, `2026-11-01 10:00:00.5` | throws | the space pattern needs seconds and takes no fraction |
| `0000-01-01 10:00:00`, `-2026-11-01 10:00:00` | throws | `yyyy` is year-of-era, from 1 |
| `12026-…` (5 digits, no sign), `+2026-…` (sign, 4 digits), `-0000-…` | throws | strict sign rules for the year |
| `…T10:00:00.1234567890` (10 digits), `…Z`, `…+03:00`, `…,5`, trailing space | throws | trailing text |
| Non-ASCII digits (`２０２６-…`) | throws | java.time reads ASCII digits only |

**Range queries.** `date_time` is compared as text. Because the reader takes more forms
than the writer writes (`2026-11-01 08:30:15` and `2026-11-01T00:00` sort before
`2026-11-01T00:00:00`, and `2026-10-31 24:00:00` reads as November 1), `dateQueryWindow`
widens the SQL window by two days before and one after, and callers filter the parsed
values (`DateQueryWindow.kt:5-14`).

### Dates: `LocalDate` as TEXT

| | Rule | Code |
|---|---|---|
| Write | `ISO_LOCAL_DATE`: `2026-11-01`, same year rules as above | `Converters.kt:56-59` |
| Read | `"0000-00-00"` or blank → `null`. Otherwise a STRICT `ISO_LOCAL_DATE` parse of the whole text; anything else (`2026-02-30`, `2026-11-01T00:00`, `2026-11-1`, a trailing space) → `null` with a log line, never a throw | `Converters.kt:61-75` |

### Everything else

| Kotlin type | Stored as | Code |
|---|---|---|
| Enums (`TransactionType`, `SubscriptionState`, `BudgetPeriodType`, `LoanStatus`, `WebhookDataType`, …) | TEXT, the constant's `name`; read with `valueOf`, which throws on an unknown name | `Converters.kt:77-170` |
| `Boolean` | INTEGER `0` / `1` (Room) | |
| `Int`, `Long` | INTEGER | |
| `String` | TEXT | |

## 2. Legacy iOS store (`SharedDatabase`): minor units

The legacy iOS app stores every amount as a `Long` in minor units (`*_minor` columns)
and every timestamp as epoch milliseconds (`*_epoch_millis`), so it has no
TEXT forms. One file per profile (`pennywise_shared.db`, `pennywise_profile_<uuid>.db`).
The scale depends on the schema version the row was written under:

| Schema version | BHD, JOD, KWD, LYD, OMR, TND | Every other currency, incl. zero-decimal JPY, KRW and IQD | Evidence |
|---|---|---|---|
| 2 (first shipped schema) | value × 100: rounded to 2 places, the third decimal lost | value × 100 | `SharedDatabaseFactory.ios.kt:21` ("born at version 2"); `MinorUnits.kt` KDoc ("as it always was"); commit 7f75ef986 (#1224) |
| 3 and later (current: 22) | value × 1000 | value × 100 | `MinorUnits.kt:21-26` |

The v2 → v3 migration (`SharedDatabase.kt:129-151`) multiplies the three-decimal rows
by 10, matching the currency case-insensitively (`UPPER(currency)`), in:
`shared_transactions.amount_minor` and `.balance_after_minor`,
`shared_account_balances.balance_minor`, `shared_cards.last_balance_minor`,
`shared_budgets.limit_minor`, `shared_subscriptions.amount_minor`, and the child tables
through their parent's currency (`shared_transaction_splits.amount_minor`,
`shared_budget_categories.budget_amount_minor`). Two exceptions keep the v2 scale:

- `shared_category_budget_limits` has no currency column and was left as is.
- Rows outside ±`Long.MAX_VALUE / 10` (only a misparse makes one) weren't scaled.

Columns added at v3 or later (goals, loans, statement payments, opening balances…) were
at the v3 scale from the start. So a reader of a v3+ file uses `MinorUnits.factor`
everywhere except `shared_category_budget_limits` in a file that was once v2. A reader
of a v2 file uses × 100 throughout. `MinorUnits.toPlain` (`MinorUnits.kt:66`) turns minor
units into the plain decimal string that `BigDecimal(String)` reads.

iOS backup files have their own version: v1 holds every amount × 100, v2 and later hold
three-decimal currencies × 1000, and a v1 amount is scaled × 10 on import
(`ExportImportManager.swift:838`).

## 3. Epoch milliseconds → Android civil date-times (proposed)

**Status: proposed.** It applies only if legacy iOS data is ever migrated into the
Android schema. `EpochPolicyTest` (core/decimal commonTest) pins the kotlinx-datetime
behaviour below on Android and iOS.

1. **One zone per migration.** Use the device's current `TimeZone` when the migration
   runs. Convert each `*_epoch_millis` with
   `Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone)` and write it with the
   ISO_LOCAL_DATE_TIME rules above (`…:15.12`, seconds always). Record the zone ID with
   the migration so it can be audited or redone.
2. **Date-only columns** (budget periods, due dates, which the legacy app stores as the
   start of a day in the device's zone, e.g. `SharedBackupManualRates.kt:108`) become `toLocalDateTime(zone).date`, written as
   ISO_LOCAL_DATE. If the user changed zones since writing a row, its day can shift; the
   epoch value can't tell.
3. **DST gaps** need no handling. Epoch → civil is a total function, and no instant lands
   in a gap (New York 2026-03-08: 01:59:59.999 is followed by 03:00:00; Lord Howe's
   30-minute gap works the same way).
4. **DST overlaps** repeat civil times: 01:30 EDT and 01:30 EST on 2026-11-01 both
   become `2026-11-01T01:30:00`. Inside the repeated hour, civil order can disagree with
   instant order. Accept that, as Android does for rows it records today. When
   `date_time` ties, keep the legacy row-id order.
5. **Going back** (civil → instant, e.g. an export to the legacy format) uses
   `toInstant(zone)`. A time in a gap moves forward by the gap's length (02:30 → 03:30
   EDT), and an overlapped time takes the earlier offset (EDT). This is what java.time's
   `ZonedDateTime.of` does by default.

## 4. Backup JSON (`BackupModels.kt`, `backupJson`)

| Type | JSON | Read | Code |
|---|---|---|---|
| `BigDecimal` | a string of `toPlainString()`: `"450.00"`, `"1000"` for `1E+3`, `"0"` for `0E+2`, `"0.0000001"` for `1E-7` | `BigDecimal(decodeString())`. `isLenient` also takes unquoted numbers (`499.00`, `1e3`) | `BackupSerializers.kt:32-42` |
| `LocalDateTime` | `ISO_LOCAL_DATE_TIME`, as in the database | STRICT `ISO_LOCAL_DATE_TIME` only: no space form, no SMART fixes. `"2026-10-31 24:00:00"` **throws** | `BackupSerializers.kt:44-56` |
| `LocalDate` | `ISO_LOCAL_DATE` | STRICT `ISO_LOCAL_DATE` | `BackupSerializers.kt:58-70` |
| Enums | the constant's name | | kotlinx default |
| `_created` (metadata) | `LocalDateTime.now().toString()`: **not** the formatter, so zero seconds are dropped and fractions are padded to groups of three | informational, never parsed for import | `BackupModels.kt:36-37` |

The three serializers are registered contextually (`backupSerializersModule`,
`BackupSerializers.kt:76-80`); entity fields of these types are `@Contextual`. The
`Json` settings are `ignoreUnknownKeys`, `coerceInputValues`, `encodeDefaults`,
`isLenient` (`BackupSerializers.kt:96-102`).

**The backup is not a byte copy of the database.** Amounts go through `toPlainString()`,
so a stored `1E+3` restores as `1000`: equal by `compareTo`, a different scale and TEXT.
Restore rewrites dates through the formatter, so a stored `2026-11-01 10:00:00` comes
back as `2026-11-01T10:00:00`.

Keys, versioning, receipts, the compatibility contract and the encrypted `PWENC`
envelope are in [backup-format.md](backup-format.md).
