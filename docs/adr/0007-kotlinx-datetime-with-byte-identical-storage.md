---
status: proposed
---

# kotlinx-datetime in common code, with byte-identical stored dates

About 250 Android files use `java.time`, which doesn't exist on Kotlin/Native. Dates are stored as TEXT by [`Converters`](../../app/src/main/java/com/pennywiseai/tracker/data/database/converter/Converters.kt):

- `LocalDateTime` is written with `DateTimeFormatter.ISO_LOCAL_DATE_TIME`. It always writes seconds (`2025-08-01T12:00:00`) and writes only the fraction digits it needs (`.5`). `LocalDateTime.toString()` differs: it drops zero seconds (`12:00`) and pads fractions to groups of three (`.500`).
- `LocalDate` is written with `ISO_LOCAL_DATE`.
- The reader also accepts older stored forms: `T` or space separated, with or without seconds and fractions (`parseStoredDateTime`), and treats `0000-00-00` as null.
- Some DAO SQL writes date-times itself with `strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')`, for example the category rename in `CategoryDao`, so millisecond forms are also in real databases.

String comparison of these values drives range queries (`DateQueryWindow`), ordering and backups.

We use `kotlinx-datetime` in commonMain behind a small `AppDates` compatibility layer in `core/common`. The common TypeConverters must write exactly the bytes today's `Converters` write and read every form today's reader accepts. The oracle is today's `Converters` output, recorded in `docs/stored-formats.md` (written by spike S2, PR #1674), not `toString()`. iOS uses the same converters on a fresh database, so the legacy iOS store's epoch milliseconds never need converting.

## Rejected alternatives

- **Keep `java.time`.** It isn't available on iOS.
- **Use `kotlinx-datetime`'s `toString()` and `parse()` directly.** They match `java.time`'s `toString()`, not the formatter Android stores with, so new rows would sort and compare differently from old ones.
- **Store epoch values on both platforms.** Every Android row would need rewriting, and civil dates (due dates, budget periods) would pick up time-zone shifts.

## Consequences

- The date port is test-gated before any converter moves. Write: for 10k random values, the stored bytes equal today's formatter output. Read: every historical form parses to the same value. Range membership: `DateQueryWindow` queries select the same rows before and after. DST gap and overlap days in at least three time zones. Backup JSON date forms round-trip.
- The catalog pins `kotlinx-datetime` 0.7.1 for `shared`, and `:app` resolves `0.8.0-0.6.x-compat` transitively. The toolchain upgrade moves everything to 0.8.0 and pins it in the KMP dependency matrix before the port starts ([ADR-0013](0013-latest-stable-toolchain.md)).
- Code that needs a clock or time zone gets it from a `TimeProvider` in `core/common`, so tests can fix both.
