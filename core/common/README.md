# :core:common

Dispatchers, the clock (`TimeProvider`), logging and `Result` helpers that every other module can use.

- **Belongs here:** Small, resource-free helpers with no domain meaning.
- **Doesn't belong here:** Money, models, strings, Compose, anything that needs another `core` module.
- **May depend on:** Kotlin stdlib, kotlinx-coroutines, kotlinx-datetime. No project modules.
- **Package:** `com.pennywiseai.core.common`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
