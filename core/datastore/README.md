# :core:datastore

Empty for now. It will hold the `user_preferences` DataStore in common code: `UserPreferencesRepository` and its focused contracts, which move here from `:app` in M3.5.

- **Belongs here:** DataStore-preferences keys, stores and their contracts. Keys are persisted names: never rename one.
- **Doesn't belong here:** Room, UI, platform code.
- **May depend on:** `:core:model`, `:core:common`, `androidx.datastore:datastore-preferences-core`.
- **Package:** `com.pennywiseai.core.datastore`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
