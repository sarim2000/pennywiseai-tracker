# Spike S2: `Decimal` in common code, and the stored formats

> **Update (2026-12-28).** The date half (`JavaTimeText`, `parseStoredDateTime`) moved into
> `:core:dates` as `StoredDates`, and the stored-format tests now run that code. The types there
> are `java.time`'s on Android, not kotlinx-datetime's.

**Question.** Can common code do Android's money arithmetic on iOS with exactly
`java.math.BigDecimal`'s results (scale-sensitive `equals`, every rounding mode,
`toString()` with exponent forms, since that's the stored TEXT)? Should the iOS side wrap
`com.ionspin.kotlin:bignum` or be written in-house? And can the app's real Room
converters and backup serializers compile against it and `kotlinx-datetime` and write the
same bytes?

**Decision: in-house.** `:core:decimal` has `expect class Decimal`. On Android it is
`actual typealias Decimal = java.math.BigDecimal`; on iOS it is an arbitrary-precision
`BigInt` unscaled value with an `Int` scale (about 800 lines with no dependencies). It
matches the JDK on all 11,302 golden rows on the iOS simulator, and 20,000 random cases
there keep the arithmetic identities (those aren't compared with the JDK). ionspin is the wrong model: it has no scale (`1.0 == 1.00`, `450.00` reads
back as `450`), its `toString()` differs (`1.0E+3`), and it was 30–60× slower here. The
converter and serializer copies write the app's bytes and read its forms on both
platforms (9,839 golden rows). `docs/stored-formats.md` records those formats.

## Versions

| Piece | Version |
|---|---|
| Kotlin | 2.4.21 (`-Xexpect-actual-classes`) |
| JDK (golden tables written with) | 21.0.13 |
| kotlinx-datetime | 0.8.0 (catalog), `core/decimal` commonTest only |
| kotlinx-serialization-json | 1.13.0, commonTest only |
| ionspin `bignum` (compared, not added) | 0.4.0, the latest on Maven Central |
| Simulator | iPhone 18 Pro, iOS 27.2, `iosSimulatorArm64Test` (debug test binary) |

The spike was first run on kotlinx-datetime 0.7.1 and kotlinx-serialization-json 1.12.0;
both golden tables were re-run on the versions above and still pass on the JVM and the
simulator.

## What was built

```
core/decimal
  commonMain   Decimal.kt            expect class Decimal, expect enum RoundingMode, decimalOf, unscaledValueString,
                                     String.toDecimalOrNull, Double.toDecimal
               DecimalOperators.kt   Decimals.ZERO/ONE/TEN, + - * / % unary-, inc/dec, toDecimal()
  androidMain  Decimal.android.kt    typealiases to java.math, actual funs calling the JDK/stdlib
  iosMain      Decimal.ios.kt        the JDK's algorithms for scale, rounding, toString, parsing, hashCode
               BigInt.kt             sign + magnitude (IntArray, base 2^32), Knuth division
  commonTest   DecimalGoldenTest, DecimalScaleTest, DecimalEdgeTest, DecimalPropertyTest, DecimalBenchmark (opt-in)
               storedformats/        Converters, parseStoredDateTime, BackupSerializers ported to Decimal +
                                     kotlinx-datetime; JavaTimeText (the three java.time formatters);
                                     StoredFormatsGoldenTest
               golden/               decimal.tsv, stored-formats.tsv
  androidHostTest  DecimalGoldenGenerator, jvmoracle/ (app code copied verbatim + StoredFormatsGoldenGenerator)
```

The golden tables follow parser-core's `ios-parity.tsv` pattern. A JVM test, off unless
`GOLDEN_REGEN=1`, writes the expected column. The common tests read the file through
`readGolden`: from `-Dpennywise.golden.dir` on the JVM, and from `SIMCTL_CHILD_GOLDEN_DIR`
on the simulator. For `decimal.tsv` the generator runs the same `DecimalOps` code the
test runs, which on the JVM *is* `java.math.BigDecimal`. For `stored-formats.tsv` it
runs the app's own converter and serializer code, copied verbatim, because
`:core:decimal` can't depend on `:app`.

## Shape decisions

