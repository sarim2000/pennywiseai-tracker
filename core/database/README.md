# :core:database

PennyWise's Room database: entities, DAOs, migrations and the first-run rows. The Android app stores everything in it; the iPhone app doesn't open it yet (it still uses `:shared`'s `SharedDatabase`).

- **Belongs here:** `PennyWiseDatabase`, its entities, DAOs, converters and migrations, the rules the database applies to its own rows (`rules/`), and the exported schemas (`schemas/`).
- **Doesn't belong here:** Where the file lives and which SQLite opens it (each platform's builder, on top of `withPennyWiseSetup()`), repositories, and anything that formats text for people.
- **May depend on:** `:core:dates` and `:core:decimal`.
- **Package:** `com.pennywiseai.tracker.data.database`, as before the move. Class names are part of the schema file path, so don't rename it.
- **Owner:** maintainers

Read [docs/database-migrations.md](../../docs/database-migrations.md) before changing an entity or a
migration, and [docs/backup-format.md](../../docs/backup-format.md) too for an entity: backups store them as they are.

Don't write `suspend fun PennyWiseDatabase.x()` in code iOS compiles: the Kotlin/Native linker
crashes on it (`ArchitectureTest`).

The JVM tests (`src/androidHostTest`) run on a real SQLite. `src/iosTest` opens the database on iOS.
The tests that need a phone's own SQLite, `FullUpgradeTest` among them, are in `app/src/androidTest`.

Built with `pennywise.kmp.room` (`build-logic`, see `docs/architecture.md`). A new project
dependency needs a line in `config/architecture/module-graph.txt` (`ModuleGraphRatchetTest`).
