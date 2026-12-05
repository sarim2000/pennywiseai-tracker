# :core:network

The Ktor client and its callers: exchange rates, the AI relay and webhooks.

- **Belongs here:** HTTP clients, request and response models, engine setup per platform (OkHttp on Android, Darwin on iOS).
- **Doesn't belong here:** Persistence, UI.
- **May depend on:** `:core:model`, `:core:common`, Ktor, kotlinx-serialization.
- **Package:** `com.pennywiseai.core.network`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