| Decision | Why |
|---|---|
| `Decimal` is **not** a `Number` in common code; `toDouble/toFloat/toLong/toInt` are members | With `Number` as a supertype the typealias fails `EXPECT_ACTUAL_INCOMPATIBLE_CLASS_SCOPE` on `toShort`/`toByte`: Kotlin sees `BigDecimal`'s inherited `java.lang.Number.shortValue` as abstract, and an `expect` member can't be declared to match. On Android it still is a `Number` |
| Every other member is declared exactly as `BigDecimal` declares it (`add(augend)`, `divide(divisor, scale, roundingMode)`, `max(val)`…) | An `actual typealias` to a Java class matches members one by one. Constructors `(String)`, `(Int)`, `(Long)`, `compareTo` and all 23 members matched first try |
| `expect enum class RoundingMode` + `actual typealias RoundingMode = java.math.RoundingMode` | Works as is; same constants and order |
| `BigDecimal.ZERO/ONE/TEN` → `Decimals.ZERO/ONE/TEN`; `BigDecimal.valueOf(long[, scale])` → `decimalOf` | Java statics aren't a companion, so a typealias can't expose them. Moved code must change these call sites (482 `BigDecimal.ZERO` uses in `app/src/main`) |
| Operators and `toDecimal()` are plain common extensions over the `expect` members, not `expect` funs | On Android they compile to the same calls the stdlib's JVM-only operators make (`div` = `divide(other, HALF_EVEN)`). The plan's M2.1 "expect extension operators" aren't needed |
| `unscaledValue()` → `unscaledValueString()`, `toBigDecimalOrNull()` → `toDecimalOrNull()`, `Double.toBigDecimal()` → `Double.toDecimal()` are `expect` funs | Common code has no `BigInteger`, and the last two must call the stdlib on Android to stay byte-identical |

## Results

### Behaviour against the JDK

| Suite | Android host (JVM) | iOS simulator |
|---|---|---|
| `DecimalGoldenTest`: 11,302 rows: 547 parses (450 random values in every text form, 66 hand-picked, 31 invalid) and 97 `toDecimalOrNull`, 1,032 doubles, 5,400 binary ops (add, subtract, multiply, compare, max, min, exact/mode/scale divide, `/`, remainder) on 450 pairs, 2,176 `setScale`, 1,024 `movePoint`, 972 `pow`, plus constructors | pass | pass |
| `DecimalScaleTest`: `1.0` vs `1.00`, the JDK's `RoundingMode` table for every mode, `divide` in every mode, the exponent forms (`1E+3`, `1E-7`, `0.000001`, `0E+2`, `123.4500`), round trips | pass | pass |
| `DecimalPropertyTest`: 20,000 random pairs up to 39 digits (round trips, `a + b - b`, `compareTo` vs `subtract`, `equals` vs scale, `q × b + r = a`) | pass | pass |
| `StoredFormatsGoldenTest`: 9,839 rows, see `docs/stored-formats.md` | pass | pass |
| `MoneyTotalsTest`: `Money` + `sumByCurrency` on `Decimal` | pass | pass |

The first golden run on iOS had 23 mismatches out of 10,552 rows, all fixed:

1. Kotlin 2.4's `String.toBigDecimalOrNull()` reads non-ASCII digits (`"١٢٣"` → 123). The parser-core shim and older stdlibs didn't.
2. JDK 21's `movePointLeft(0)` / `movePointRight(0)` still turn a negative scale into 0 (`1E+3` → `1000`). It isn't a no-op.
3. Kotlin/Native's `Double.toString()` isn't the JDK's shortest representation (`8.105577047313059E16` vs the JDK's `8.10557704731306E16`), so `Double.toDecimal()` differed. The iOS actual now computes the JDK 19+ shortest decimal itself. It reads back as the double, is the closest such decimal (ties to even), and considers two digits when one would do. It matched on 1,032 doubles, including subnormals and extremes.

The stored-formats port matched on its first run, including the java.time behaviours a
kotlinx parser wouldn't reproduce: a lower-case `t`, a bare `.` fraction, `24:00:00` as
the next midnight, the SMART day clamp, and year sign rules.

### ionspin `bignum` 0.4.0, probed on the simulator

| Probe | ionspin | JDK / `Decimal` |
|---|---|---|
| `1.0 == 1.00` | `true` (same hash) | `false` |
| `toString()` of `1000`, `123.4500`, `450.00` | `1.0E+3`, `1.2345E+2`, `4.5E+2` | `1000`, `123.4500`, `450.00` |
| scale of `450.00` | not tracked (`toStringExpanded()` gives `450`) | 2 |
| `1.10 * 2.0` | `2.2` | `2.200` |
| `1 / 3` without a mode | throws, asks for a `DecimalMode` | throws (exact `divide`) |

Wrapping ionspin would mean rebuilding scale, rounding and formatting on top of it,
which is most of the work done here anyway. The only reusable piece would be its integer
type.

### Speed, iOS simulator debug test binary, 100,000 operations, ms (3 rounds)

