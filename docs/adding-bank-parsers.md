# Adding a Bank SMS Parser

Bank parsers live in the **`parser-core`** module (pure Kotlin, no Android
dependencies) so they can be reused across platforms. For anything more than a
trivial tweak, prefer the **`parser-author`** skill (`.agents/skills/parser-author/`), which owns this
end-to-end (read samples → write/extend parser → tests → register → run tests).

## Where parsers live
`parser-core/src/main/kotlin/com/pennywiseai/parser/core/bank/`

## Base class — pick the right one
All parsers extend `BankParser`. But:

- **Indian banks** MUST extend `BaseIndianBankParser` to inherit centralized
  mandate, subscription, and balance-update logic.
- **UAE banks** MUST extend `UAEBankParser` for currency and transaction-type
  handling.
- **Iranian banks** extend `BaseIranianBankParser` (Persian-digit amounts,
  Iranian SMS shapes).
- **Thai banks** extend `BaseThailandBankParser`.
- **Salvadoran banks** extend `BaseElSalvadorBankParser`.
- Everything else extends `BankParser` directly.

## Key methods
- `getBankName()` — the bank's display name.
- `canHandle(sender: String)` — whether this parser handles SMS from a sender.
- `parse(smsBody, sender, timestamp)` — returns `ParsedTransaction` or `null`
  (it's an `open fun` with a default implementation; override it only when the
  bank needs custom parsing).

## Commonly overridden
- `extractAmount()` — bank-specific amount patterns.
- `extractMerchant()` — bank-specific merchant extraction.
- `extractTransactionType()` — only for special cases.
- `extractBalance()` — when the bank phrases balances differently from the
  base-class defaults (`ICICIBankParser` is a worked example).

## Registration — order matters
Add the new parser to the `BankParserFactory.parsers` list in
`parser-core/.../bank/BankParserFactory.kt`.

The factory dispatches by content: for a matching sender, every candidate
parser's `parse()` runs in list order until one returns a transaction. That
makes registration order part of correctness — place your parser **above** any
broader parser whose `canHandle()` could also claim your senders. The ordering
comments inside the file explain existing precedence rules; keep them accurate.

## Return type & imports (parser-core)
Use `ParsedTransaction` from parser-core:
- `com.pennywiseai.parser.core.TransactionType`
- `com.pennywiseai.parser.core.ParsedTransaction`
- `java.math.BigDecimal` for amounts

The same sources also compile for iOS, where `parser-core/src/iosMain` stands
in for the JDK: `BigDecimal` (string constructor, `toBigDecimal[OrNull]`,
`setScale`, `+ - *`, comparisons), `RoundingMode`, `Normalizer` and
`Currency.getInstance`. Any other `java.*` API, `String.format`/`.format(`,
`Math.`/`Character.`/`System.`/`Locale`, or a `BigDecimal` method the stand-in
lacks (`stripTrailingZeros`, `pow`, `movePoint…`, …) breaks the iOS build.
`IosCompatibilityTest` (part of `:parser-core:test`, so CI) fails on those;
add the API to the stand-in or avoid it. On a Mac,
`./gradlew :parser-core:iosSimulatorArm64Test` also checks that every sample
in `src/test/resources/ios-parity.tsv` parses the same on iOS as on the JVM.

## Using a parser result in the app
Convert with `com.pennywiseai.tracker.data.mapper.toEntity()`, which maps
`ParsedTransaction` → `TransactionEntity` and handles cross-module type
conversions.

## Tests
Parser tests MUST use the shared `ParserTestUtils` JUnit 5 helpers — see
[`docs/parser-test-standards.md`](parser-test-standards.md). Run them with:

```bash
./gradlew :parser-core:test          # or :parser-core:jvmTest
```

## Auditing a real phone's SMS
To find what the parsers miss on a phone with real bank SMS (yours, or a tester's
handset), plug it in over adb and run:

```bash
scripts/sms-corpus-audit.sh -s <serial> --list                  # senders + counts
scripts/sms-corpus-audit.sh -s <serial> --sender BANKSMS --sender "Some Bank"
```

It exports those senders' inbox into a private temp directory outside the repo,
runs every message through `BankParserFactory` (via `SmsCorpusAuditTest`, which
normal test runs skip), and prints per sender how many parsed and which parser
claims it, then the unparsed messages grouped by shape with digits masked. Without
`--sender` it audits every alphanumeric sender. The data is deleted at the end
unless you pass `--keep`; `--help` lists the rest. The output is still real SMS:
turn a missed shape into a test by rewriting it with synthetic values (Hard
Constraint 4), never by copying it.

## Coverage
The full list of supported banks and transaction patterns lives in
[`docs/BANK_SUPPORT.md`](BANK_SUPPORT.md) and
[`docs/supported-banks.json`](supported-banks.json) — the authoritative source,
kept in sync with the parsers (do not maintain a hand-copied list elsewhere).

After adding, removing, or renaming any parser, regenerate the docs:

```bash
./scripts/update-supported-banks.sh
```

`SupportedBanksDocTest` fails in CI when the generated files drift from the
registry.
