# Spike S4: Android's Room database in commonMain

**Question.** Can `PennyWiseDatabase` (schema v75: 32 entities, 26 DAOs, 32 manual and 44 auto
migrations, the converters and the first-run seeding callback) compile from `commonMain` for
Android and iOS, keep the installed file's identity, and behave the same on
`AndroidSQLiteDriver` and `BundledSQLiteDriver`?

**Answer: yes, with a short list of fixes.** With the type changes the move needs anyway
(`Decimal`, kotlinx-datetime) and a handful of small moves, the whole database compiles for
`android` and `iosSimulatorArm64`. Room KSP generates the DAOs, all 44 auto-migrations and the
`RoomDatabaseConstructor` for both targets, and both write a `75.json` that is byte-identical to
`app/schemas/.../75.json`. A file built from the v75 schema keeps its `user_version`, identity
hash and DDL when it is opened through a Context-free, by-path builder, and that builder reads
and writes the app builder's rows.

Most of the remaining work is the type migration (M3.1). Three findings need a decision before
M3.3:

1. **The Kotlin/Native linker crashes on any suspend function declared with a
   `PennyWiseDatabase` receiver.** Production code has none today. It needs a guard rule and an
   upstream bug report.
2. **A failure caught inside a nested `withTransaction` behaves differently on each driver.**
   Android silently rolls back the whole outer transaction. The bundled SQLite (iOS) rolls back
   only the inner block and commits the rest.
3. **The bundled SQLite has no ICU.** `lower()`, `upper()` and `LIKE` fold only ASCII on iOS.
   On Android they are Unicode-aware, so merchant search and matching differ for non-ASCII names.

## What was run

| Piece | Where | Runs in |
|---|---|---|
| `DatabaseFileIdentityTest`: v75 file → app builder → by-path builder → app builder | `app/src/test/.../data/database/` | `./init.sh app` |
| `IosProfileFileIsolationTest`: the profile-model (D11) fixture | `app/src/test/.../data/database/` | `./init.sh app` |
| Compile probe: the whole database package copied into `commonMain` | `spikes/room-common` | `-Ppennywise.spikes=true` only |
| `DriverBehaviour`: seeding, nested transactions, read isolation, connection settings | `spikes/room-common/src/commonTest` | JVM host, iOS simulator, Android device |
| `CommonConvertersTest`: a common `Converters` writes the app's stored TEXT | `spikes/room-common/src/commonTest` | JVM host, iOS simulator |

The spike module keeps no copy of the app's code. Its `copyAppDatabase` task copies
`app/.../data/database/**` on every build, plus the four app files that code reaches into and
`DefaultCategoryData`. `extractDatabaseCallback` lifts `DatabaseCallback` out of
`di/DatabaseModule.kt`. The probe therefore always runs against the current code. The module is
only included with `-Ppennywise.spikes=true`, so dropping it means deleting `spikes/` and three
lines in `settings.gradle.kts`.

```sh
# compile both targets (KSP + Kotlin), then the driver tests on JVM, iOS simulator and a device
./gradlew -Ppennywise.spikes=true --max-workers=2 \
  :spikes:room-common:compileAndroidMain :spikes:room-common:compileKotlinIosSimulatorArm64 \
  :spikes:room-common:testAndroidHostTest :spikes:room-common:iosSimulatorArm64Test \
  :spikes:room-common:connectedAndroidDeviceTest
# the verbatim copy (no rewrites), to see what breaks before any fix
./gradlew -Ppennywise.spikes=true -Pspike.rewrite=false :spikes:room-common:compileCommonMainKotlinMetadata
# the schema the probe exported, vs the app's
cmp spikes/room-common/build/schemas/com.pennywiseai.tracker.data.database.PennyWiseDatabase/75.json \
    app/schemas/com.pennywiseai.tracker.data.database.PennyWiseDatabase/75.json
```

`iosSimulatorArm64Test` uses a standalone (headless) boot of `iPhone 18 Pro` (override with
`-Pspike.iosDevice=...`). `connectedAndroidDeviceTest` installs only the module's own test APK,
not the app.

## Results

### Inventory (scripted greps over `app/.../data/database`)

- **DAO shapes: nothing to convert.** All DAO functions are either `suspend` or `Flow`: 341
  abstract suspend functions, 21 suspend functions with bodies and 78 `Flow`. The one
  non-suspend function, `allocationMergesForRename`, is a plain helper and not a query. There
  are no `LiveData`, `PagingSource`, `Cursor`, `@RawQuery`, `SupportSQLite*`, `ContentValues`,
  `Map`/multimap returns or `@Upsert`. There are 68 `@Transaction`, 2 `@Relation` and 3
  `@Embedded`, and all of them generate on both targets.
