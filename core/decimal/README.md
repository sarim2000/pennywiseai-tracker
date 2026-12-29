# :core:decimal

`Decimal`, the amount type of common code: `expect class Decimal`, with `actual typealias Decimal = java.math.BigDecimal` on Android and an arbitrary-precision implementation on iOS, plus `RoundingMode`. Stored amounts are its `toString()`, so the iOS actual matches the JVM exactly; the golden tables check it on both platforms ([spike S2](../../docs/spikes/s2-decimal.md)).

- **Belongs here:** The `Decimal` expect/actual pair, its rounding modes and the scale-sensitivity tests.
- **Doesn't belong here:** Money or currency logic (that is `core/model`).
- **May depend on:** None (its tests use `:core:dates` for the stored-format tables). The JVM and Android actuals are the one place common code may reach `java.math`.
- **Package:** `com.pennywiseai.core.decimal`
- **Owner:** maintainers

The common tests check the iOS actual against golden tables the real JDK writes
(`src/commonTest/golden/`, regenerated with `GOLDEN_REGEN=1`). They also check
ports of the app's converters and backup serializers against the formats in
`docs/stored-formats.md`. `docs/spikes/s2-decimal.md` records why the iOS side is
written in-house.

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
