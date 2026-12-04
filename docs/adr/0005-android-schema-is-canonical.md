---
status: proposed
---

# Android's database schema is the canonical schema

Two Room databases hold the same kinds of data. Android's `PennyWiseDatabase` is at version 75, stores amounts as `BigDecimal` TEXT, keeps every local profile in one file and exports its schema to `app/schemas/`. The iOS-only `SharedDatabase` in `shared/` is at version 22, stores `Long` minor units in `shared_*` tables, uses one file per profile and doesn't export a schema. Android's schema has tables v22 lacks (chat messages, webhooks, profiles, budget month snapshots, rule applications), and every user is on Android: the iOS app has none yet.

We make Android's `PennyWiseDatabase` the only schema. It moves into `core/database` (commonMain) with the same logical schema, the same file name (`pennywise_database`), the same driver (`AndroidSQLiteDriver`) and the same builder options on Android. iOS opens it with `BundledSQLiteDriver` and starts with a fresh database of this schema. Nothing is migrated from `SharedDatabase` ([ADR-0004](0004-one-kmp-codebase-with-compose-multiplatform.md)).

iOS-only features that the feature-delta audit keeps get new tables and columns through normal Android migrations first. These superset migrations are additive, rewrite no existing rows, and are the only Android schema changes this program makes. The list comes from the audit ([ios-android-feature-delta.md](../ios-android-feature-delta.md#schema-superset-for-m34)).

## Rejected alternatives

- **Keep both databases and share logic only.** That is the current state, and the duplication stays.
- **Make the shared v22 schema canonical.** Every Android install would need a data migration from decimal TEXT to minor units, and v22 has no chat, webhook, profile or budget snapshot tables.

## Consequences

- The move is guarded by tests: the exported schema JSON for the current version is byte-identical after the move, and a database created by the last released APK opens, reads and writes through the moved code at the same path.
- Each superset migration follows the usual rules: Kotlin defaults on every column, matching `BackupModels` fields with defaults, a `BackupSchemaGuardTest` update, and an update check on the API 26 AVD ([database-migrations.md](../database-migrations.md)).
- `app/schemas/` moves with the database, so the KSP `room.schemaLocation` and the paths in `database-upgrade-test.yml` change in the same PR.
- iOS gets Android's global unique keys and Android's profile model, all profiles in one file ([ADR-0010](0010-one-database-with-profile-rows-on-both-platforms.md)).
- `SharedDatabase` and its DAOs are frozen with `:shared` and deleted with it ([ADR-0012](0012-rebuild-the-ios-app-in-place.md)).