- **Migrations** all run on `SQLiteConnection`. The 7 auto-migration specs and every
  `MIGRATION_*` compile for iOS. Auto-migrations read `N.json` for every `from`/`to`. `48.json`
  was never committed, and nothing needs it (47→48 is manual).
- **Android-only and JVM-only references** (counts are unresolved-reference errors in the
  verbatim compile): `java.math.BigDecimal` (72), `java.time.LocalDateTime`/`LocalDate` (212), `java.time.Duration`/`YearMonth`/`LocalTime.MAX`,
  `java.util.UUID` (5), `System.currentTimeMillis` (1), `DateTimeFormatter` and
  `android.util.Log` (in `Converters`), and `@DeleteColumn.Entries`/`@DeleteTable.Entries`.
  The verbatim copy gives **482 errors across 48 files** in the common metadata compile, and
  iOS KSP stops at `MissingType` on every entity.
- **Reaches outside the package:** `Converters` → `data.webhook.WebhookSyncReason`;
  `TransactionDao` → `data.model.MerchantSuggestions`; `TransactionGroupDao` → `data.trip`;
  `PennyWiseMigrations` → `data.ledger`; `EntityExtensions` → `utils.CurrencyFormatter`;
  `DatabaseCallback` sits in the Hilt `di/DatabaseModule.kt`.
- **Android compiles the verbatim copy anyway.** The Android compilation of `commonMain` can
  see the JDK, so only `EntityExtensions` (`CurrencyFormatter`) fails there. iOS is the real gate.

### Compile probe, after the fixes

The line rewrites live in `spikes/room-common/build.gradle.kts`. The stand-ins in
`src/rewrite/` are: `Decimal` (an `expect` class, a typealias to `BigDecimal` on Android, and a
compile-only Double stand-in on iOS), an `AppDates` shim over kotlinx-datetime, `@ConstructedBy`
plus `expect object PennyWiseDatabaseConstructor`, a common `Converters`, and `WebhookSyncReason`
on its own. With them, **0 errors on both targets**:

- `kspAndroidMain` and `kspKotlinIosSimulatorArm64` each generate 72 files: DAOs, 44
  `AutoMigration_*_Impl` and the `PennyWiseDatabaseConstructor` actual.
- **`75.json` exported by both targets is byte-identical to `app/schemas`.** The probe copies
  the committed schemas without the latest one, so Room has to write it, and the `cmp` above
  passes. Room's identity hash `853dc3f61ec578086ca8a1cc281e11fc` is unchanged.
- The iOS test binary links and runs, after the workaround in blocker 1.

### Driver behaviour (`DriverBehaviour`, same code on each)

| | bundled, JVM | bundled, iOS sim | bundled, Android device | `AndroidSQLiteDriver`, device (the app's) |
|---|---|---|---|---|
| fresh file seeded by `DatabaseCallback` | ✓ | ✓ | ✓ | ✓ |
| caught failure in a nested `withTransaction` | inner rolled back, outer committed (SAVEPOINT) | same | same | **whole outer transaction rolled back, no exception** |
| read from another coroutine during an open write | sees last commit, doesn't wait | same | same | same |
| `journal_mode` / `foreign_keys` / `synchronous` / `recursive_triggers` | wal / 1 / 1 / 1 | same | same | same |
| `busy_timeout` | 3000 | 3000 | 3000 | 2500 |
| `sqlite_version()` | 3.50.1 | 3.50.1 | 3.50.1 | 3.44.3 (API 36 emulator; 3.18 on API 26) |
| `lower('ÄÖ')` / `upper('straße')` / `'é' LIKE 'É'` | ÄÖ / STRAßE / 0 | same | same | **äö / STRASSE / 1** (ICU) |
| `'É' = 'é' COLLATE NOCASE` | 0 | 0 | 0 | 0 |

The device was an API 36 arm64 emulator. The `AndroidSQLiteDriver` column was not run on the
API 26 AVD.

Why the nested result differs: `AndroidSQLiteDriver` reports `hasConnectionPool = true`, so Room
uses its pass-through pool, and `BEGIN`/`END` become `SQLiteDatabase.beginTransaction()`. Android
nests those by marking the outer transaction failed. With the bundled driver, Room runs its own
pool and nests with `SAVEPOINT`. `RoomCompat.withTransaction` already warns against catching
inside a transaction. The table shows what breaking that rule costs on each platform.

`datetime('now')` in the seed writes UTC in the space form (`2026-12-04 19:05:58`).
`LocalDateTime.now()` defaults write local time. That mix predates this spike, but the D5
epoch/civil-time note should mention it.

### Identity (`DatabaseFileIdentityTest`, JVM, bundled SQLite)

- A file built from `75.json` (every `createSql`, the setup queries and `user_version`, as
  MigrationTestHelper builds it) goes through three opens: the app's builder (`Context` +
  `"pennywise_database"`, migrations, `DatabaseCallback`), then a by-path builder
  (`Room.databaseBuilder(path) { PennyWiseDatabase_Impl() }`), then the app's builder again.
  After each open, `user_version` = 75, `room_master_table.identity_hash` = the exported hash,
  and the DDL in `sqlite_master` is unchanged. Each builder reads the other's rows, and the
  stored TEXT is identical (`250.50`, `2026-01-15T12:00:00`). Both report `wal` and
  `foreign_keys = 1`.