| Operation | `Decimal` (iOS) | ionspin `BigDecimal` | `BigDecimal` (JVM host, JIT) |
|---|---|---|---|
| parse `"1234567.89"` | 56–62 | 2,429–2,498 | 8–11 |
| add into a running total | 38–40 | 2,063–2,155 | 0–6 |
| `compareTo` | 13–14 | 397–445 | 1–4 |
| `toString()` | 69–70 (110 before a 1–2-word fast path) | 897–942 (`toStringExpanded`) | 6–16 |
| `× rate` then `setScale(2, HALF_EVEN)` | 136–145 | 3,575–3,851 | 1–9 |
| `stripTrailingZeros()` into a `HashSet` | 68–72 | 1,320–1,402 | 12–28 |

That's under 1.5 µs per operation unoptimised. `DECIMAL_BENCH=1` reruns the `Decimal`
columns (see `DecimalBenchmark`); the ionspin run wasn't kept. Not measured: a release (`-opt`) binary or a device.

### Size

| Artifact | Size |
|---|---|
| `:core:decimal` iosSimulatorArm64 klib, zipped | 54 KB |
| ionspin `bignum-iosSimulatorArm64Main-0.4.0.klib` | 330 KB |

Linked-binary growth wasn't measured (M0.6 measures the IPA).

### Real code compiled against `Decimal` and kotlinx-datetime (Android and iOS)

- **`Converters`** amount and date pairs plus `parseStoredDateTime`: changed only in imports and the date constructor (`storedformats/Converters.kt`). Writing `ISO_LOCAL_DATE_TIME` takes a kotlinx format builder (`secondFraction(1, 9)` inside `optional`), which gives the JDK's bytes. Reading needs a hand-written parser (`JavaTimeText`) for the reasons above.
- **`BackupSerializers`** (the three `KSerializer`s, the contextual module, `backupJson`): changed only in imports. Checked through `ContextualSerializer(Decimal::class)` with the module. Room's `@ColumnTypeConverter` and `@Serializable` entities weren't compiled here; spike S4 covers converters under Room KSP in common code.
- **`Money` / `sumByCurrency`**: compile and pass unchanged, minus `Money.format`. The spike's copy (`MoneyTotalsTest`) isn't kept, so money has one definition; the tests move with the real `Money`.
- **`CurrencyFormatterTest`** (32 tests): only its 3 `Money`/`sumByCurrency` tests were ported, in that copy. The other 29 test `CurrencyFormatter` itself. That class can't compile for iOS yet: it uses `java.text.NumberFormat`, `java.text.DecimalFormatSymbols`, `java.util.Currency`, `java.util.Locale`, `BankParserFactory` (parser-core's JVM API) and `MinorUnits` (`:shared`). Moving it is M2.4.

### parser-core

- `./gradlew :parser-core:test :parser-core:iosSimulatorArm64Test`: pass (2,582 JVM tests; 9 iOS tests including `IosParityTest` over all 853 rows of `ios-parity.tsv`).
- `PARITY_REGEN=1 ./gradlew :parser-core:jvmTest --tests '*IosParityFixture*'` rewrote `ios-parity.tsv` byte-for-byte, so the corpus is current.
- The shim's limits (16 integer / 18 significant digits) aren't reached by the corpus. Of 853 samples, 737 parse, and the largest amount or balance has 10 integer digits and 9 significant digits (`1870000000.00`). The 20 bodies with 15+ digit runs are reference numbers, not amounts. parser-core wasn't moved to `core/decimal` (M2.2).

## Follow-ups for M2.1 (productionizing)

- `MathContext` isn't in the API: `divide(x, MathContext.DECIMAL64/128)` (`BalanceChart.kt:183`, `BudgetCarry.kt:132`) and `round(MathContext(n))` (`BudgetGroupRepository.kt:79`, `StatementTable.kt:268`). Add them. A `MathContext` rounds to significant digits, so a fixed-scale `divide(x, scale, mode)` isn't the same; use one only where the caller is shown to give the same result.
- JVM-only stdlib helpers moved code uses: `Iterable.sumOf { BigDecimal }` (31 call sites to check), `Int/Long/String.toBigDecimal()` (covered by `toDecimal()`), and `BigDecimal.ZERO` → `Decimals.ZERO`.
- Speed: add a `Long` fast path for the unscaled value, like the JDK's `intCompact`, if release-build numbers call for it.
- Exception messages differ from the JDK's in places (e.g. `/ by zero`). The types match.
- `Decimal.toDouble()` and `toFloat()` go through Kotlin/Native's `String.toDouble()`/`toFloat()`. The golden rows match, but correct rounding isn't proven in general.
