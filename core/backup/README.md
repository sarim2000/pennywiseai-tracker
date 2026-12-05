# :core:backup

The backup wire contract (`BackupModels`), the importer and exporter, and PWENC encryption.

- **Belongs here:** Backup serialization and crypto. Every serialized field has a Kotlin default (`BackupSchemaGuardTest`, `docs/backup-format.md`).
- **Doesn't belong here:** UI, platform file pickers (they go through `core/platform`).
- **May depend on:** `:core:data`, `:core:database`, `:core:model`, `:core:decimal`, `:core:common`, kotlinx-serialization, cryptography-kotlin.
- **Package:** `com.pennywiseai.core.backup`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
