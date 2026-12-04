# :core:database

The Room KMP database: `PennyWiseDatabase`, entities, DAOs, type converters, migrations and the exported schemas, moved from `:app` with the same logical schema, file path and identity.

- **Belongs here:** Room code and the guard tests that keep `app/schemas` byte-identical.
- **Doesn't belong here:** Repositories or business logic (`core/data`), UI. Migration SQL must run on SQLite 3.18 (`docs/database-migrations.md`).
- **May depend on:** `:core:model`, `:core:decimal`, `:core:common`, Room, androidx.sqlite.
- **Package:** `com.pennywiseai.core.database`
- **Owner:** maintainers

Built with `pennywise.kmp.room` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