- A fresh install creates exactly the exported DDL, whichever builder creates the file.
- The folder holds only `pennywise_database` and its sidecars: `-wal`, `-shm`, and
  **`pennywise_database.lck`**, Room 3's open lock.
- Limit: `AndroidSQLiteDriver` needs a device, so both builders here use the bundled SQLite. The
  test pins the builder, the path and the schema, not the engine. `FullUpgradeTest` on the API 26
  AVD covers the engine.

### Profile model (`IosProfileFileIsolationTest`, for D11)

The fixture has two profiles, Personal and Travel, that overlap on transaction row ID 1 and hash
`sms-0001`, category `Trips` (plus every seeded category), tag `work`, card
`Example Bank`/`1234` and the `USD→INR` rate. The global unique keys in v75 are
`transactions.transaction_hash`, `categories.name`, `tags.name`, `cards(bank_name, card_last4)`
and `exchange_rates(from_currency, to_currency)`, plus row IDs. `merchant_mappings` (primary key
`merchant_name`) is another global key the fixture doesn't cover. Only `transactions`,
`account_balances`, `recurring_transactions` and the webhook tables have a `profile_id`.

- **One file per profile:** every insert succeeds, and each file returns only its own
  merchant, card nickname, rate and `profile_id`.
- **Merged into one file:** Travel's transaction, category and tag are **dropped silently**
  (`IGNORE` → -1). Travel's card and rate **delete Personal's** (`REPLACE`). A plain `INSERT` of
  each overlapping row is rejected.
- **Pending erasure:** deleting Travel's file and its sidecars leaves Personal's file and rows
  untouched. Travel reopens empty.
- **Shortcut to a non-active profile:** the write lands only in the destination's file.

## Blockers (issue checklist)

- [ ] **1. Kotlin/Native backend crash on `suspend fun PennyWiseDatabase.x()`** (M3.3, guard
  now). Linking any binary that declares a suspend function with a `PennyWiseDatabase`
  extension receiver fails in `NativeSuspendFunctionsLowering`:
  `IrConstructorCallImpl ... CONSTRUCTOR_CALL ... androidx.room3.AutoMigration is not expected`.
  The `isRestrictsSuspensionReceiver` check reads the class's `@Database` annotation, and the
  `AutoMigration(from, to)` entries without `spec` fail to convert (Kotlin 2.4.21, Room 3.0.3).
  `db.withTransaction { }` is fine because that extension is declared on `RoomDatabase`. Writing
  `spec = AutoMigrationSpec::class` explicitly is rejected by Room. Production code has no such
  function today (the JVM tests in `app/src/test` do, which is harmless there).
  Fix: a Konsist rule against `suspend fun PennyWiseDatabase.` in common code (declare the
  function on `RoomDatabase`, or pass the database as a parameter), and a Kotlin YouTrack report
  with this two-line reproducer:
  `suspend fun PennyWiseDatabase.n() = categoryDao().getAllCategoriesList().size` called from a
  test.
- [ ] **2. Nested-transaction failure semantics differ by driver** (M3.2). See the table above.
  Pick one contract. Either keep "never catch inside a transaction" and enforce it, or make
  `RoomCompat.withTransaction` fail the outer transaction on both drivers (for example, a
  rollback-only flag in a coroutine context element that rethrows at the outermost block).
  Bodies to audit, each with a `try`/`catch` inside `withTransaction`:
  - `aiaccess/AiTools.kt:198` (catches `Refused` per row inside one batch transaction)
  - `data/backup/BackupImporter.kt:466`/`473`/`806` (catches non-SQL exceptions around
    `@Transaction` DAO calls; SQL ones are rethrown)

  Move `DriverBehaviour` into `core/database` `commonTest` plus `androidDeviceTest` as the
  guard.
