# :core:model

Plain domain models: `Money`, `Currency`, `MinorUnits` and the enums stored by name.

- **Belongs here:** Immutable data types and their pure helpers, `@Serializable` where they cross a wire.
- **Doesn't belong here:** Room entities (`core/database`), repositories, Compose, platform code. Enum entries are persisted names: never rename one.
- **May depend on:** `:core:decimal`, `:core:common`, kotlinx-serialization, kotlinx-datetime.
- **Package:** `com.pennywiseai.core.model`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
