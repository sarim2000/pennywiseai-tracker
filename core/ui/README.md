# :core:ui

Shared Compose Multiplatform components: `GroupedList`, `TransactionItem`, charts, `WavyMeter`, sheets, the scaffold, top bars, `UiText`.

- **Belongs here:** Feature-agnostic components that take plain parameters.
- **Doesn't belong here:** Any `feature/*` code (enforced by `ArchitectureTest`), repositories, Room.
- **May depend on:** `:core:designsystem` (once it is multiplatform), `:core:resources`, `:core:model`, `:core:decimal`, `:core:common`.
- **Package:** `com.pennywiseai.core.ui`
- **Owner:** maintainers

Built with `pennywise.kmp.compose` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