- [ ] **3. No ICU in the bundled SQLite** (M3.2 decides, M3.3 implements). `lower()`/`upper()`
  and `LIKE` are ASCII-only on iOS, so these queries match differently for non-ASCII merchant
  names:
  - `TransactionDao.kt` merchant suggestions: `LIKE` at lines 30–49, `LOWER(merchant_name) = LOWER(:merchant)` at 668
  - `TransactionGroupDao.kt:71` search (`LIKE`)

  `COLLATE NOCASE` is ASCII-only on both platforms already. Options: fold case in Kotlin and
  query a normalized column, register a Unicode `lower` on the bundled connection if the driver
  allows it, or accept and document the iOS difference.
- [ ] **4. JVM types in entities, DAOs and migrations** (M3.1, after M2's `Decimal` and
  `AppDates`):
  - `BigDecimal.ZERO` (14 uses) can't come through a typealiased `actual`, because Java statics
    aren't a companion. It needs a top-level `Decimal` constant.
  - `+`, `-` and `*` on `BigDecimal` are JVM-stdlib extensions, so `core/decimal` must declare
    them.
  - 43 `LocalDateTime.now()`/`LocalDate.now()` calls, most of them default arguments, need `AppDates.now()`
    (and a clock for tests).
  - Also: `Duration.between`, `YearMonth`, `LocalTime.MAX`, `plusNanos`, `UUID.randomUUID()`
    (`kotlin.uuid.Uuid`), `System.currentTimeMillis()`.
  - kotlinx 0.7 deprecates `LocalDate.dayOfMonth` in favour of `day`.

  The spike's `AppDates.kt` is a first cut of each mapping.
- [ ] **5. `Converters` on common types** (M3.1). `DateTimeFormatter` and `android.util.Log` must
  go. kotlinx's `toString()` is not `ISO_LOCAL_DATE_TIME`: it drops `:00` seconds and pads the
  fraction to 3, 6 or 9 digits, so it needs its own writer. The
  `yyyy-MM-dd HH:mm:ss` fallback read needs a twin. The spike's `converter/Converters.kt` and
  `CommonConvertersTest` are a starting point. M2.6's byte-identity tests are the real gate.
- [ ] **6. `WebhookSyncReason` lives in `data/webhook/WebhookModels.kt`** (M3.2). That file is
  webhook payload code with its own `java.time`. Move the enum next to the webhook entities.
- [ ] **7. Code the DAOs and migrations call moves with them** (M3.3):
  - `data/model/MerchantSuggestion.kt`
  - `data/trip/Trips.kt` (`resolveTripSave`, `tripExclusionFor`, `TripOverlapException`)
  - `data/ledger/TransferPairs.kt` and `data/ledger/ManualBalanceSum.kt`

  All compile in common once the types move.
- [ ] **8. `entity/EntityExtensions.kt` uses the app's `CurrencyFormatter`** (M3.2). Move these
  display helpers out of the entity package, or keep them in `:app` until `CurrencyFormatter`
  is common.
- [ ] **9. `@DeleteColumn.Entries` / `@DeleteTable.Entries`** (`PennyWiseMigrations.kt:796`,
  `:878`, M3.2). These are JVM-only repeatable containers. Write them as repeated `@DeleteColumn(...)`
  annotations. The spike shows the generated auto-migrations and `75.json` stay the same.
- [ ] **10. `@ConstructedBy(PennyWiseDatabaseConstructor::class)`** plus
  `expect object PennyWiseDatabaseConstructor : RoomDatabaseConstructor<PennyWiseDatabase>`
  (M3.3). iOS has no reflection to find `PennyWiseDatabase_Impl`. Room generates the actuals
  (verified on both targets).
- [ ] **11. Move `DatabaseCallback` out of `di/DatabaseModule.kt`** (M3.2). It is already common
  code: the spike lifts it verbatim and it seeds correctly on all four drivers. For the iOS
  file-per-profile model, it seeds profiles 1 "Personal" and 2 "Business" into every file. The
  profile-model ADR should say which profile row a profile's file gets (M3.3/M5).
