# :core:data

Repositories, the ledger helpers (`data/ledger`) and the platform-free core of SMS processing.

- **Belongs here:** Repository implementations over `core/database`, `core/datastore` and `core/network`.
- **Doesn't belong here:** UI, Compose, platform APIs (behind `core/platform` interfaces instead).
- **May depend on:** `:core:database`, `:core:datastore`, `:core:network`, `:core:model`, `:core:decimal`, `:core:common`, `:core:platform`, `:parser-core`.
- **Package:** `com.pennywiseai.core.data`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
