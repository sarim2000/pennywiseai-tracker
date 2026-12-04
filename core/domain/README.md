# :core:domain

Use cases and the business math: `RuleEngine`, spending, budget, loan, goal and insight calculations.

- **Belongs here:** Pure logic over models and repository contracts.
- **Doesn't belong here:** Compose (enforced by `ArchitectureTest`), Room, platform code.
- **May depend on:** `:core:data`, `:core:model`, `:core:decimal`, `:core:common`.
- **Package:** `com.pennywiseai.core.domain`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
