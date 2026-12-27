# :core:dates

`LocalDate` and `LocalDateTime` for common code, and the text they are stored as. On Android they *are* `java.time`'s (a typealias), so app code needs no change when code that uses them moves here; on iOS they wrap kotlinx-datetime.

- **Belongs here:** The two types with the members common code uses, the current date and time, and `StoredDates` (the database and backup text, [docs/stored-formats.md](../../docs/stored-formats.md)).
- **Doesn't belong here:** Date text for people (that depends on the app language), and business rules such as budget cycles.
- **May depend on:** No project module. Only the iOS side uses kotlinx-datetime.
- **Package:** `com.pennywiseai.core.dates`
- **Owner:** maintainers

In common code, compare with `<` and `>` (import `compareTo`), not `isBefore`/`isAfter`, and don't
rely on `hashCode()` being the same on both platforms.

The tests run on both platforms. On Android they run against `java.time` itself, so they pin iOS
to the JDK. The stored text is checked by `stored-formats.tsv` in `:core:decimal`'s tests.

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
