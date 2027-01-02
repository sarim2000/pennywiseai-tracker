---
status: proposed
---

# Decimal amounts in common code

Android does all money arithmetic on `java.math.BigDecimal` (about 212 files) and stores amounts as its `toString()` in TEXT columns. `java.math` doesn't exist on Kotlin/Native. The iOS store works around that with `Long` minor units and [`MinorUnits`](../../shared/src/commonMain/kotlin/com/pennywiseai/shared/domain/money/MinorUnits.kt): ×1000 for BHD, JOD, KWD, LYD, OMR and TND, ×100 for every other currency including zero-decimal JPY and KRW. parser-core compiles for iOS through a partial `java.math.BigDecimal` shim (`parser-core/src/iosMain/kotlin/java/math/`) limited to about 18 significant digits.

We add a `core/decimal` module with `expect class Decimal`. On Android and the JVM it is `actual typealias Decimal = java.math.BigDecimal`, so Android arithmetic, stored TEXT and tests stay byte-identical. The iOS actual is an arbitrary-precision implementation that must match the JVM on:

- scale-sensitive `equals` (`1.0 != 1.00`) and scale-free `compareTo`
- `setScale` and `divide` under every `RoundingMode`
- `toString()`, including exponent forms such as `1E+3`, because `toString()` is what the database and backups store

Spike S2 chooses between wrapping `com.ionspin.kotlin:bignum` and growing the parser-core shim into a full implementation. Android's `Converters` and `BackupModels` serializers can't run on Native (they use `java.math`, `java.time` and `android.util.Log`), so they are the JVM oracle: S2 copies them verbatim into a JVM-only generator that records their output, and tests a common port against that recording on both JVM and Native. The `Money` and `sumByCurrency` tests run on both as well. Storage stays TEXT. `MinorUnits` stays as the bridge for minor-unit APIs.

## Rejected alternatives

- **Convert Android to `Long` minor units.** Every Android install would need a data migration, and rounding and scale behaviour would change in hundreds of call sites.
- **Use ionspin `BigDecimal` directly on every platform.** Android arithmetic, rounding and `toString()` output would change, and stored TEXT could drift.
- **`Double`.** Not exact.

## Consequences

- Android code keeps compiling unchanged: `Decimal` is `BigDecimal` there. Common code uses only the `expect` operators and extension functions `core/decimal` declares (`plus`, `minus`, `times`, `compareTo`, `setScale`, `stripTrailingZeros`, `toPlainString`, `RoundingMode`).
- The AGENTS.md money rules don't change: amounts stay currency-tagged, and `sumByCurrency` stays the only way to total a possibly mixed list.
- The parser-core shim is replaced by `core/decimal`, which removes its precision limit.
- No legacy iOS amounts are converted: the iOS app has no users, and it starts with a fresh database ([ADR-0005](0005-android-schema-is-canonical.md)).
