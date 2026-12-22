# Autocent (PennyWise Fork) — Agent Guide

Autocent is a privacy-first, AI-powered expense tracker (derived from
[PennyWise](https://pennywise.zynth.dev)) that extracts transactions from bank
SMS **entirely on-device**. This repository is an Android-only fork (Jetpack
Compose + Material 3); it contains the `app` module, a Kotlin Multiplatform
`shared` module, a `parser-core` module, a `pennywise-web` frontend, and `relay`.

**Rebranding & upstream compatibility:** User-facing strings across `app`,
`pennywise-web`, and `relay` are branded **Autocent** via centralized constants
(`Constants.Brand` / `Constants.Links`, `BrandConfig.kt`, `relay/src/brand.ts`,
`relay/dashboard/src/lib/brand.ts`). Packages (`com.pennywiseai.tracker`),
file/class names, and `.pennywisebackup` import support remain unchanged so
upstream merges stay clean; new exports use `.autocent`.

- **Web & upstream-version rule:** Keep `scripts/upstream_sync_state.json`'s
  `base_commit`, `upstream_version`, and `upstream_version_code` in sync with
  every upstream pull via `python scripts/upstream_sync.py advance-base <sha>`.
  `app/build.gradle.kts` reads them into `BuildConfig.UPSTREAM_BASE_VERSION` /
  `UPSTREAM_BASE_COMMIT` (shown on **About**), and `advance-base` updates the
  `<!-- UPSTREAM_BASE -->...<!-- /UPSTREAM_BASE -->` marker in `README.md`.

**This file is a router, not a manual.** Read the linked topic doc when a task
touches its area. Everything under **Hard Constraints** is non-negotiable.

**Apply judgment to feature/bug requests — an issue is input, not a spec.** When
an issue lists several asks, evaluate each on its own merit: ship the clear wins,
and leave out (with a short note on the issue/PR saying why) the parts that
reshape a core figure/flow or aren't clearly worth it. Don't implement everything
an issue lists by default — bias to the smallest change that solves the real
complaint.

## Hard Constraints (never violate)
1. **Money is always currency-tagged.** Format with
   `CurrencyFormatter.formatCurrency(amount, currencyCode)` (or the
   `formatBalance()` / `formatAmount()` entity extensions) — never the
   currency-less overload (it defaults to ₹ and is `@Deprecated(ERROR)`, so it
   won't compile). It returns `••••` while the user hides amounts
   (`AmountPrivacy`); anything that leaves the screen or is stored
   (notifications, AI prompts/chat text, logs, widgets) passes
   `maskIfHidden = false`.
2. **Never sum amounts across currencies.** "₹500 + $10" is not 510 of anything.
   Total a possibly-mixed list with `Iterable.sumByCurrency({ it.currency },
   { it.amount })` (`utils/MoneyTotals.kt`) → `Map<currency, Money>`, and render
   with `CurrencyFormatter.formatByCurrency(...)`. `Money.+` throws on a currency
   mismatch. A single-figure total is only valid after filtering/converting to
   one currency. (Both rules guarded by `CurrencyFormatterTest`.)
3. **Every backup-serialized field must have a Kotlin default value** — Room
   entity columns *and* the wrapper models in `BackupModels.kt`. Dropping a
   default re-introduces the "can't restore old backup" bug (#414);
   `BackupSchemaGuardTest` enforces this. Use `@Contextual` for
   `BigDecimal`/`LocalDate`/`LocalDateTime`, `@Serializable` for enums. See
   `docs/backup-format.md` or the **backup-maintainer** subagent before touching
   entities or `data/backup/`.
4. **Never put PII in code, comments, tests, or anywhere.**
5. **Never hand-edit `versionCode` / `versionName`; keep changelogs current.**
   `scripts/release.sh` owns `versionCode` / `versionName` (see Releasing).
   Whenever you ship significant user-visible changes, update
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` and
   `default.txt` concisely (stay under 500 characters for store limits, no em dashes).
6. **Parser tests use the shared `ParserTestUtils` helpers** — see
   `docs/parser-test-standards.md`.
7. **New bank parsers** extend the correct base class (`BaseIndianBankParser` /
   `UAEBankParser` / `BankParser`) and are registered in `BankParserFactory` —
   see `docs/adding-bank-parsers.md`. New email parsers implement `EmailParser`
   (or extend `BaseEmailParser`) in `parser-core/.../email/` and are registered
   in `EmailParserRegistry`.
8. **Migration SQL must run on the oldest SQLite we support.** minSdk 26 ships
   SQLite 3.18; Android 13 ships 3.32. The JVM and our new-Android emulators
   are newer and accept syntax old phones reject: 2.22.0's `HAVING` without
   `GROUP BY` (3.39+) crashed every launch on Android ≤13. Before merging or
   releasing a migration, run the update path on the `Api26_Migration` AVD —
   see `docs/database-migrations.md`.
9. **Always update ALL docs, FAQ, and website for feature or behavior changes.**
   Purely technical refactors or internal code cleanup do not require doc
   updates, but any feature addition, modification, removal, settings change,
   or user-visible behavior change **must** update every affected surface:
   - Markdown docs (`README.md`, `docs/FORK_FEATURES.md`, `docs/AI_DEVELOPER_GUIDE.md`, `PRIVACY.md`, `docs/backup-format.md`, `CLAUDE.md`).
   - In-app FAQ (`FAQScreen.kt` + `app/src/main/res/values/strings_settings.xml`, keeping all 13 `values-*` locales in sync).
   - `pennywise-web` landing page features (`HomeViews.kt`, if significant), help guide (`GuideViews.kt`), and web FAQ (`GuideViews.kt`).
   - **Screenshots:** For any new screen-based or visually distinct feature, **ask the user for the required screenshots** and add appropriate screenshot slots in `pennywise-web/server/src/main/kotlin/ui/GuideViews.kt` (referencing `static/guide/`).
10. **Keep Demo Mode (`DemoDataStore` & repository demo branches) in sync.**
   Whenever you add, modify, or expand any user-facing or demo-able feature
   (transaction types, categories, duplicates, reimbursement/transfer links,
   splits, loans, goals, budgets, groups, tags, cards, recurring templates,
   locations, or profiles), update `DemoDataStore.kt` and all relevant
   repository Demo Mode branches so Demo Mode showcases every capability
   without leaking real DB rows or counting linked duplicates
   (`duplicateOfId != null`) in analytics, totals, or AI chats/tools.
11. **Keep all localized string resources (`values-*`) in sync.**
   Whenever you add, rename, edit, or remove any translatable `<string>` or
   `<plurals>` entry in `app/src/main/res/values/*.xml`, you **must** keep
   all other localized `app/src/main/res/values-*` resource directories
   (`values-ar-rSA`, `values-be-rBY`, `values-cs-rCZ`, `values-de-rDE`,
   `values-es`, `values-fr-rFR`, `values-hi-rIN`, `values-ne-rNP`,
   `values-pt-rBR`, `values-pt-rPT`, `values-ru-rRU`, `values-sw-rKE`,
   `values-th-rTH`) in sync with matching keys, format placeholders
   (`%1$s`, `%1$d`, etc.), and locale-appropriate plural forms.
12. **Never hardcode user-visible strings in Kotlin/Compose UI code.**
   Always define user-facing text, titles, descriptions, dialog copy, and
   `contentDescription` labels in `app/src/main/res/values/strings*.xml` and
   reference them with `stringResource(...)` / `context.getString(...)`.
   Immediately add matching translations across all 13 localized `values-*`
   directories listed in constraint #11.

## Verification — Definition of Done
Run **`./init.sh`** before claiming a change is done — it runs the same
compile/test gate CI applies (CI's App Compile job additionally assembles a
debug APK, so a change that compiles but breaks assembly will still surface
there). Scope it to what you touched:

| Change | Command |
|---|---|
| Parser (`parser-core`) | `./init.sh parser` |
| App (Kotlin) | `./init.sh app` |
| Everything | `./init.sh` (default) |
| Runtime / UI | plus an on-device check (use the **emulator-verify** skill) |
| DB migration | plus the old-Android update check in `docs/database-migrations.md` |

`init.sh` sets `JAVA_HOME` to a JDK 21 (it tries `JAVA_HOME`, macOS `java_home`,
Android Studio's JBR, then SDKMAN). Run the raw `./gradlew` tasks it wraps only
if you need finer control. `./gradlew build` and `lint` are heavier and **not**
part of the gate — don't use them to verify.

## Architecture at a glance
- **Stack:** Kotlin · Jetpack Compose + Material 3 · MVVM + Clean Architecture ·
  StateFlow (unidirectional data flow) · Hilt DI · Room · WorkManager (background
  SMS scanning) · Google AI Edge LiteRT-LM (`Qwen2.5-1.5B-Instruct`,
  `Qwen3-0.6B`, `Gemma 3 1B-IT`) for on-device AI.
- **Modules:** `app` (Android) · `parser-core` (pure-Kotlin bank SMS parsers, no
  Android deps) · `shared` (KMP) · `pennywise-web`.
- **UI:** Material You dynamic color (Android 12+), full light/dark with semantic
  color roles, 8dp grid, Material 3 type scale. All screens use
  `PennyWiseScaffold` for consistent system-bar / TopAppBar handling. Always
  check both light and dark themes.
- **Versioning:** SemVer (MAJOR breaking / MINOR features / PATCH fixes). The
  live version is in `app/build.gradle.kts`.

## Topic Docs — read when the task touches the area
| Area | Doc | Read when |
|---|---|---|
| Architecture / layers | `docs/architecture.md` | Changing layer responsibilities, DI, data flow |
| Fork deltas & invariants | `docs/AI_DEVELOPER_GUIDE.md` | Any task touching fork features (Privacy Lock, Demo, Linking, Backup/Beancount, Tracking-Only, Automation, Freeze Periods, Schema v76) |
| Upstream sync playbook | `docs/UPSTREAM_SYNC_GUIDE.md` | Pulling, cherry-picking, or inspecting upstream changes (`scripts/upstream_sync.py`) |
| Design system | `docs/design.md` | Any UI work — colors, typography, components |
| State management | `docs/state-management.md` | ViewModels, StateFlow, UI state |
| Backup & Restore | `docs/backup-format.md` | Touching backed-up entities or `data/backup/` |
| Adding a bank parser | `docs/adding-bank-parsers.md` | New/changed parser in `parser-core` |
| Parser tests | `docs/parser-test-standards.md` | Writing parser tests |
| DB migrations | `docs/database-migrations.md` | Room schema changes |
| Supported banks | `docs/BANK_SUPPORT.md`, `docs/supported-banks.json` | Which banks/patterns are covered (185 banks, 27 countries) |
| AI access (MCP relay, dashboard) | `docs/ai-access.md`, `relay/README.md`, `docs/adr/0002-*` | Touching `aiaccess/`, the relay or the dashboard |
| Email sync & self-hosted Email Bridge | `docs/email-transaction-sync-spec.md`, `docs/email-bridge-setup.md`, `docs/email-ntfy-setup.md`, `email-bridge/README.md` | Touching `email/`, `email-bridge/`, or Email Sync settings |
| Roadmap / requirements | `docs/planned-features.md`, `docs/prd-unified-currency.md` | Feature scope / intent |

**Subagents:** `backup-maintainer` (backup-serialized changes) ·
`parser-author` (write/fix a parser end-to-end) · `parser-triage` (assess a
fresh `[BANK]` issue).

## Releasing
For a routine release: merge the PRs, then — from an up-to-date `main` with a
clean tree — run `./scripts/release.sh patch|minor|major --yes` (preview first
with `--dry-run`). It commits/tags the current branch and pushes `main`, so the
branch state matters.
`scripts/release.sh` is the single source of truth — it bumps the version,
generates changelogs + release notes, builds the APKs (standard flavor signed;
the F-Droid APK stays unsigned for IzzyOnDroid), tags, pushes, and cuts the
GitHub release. Full flag reference in `docs/RELEASE.md`.
`--web` needs Docker (OrbStack) running and `bun install` done in
`pennywise-web/` — a fresh worktree has no `node_modules`.
