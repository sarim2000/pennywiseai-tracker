# :core:navigation

`NavKey`s, the per-tab back stacks and the `NavChrome` contract (the Compose pill on Android, the native bar on iOS).

- **Belongs here:** Navigation 3 keys, back-stack state and its `SavedStateConfiguration`.
- **Doesn't belong here:** Screens (they stay in `feature/*`).
- **May depend on:** `:core:common`, Navigation 3, savedstate.
- **Package:** `com.pennywiseai.core.navigation`
- **Owner:** maintainers

Built with `pennywise.kmp.compose` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