- [ ] **12. One place for the builder options** (M3.3). Extract the shared configuration (the
  migrations and the callback) so that the Android factory (`Context`, `DATABASE_NAME`,
  `AndroidSQLiteDriver`) and the iOS factory (absolute path, `BundledSQLiteDriver`) can't drift.
  Point `DatabaseFileIdentityTest`'s two builders at it.
- [ ] **13. Catch `androidx.sqlite.SQLiteException`, not `android.database.SQLException`**
  (`data/backup/BackupImporter.kt:78`, `:224`; when backup moves). On Android the first is a
  typealias of the second; on iOS only the first exists. Related: in JVM unit tests the
  android.jar stub drops SQLite's error text, so tests can't assert on the message.
- [ ] **14. Room's `.lck` sidecar** (M3.3, M5). Room 3 keeps `<name>.lck` next to the database.
  Profile erasure, "delete database" and any folder copy must handle `-wal`, `-shm` and `.lck`
  together. (Seen on the JVM with both builders; not checked on device.)
- [ ] **15. `androidDeviceTest` doesn't see `commonTest`** with the Android KMP library plugin
  (M3.3). Share the sources by `srcDir`, as the spike does, or move the device tests.
- [ ] **16. Keep the package `com.pennywiseai.tracker.data.database`** for `PennyWiseDatabase`
  in `core/database` (M3.3). Several things depend on the class's full name: the schema folder
  name, MigrationTestHelper's asset path and about 1,200 baseline-profile entries. Keeping the name keeps all of them valid.
- [ ] **17. Move the schemas and their readers** (M3.3). See the next section.

Not blockers, for the record: `busy_timeout` (2500 vs 3000) and the SQLite version (iOS gets
3.50.1; migrations keep running on Android's own SQLite, down to 3.18).

## Path changes when `app/schemas/` moves

The spike used the Room 3 Gradle plugin (`id("androidx.room3")`, the same version as Room). With
two KSP targets, the plugin declares the schema directory as a task input, copies each target's
export back, and fails if two targets disagree. The current KSP argument does none of that.

| File | Today | After the move (`core/database`) |
|---|---|---|
| `app/build.gradle.kts:219–222` | `ksp { arg("room.schemaLocation", "$projectDir/schemas") }` | drop; in `core/database/build.gradle.kts`: `plugins { id("androidx.room3") }` + `room3 { schemaDirectory("$projectDir/schemas") }`, and `kspAndroid`/`kspIos*` Room compiler deps |
| `app/build.gradle.kts:386` | `android.sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")` | the same for wherever `FullUpgradeTest`/`RoomTestUtil` live: `rootProject.file("core/database/schemas")` if they stay in `:app`; for a KMP device test, check how the Android KMP library plugin adds device-test assets (not verified) |
| `.github/workflows/database-upgrade-test.yml:11–13`, `:20–22` (both `paths:` lists) | `app/schemas/**`, `app/src/main/java/.../data/database/**`, `app/src/androidTest/java/.../data/database/**` | `core/database/schemas/**`, `core/database/src/**`, plus `core/database/build.gradle.kts` (keep `app/build.gradle.kts` while the app opens the DB) |
| same file, `:86`, `:90`, `:98–99` | `:app:connectedStandardDebugAndroidTest … FullUpgradeTest`, results under `app/build/outputs/androidTest-results/connected/debug/flavors/standard/` | only if `FullUpgradeTest` moves: the module's connected-test task and its results path |
| `ManualOpeningCurrencyMigrationTest`, `MerchantSuggestionsTest`, `TransactionsByAccountSqlTest`, `DatabaseFiles.kt` (all `app/src/test/.../data/database/`) | read `listOf("schemas", "app/schemas")` | add `core/database/schemas`, or move with the code to `commonTest` |
| `docs/database-migrations.md:57`, `:83`, `:95`; `.agents/skills/backup-maintainer/SKILL.md:100`; `docs/architecture.md:234` | name `app/schemas/...` / "schemas stay in `:app`" | the new path |

The guard for this move is the check this spike ran: Room on the moved module writes a
`<SCHEMA_VERSION>.json` that `cmp`s equal to the pre-move file.

## Not verified

- `AndroidSQLiteDriver` on the API 26 AVD (SQLite 3.18). The device column above is an API 36
  emulator.
- Opening a file written by a real released APK on a device through the moved code. The identity
  test uses a file built from `75.json`, on the bundled SQLite.
- `iosArm64` (device) link and any app-size or startup cost of the database on iOS.
- The iOS `Decimal` here is a compile-only stand-in. Stored-TEXT identity on iOS is S2's question.
