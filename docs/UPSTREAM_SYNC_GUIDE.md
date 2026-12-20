# PennyWise / Autocent Fork — Upstream Sync Playbook

> **Status:** `ACTIVE` — Evergreen guide for syncing updates from upstream (`sarim2000/pennywiseai-tracker`) into this fork on Windows without breaking fork features, database migrations, or privacy/UI invariants.
>
> **How AI agents must use this document:** Read this alongside [CLAUDE.md](../CLAUDE.md) and [AI_DEVELOPER_GUIDE.md](AI_DEVELOPER_GUIDE.md), and use `scripts/upstream_sync.py` for deterministic git, backup, inspection, and verification steps. Use AI only for triage, semantic conflict resolution, feature adaptation, and discussion.

### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---

## 0. Mandatory AI Collaboration & Questionnaire Protocol (READ FIRST!)

Whenever a user asks an AI agent to check, plan, or perform an upstream sync, **the AI MUST stay in discussion mode before making filesystem or git branch changes**:

1. **Inspect read-only first:**
   - Fetch the upstream remote (`git fetch <upstream_remote>`) and run `python scripts/upstream_sync.py status` (plus `python scripts/upstream_sync.py inspect <sha>` as needed) to see the delta between `scripts/upstream_sync_state.json`'s `base_commit` and upstream `main`.
2. **Never run a plain `git pull` blindly** on un-anchored branches (see §1).
3. **Present a structured Triage Report:**
   - **A. `parser-core` delta:** List new parsers/fixes and flag any overlap with fork-owned parser files (`InvestmentDetector.kt`, `email/*`, `BankParser.kt`, fork-only bank parsers) or doc-sync tests.
   - **B. Database schema check:** Check whether upstream bumped `SCHEMA_VERSION` or added migrations. New upstream schema changes must be ported as sequential `v(fork_current + 1)` migrations on top of the fork's schema—never copy upstream schema JSONs or conflicting migration numbers directly.
   - **C. Feature-by-Feature Triage:** Categorize every new upstream commit/PR into:
     1. *Safe Bug Fixes* (recommend porting)
     2. *Overlaps with Fork-Replaced Features* (recommend skipping, while preserving backup import translation where relevant)
     3. *New Upstream Features* (list fork guards needed)
     4. *UI / Refactorings* (flag anything touching fork-protected screens or compact layout conventions)
   - **D. Fork Invariant Check:** Verify impact on the standing invariants in §3.
4. **Proactively ask numbered Decision Questions** (highlighting ambiguities, UX trade-offs, schema changes, or fork-vs-upstream behavior choices) and wait for the user's answers before executing.
5. **Keep docs, upstream base version & state current:** Update relevant markdown docs (`AGENTS.md` rule) and all 14 `values*` string directories when behavior changes, and run `python scripts/upstream_sync.py advance-base <sha>` only after verification passes — it automatically updates `base_commit`, `upstream_version`, and `upstream_version_code` in `scripts/upstream_sync_state.json` (fed into `AboutScreen` via `BuildConfig`) and syncs the `<!-- UPSTREAM_BASE -->` marker in `README.md`.

### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---

## 1. Git Remotes, Authorship & Safety Rules

1. **Remotes:** Keep upstream (`https://github.com/sarim2000/pennywiseai-tracker.git`) configured cleanly (as `origin` before forking, or `upstream` once `origin` points to `autocent`). Ensure `scripts/upstream_sync_state.json` matches the active upstream remote name.
2. **Always snapshot before syncing:**
   - Run `python scripts/upstream_sync.py snapshot` before making changes. It creates a unique `backup/pre-sync-YYYYMMDD-HHMMSS` branch + `pre-sync-YYYYMMDD-HHMMSS` tag and switches to a clean `sync/upstream-YYYYMMDD-HHMMSS` working branch, leaving pre-existing untracked helper scripts untouched.
3. **Preserve upstream history & authorship:**
   - Use anchored `git merge --no-commit <upstream_remote>/main` (when pulling a range cleanly) or `git cherry-pick -x <sha>` / `--author` + `Cherry-picked-from: <sha>` when adapting commits onto fork code, so `git log` and `git blame` retain original upstream attribution.
4. **Anchor awareness:** Fork `main` diverged from upstream at `140f3ca15` (`#1138`, tree-identical to upstream `55edab802`), later bridged via merge commits from upstream `6986d0a5b`. Measure deltas from `scripts/upstream_sync_state.json` (`base_commit`), not arbitrary branch tips.
5. **Slow-Laptop Verification Policy:** Do not run full Gradle builds after every tiny step. Batch edits cleanly and run compilation/tests only at major checkpoints and at the final verification gate.

### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---

## 2. Deterministic Python Tool (`scripts/upstream_sync.py`)

Committed in repo using only Python 3 stdlib + `git` + `gradlew.bat` (Windows-native):

| Subcommand | Purpose |
|### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---|### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---|
| `snapshot` | Creates unique `backup/pre-sync-*` branch + tag and switches to `sync/upstream-*` with an exact rollback command. |
| `status` | Read-only delta check between `scripts/upstream_sync_state.json` (`base_commit`) and upstream `main`; categorizes commits and alerts on schema bumps. |
| `sync-parser-core` | 3-way merges `parser-core/` from `base_commit` → upstream `main`, preserving fork-owned files and the `BankParser.kt` merge rule (`LOAN_REPAYMENT`/`AUTO_PAY_RAIL` + fork investment keywords), then runs `:parser-core:test`. |
| `inspect <sha>` | Read-only patch inspection flagging semantic overlaps and schema changes. |
| `verify [parser\|app\|all]` | Locates JDK 21 on Windows and runs `:parser-core:test` and/or app compile + unit tests (`StringPlaceholderParityTest`, etc.). |
| `advance-base <sha>` | Updates `scripts/upstream_sync_state.json` after a completed and verified sync cycle. |

*(Note: `reorg` was a one-time mechanical fold of `ui/screens/*` into `presentation/*` and `PennyWiseMigrations.kt` extraction, already completed in the fork.)*

### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---

## 3. Standing Architectural & Feature Boundaries

### A. `parser-core`
- **Pull:** New bank parsers, regex improvements, and parser bug fixes.
- **Preserve always:** `InvestmentDetector.kt`, `parser-core/.../email/*` + tests, fork-only parsers (such as `KTCCreditCardParser.kt`, `SouthIndianBankParser.kt`), nullability fixes in `HDFCBankParser.kt`/`SBIBankParser.kt`, and the `BankParser.kt` combination of upstream `LOAN_REPAYMENT`/`AUTO_PAY_RAIL` guards with fork's extra investment keywords (`"indian clearing corp"`, `"indmoney"`, `"ind money"`, `"prudent corporate advisory"`).
- **Doc tests:** Update `docs/supported-banks.json`, `README.md` supported-banks block, and `pennywise-web/server/src/main/resources/bank-samples.json` whenever `SupportedBanksDocTest` or `BankSamplesDocTest` requires it.

### B. Database Schema & Backup Compatibility
- **Sequential fork migrations only:** Never copy upstream Room schema JSONs (`69.json..`) or upstream `AutoMigration` / `MIGRATION_*` numbers directly. Consolidate desired upstream schema additions into the next `PennyWiseMigrations.kt` migration (`v77` → `v78`, etc.) and update `app/schemas/...`.
- **SQLite 3.18 / API 26 compatibility:** Keep all SQL compatible with Android 8.0 SQLite 3.18 (no `HAVING` without `GROUP BY`, no `RETURNING`).
- **Backup invariants:** Preserve `BackupSchemaGuardTest` (default values on all new fields in `BackupModels.kt`), `.autocent` export filenames/extension + `.pennywisebackup` import compatibility (v1/v2 JSON, AES-256-GCM, upstream `PWENC` decryption, `refund_links` → `TransactionLinkEntity` translation in `BackupImporter.kt`, and `"pennywise-duplicate-transaction"` / `"pennywise-excluded-transaction"` Beancount import support), and keep-last-3 auto folder backup rotation in `FolderBackupWriter.kt`.

### C. Fork-Owned Features (Do Not Replace With Upstream Equivalents)
| Upstream Area | Fork Equivalent to Keep |
|### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---|### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---|
| **Refunds & Reimbursements UI/DB** | Keep `TransactionLinkEntity` (`transaction_links`); translate upstream `refund_links` only on backup import. |
| **Insights / Net Worth** | Keep fork **Analytics** screen (`AnalyticsScreen`). |
| **Emergency Runway / Plan Challenges / Conscience / Weekly Guess** | Keep fork **Financial Brain** (`FinancialBrainRepository`, etc.). |
| **Hide/Reveal Amounts** | Keep **Lock Sensitive Data** (`AmountPrivacy`), Custom PIN (`CustomPinSecurityManager`), and Shake Lock. |
| **Tasker `ADD_TRANSACTION` Intent** | Keep `AutomationBroadcastReceiver` (CREATE/EDIT/DELETE + secret key) and `AutomationGuideScreen`. |
| **Cloudflare MCP Relay (`wrangler.jsonc`, `phone.ts`)** | Keep self-hosted Node/SQLite `relay/` and Android's `Review & Approve Proposals` (default) vs `Direct Auto-Apply` write modes (`AiTools`, `AiWriteAccess`, `AiProposalStore`, `reviewed.ts`). |

### D. UI Conventions & Core Invariants (Verify on Every Port)
- **Compact UI:** Preserve the compact fork layout across untouched screens; do not overwrite main `SettingsScreen` (Bento hub), `TransactionDetailScreen`, `TransactionEntryScreen`, or `AnalyticsScreen` with upstream restyles unless explicitly requested for a specific feature/button.
- **Theme & Localization:** Always check `isDarkTheme()` (`LocalDarkTheme`), never `isSystemInDarkTheme()`. Keep all **14** `values*` resource sets (`values` + 13 `values-*` locales) updated and passing `StringPlaceholderParityTest`.
- **SMS Tracking Guard:** Gate background/foreground SMS scanning helpers with `userPreferencesRepository.isSmsTrackingEnabled` alongside OS permissions (`READ_SMS`), because fork users can toggle SMS Tracking and Email Tracking independently.
- **Mandatory Data Invariants:**
  - `FreezePeriods` & `transactions.isFrozen` immutability across syncs, rules, edits, AI writes, and deletes.
  - `duplicateOfId != null` linked-duplicate exclusion from totals, analytics, exports, budgets, widgets, and AI tools, with SMS taking priority over Email.
  - `TrackingOnlyAccountsStore` (`excludedFromAnalytics`) and `IgnoredAccountsStore` isolation.
  - `NEEDS` / `WANTS` mutual exclusivity and `CategoryEntity.defaultTag` sync.
  - `DemoDataStore` & `DemoModeManager` read/write isolation.
  - No double-subtraction between `FinancialBrainRepository` / `SafeToSpend` (`SubscriptionEntity` bills) and card statement bills.

### E. Android-Only Fork — iOS Exclusion Rules (DO NOT PULL iOS CODE)
- **This is an Android-only fork:** `iosApp/`, `include(":iosApp")`, and Kotlin Multiplatform iOS targets (`iosX64` / `iosArm64` / `iosSimulatorArm64` + `iosMain` / `iosTest` / `IosCompatibilityTest` in `parser-core` and `shared`) have been completely removed.
- **Never pull iOS code from upstream:** Any upstream changes under `iosApp/`, `parser-core/src/iosMain/`, `parser-core/src/iosTest/`, `shared/src/iosMain/`, or iOS parity tests must be ignored/excluded.
  - `scripts/upstream_sync.py status` / `inspect` flag them as `iosApp (ignored)` and `sync-parser-core` automatically skips them.
  - After running `git merge --no-commit upstream/main`, run `python scripts/upstream_sync.py prune-ios` to strip any newly merged iOS files or `include(":iosApp")` lines before committing.


### F. Rebranding & History-Preserving Fork Rules (Autocent)
- **Never rename files, classes, or packages** (`com.pennywiseai.tracker`, `PennyWiseApplication`, `PennyWiseDatabase`, `PennyWiseBackup`, `ProViews.kt`, etc.) — keeping paths and symbols intact ensures 3-way merges from upstream work cleanly and `git log`/`git blame` never hit rename thresholds (`<50%` file diff rule).
- **Centralized brand constants:** User-facing brand strings live in `Constants.Brand` / `Constants.Links` (`app/`), `BrandConfig.kt` (`pennywise-web/`), `relay/src/brand.ts`, and `relay/dashboard/src/lib/brand.ts`.
- **Android UI vs Backup Exception:** Never show `"PennyWise"` in Android UI except in backup-import copy where `.pennywisebackup` import compatibility is explained. Keep `autocent://` + `pennywise://` deep links and `X-Autocent-*` + `X-PennyWise-*` relay protocol headers dual-accepted.
- **Web & Relay Requirements:** Keep Guide as `/` (nav order: Guide → Parser → Supported banks), keep `/pro` and Discord links removed (`ProViews.kt` remains in-tree unrouted to avoid delete/modify merge conflicts), and keep the PennyWise attribution footer (`https://pennywise.zynth.dev`) on every web page in `pennywise-web/` and `relay/`.
- **Post-sync audit:** Always run `python scripts/upstream_sync.py check-rebrand` after syncing upstream changes.

---

## 4. Standard Recurring Sync Workflow

1. **Check & Discuss:** Run read-only `status` + `inspect`; agree on scope and fork guards via Decision Questions.
2. **Snapshot:** Run `python scripts/upstream_sync.py snapshot` before touching branches/files.
3. **Merge / Port:** Pull `parser-core` (`sync-parser-core`), merge/cherry-pick approved fixes/features preserving attribution, adapt UI/migrations/fork guards, and keep all 14 locales + docs in sync.
4. **Verify:** Run `:parser-core:test`, targeted app unit tests (including `StringPlaceholderParityTest`, `BackupSchemaGuardTest`), and `python scripts/upstream_sync.py check-rebrand`.
5. **Finalize:** Run `python scripts/upstream_sync.py advance-base <upstream_sha>`, fast-forward local `main`, and push cleanly.
