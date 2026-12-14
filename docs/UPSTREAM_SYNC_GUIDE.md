# PennyWise Fork — Upstream Sync & Cherry-Pick Playbook

> **Status:** `ACTIVE` — Authoritative guide for syncing changes from upstream (`sarim2000/pennywiseai-tracker`) into this fork on Windows without breaking fork features, database migrations, or custom UI/privacy invariants.
>
> **How AI agents must use this document:** Read this alongside [CLAUDE.md](../CLAUDE.md) and [AI_DEVELOPER_GUIDE.md](AI_DEVELOPER_GUIDE.md), and run the deterministic Windows Python tool `scripts/upstream_sync.py` for all mechanical git, backup, and verification steps. Use AI **only** for semantic conflict resolution, feature porting, and discussion.

---

## 0. Mandatory AI Collaboration & Questionnaire Protocol (READ FIRST!)

Whenever a user asks an AI agent to check, plan, or perform an upstream sync, **the AI MUST follow this protocol before making any filesystem or git branch changes**:

1. **Stay in Discussion Mode first:** Do **NOT** run `snapshot`, `reorg`, `sync-parser-core`, or edit any code until the user explicitly approves the plan.
2. **Run deterministic read-only inspection first:**
   - Run `python scripts/upstream_sync.py status` (and `python scripts/upstream_sync.py inspect <sha>` for relevant commits) to gather the exact commit delta between the recorded base in `scripts/upstream_sync_state.json` and `origin/main`.
3. **Never run a plain `git pull` or `git merge origin/main`** (see §1).
4. **Always present a structured Triage Report and proactively ask the user questions** (do **NOT** wait for the user to ask "please ask me questions if any"):
   - **A. `parser-core` delta:** List new parsers/fixes and any conflicts with `InvestmentDetector.kt`, `email/*`, `BankParser.kt`, `HDFCBankParser.kt`, `SBIBankParser.kt`, `KTCCreditCardParser.kt`, `SouthIndianBankParser.kt`, or `build.gradle.kts` / doc-sync tests.
   - **B. Database schema check:** Report whether upstream incremented `SCHEMA_VERSION`. Explain how any wanted schema changes must be ported as `v(current+1)` migrations on top of the fork's schema (never pulling upstream migration numbers directly) and ask which schema-touching features to include.
   - **C. Feature-by-Feature Triage:** Group every new upstream commit/PR into:
     1. *Safe Bug Fixes* (recommend porting)
     2. *Overlaps with Fork Features* (recommend skipping—e.g. `RefundLink`/`ReimbursementStatus` vs `TransactionLinkEntity`, `Insights` vs `Analytics`, `BackupCrypto` vs `BackupEncryption`, `Emergency Runway`/`Challenges` vs `Financial Brain`, `Tasker ADD_TRANSACTION` vs `AutomationBroadcastReceiver`, Cloudflare `relay/` vs Node/SQLite `relay/`)
     3. *New Upstream Features* (list side effects & fork guards needed)
     4. *UI / Refactorings* (flag any changes touching excluded screens—main `SettingsScreen`, `TransactionDetailScreen`, `TransactionEntryScreen`, `AnalyticsScreen`—or internal screen splits)
   - **D. Fork Invariant & Compatibility Check:** Explicitly check and ask about any impact on:
     - `TransactionLinkEntity` & `.pennywisebackup` (`refund_links` / `PWENC`) compatibility
     - `FreezePeriods` & `isFrozen` immutability
     - `duplicateOfId != null` linked-duplicate exclusion
     - `Tracking-Only` accounts & `Ignored` accounts
     - `NEEDS` / `WANTS` exclusivity & `TagsReview`
     - `AmountPrivacy` / `Lock Sensitive Data` / Custom PIN / Shake Lock
     - `DemoDataStore` & `DemoModeManager` isolation
     - Self-hosted Node/SQLite `relay/` + `AiTools` + Android `reviewed.ts` proposal approval
     - `FinancialBrainRepository` vs `SafeToSpend` (no double-subtraction of bills)
     - All 13 localized `values-*` string directories
   - **E. Explicit Decision Questions:** Always end the analysis with numbered, concrete **Decision Questions** (highlighting ambiguities, UX choices, risk trade-offs, and naming/schema conflicts) and wait for the user's answers before executing.
5. **Re-update this playbook** in the same sync PR/branch whenever new fork decisions, `v77+` migrations, or script commands are introduced, and advance `scripts/upstream_sync_state.json` only after `verify all` passes.

---

## 1. Repository & Git Topology

| Ref / Commit | Meaning | Notes |
|---|---|---|
| `main` (fork baseline) | `1df2ca346` (`feels ready before app rename`) | Fork golden baseline (729 files changed on top of `140f3ca15`). |
| `140f3ca15` | Parent of `1df2ca346` (`#1138`, 2026-11-07) | **Tree-identical** to upstream `55edab802` (`git diff --stat 140f3ca15 55edab802` is empty). |
| `55edab802` | Upstream equivalent of `140f3ca15` (`#1138`) | Historical anchor (`git merge -s ours 55edab802`) bridging the pre-divergence tree. |
| `7abbafe2d` | Real merge commit of `origin/main` (`6986d0a5b`) | Merged upstream `55edab802..6986d0a5b` into the sync branch; `git merge-base HEAD origin/main` is now `6986d0a5b`. |
| `origin/main` | `6986d0a5b` (`https://github.com/sarim2000/pennywiseai-tracker.git`) | Upstream `main`. |

### Hard Git Rules (Never Violate)
1. **Do NOT run `git pull` on un-anchored `main` (`1df2ca346`),** because its `merge-base` is `11d9dfbd4` (Sept 2025). On the sync branch (`sync/upstream-*`), `6986d0a5b` is already merged and anchored, so **future** `git fetch origin` + `git merge --no-commit origin/main` will work cleanly from `6986d0a5b` onward!
2. **Preserve upstream authorship & history:**
   - Use real `git merge` commits for `origin/main` so `git blame` and `git log` attribute untouched upstream files to their original authors.
   - When cherry-picking or adapting individual upstream fixes/features (Phase 5+), use `git cherry-pick -x <sha>` when clean, or `--author` + `Co-authored-by:` / `Cherry-picked-from: <sha>` when adapted to fork code.
3. **Always create a unique timestamped safety branch before any sync activity:**
   - Run `python scripts/upstream_sync.py snapshot` (never reuse a static branch name).
   - Creates `backup/pre-sync-YYYYMMDD-HHMMSS` (branch) + `pre-sync-YYYYMMDD-HHMMSS` (tag) at current `HEAD`, creates working branch `sync/upstream-YYYYMMDD-HHMMSS`, and prints the exact 1-command rollback (`git switch main && git reset --hard backup/pre-sync-...`).
   - Leaves existing untracked working-tree files (`scripts/migrate_axio_to_pennywise.py`, `scripts/test_migrate_axio_to_pennywise.py`) completely untouched.
3. **Measure upstream deltas from the recorded logical base (`scripts/upstream_sync_state.json`), not `HEAD`:**
   - Diff upstream changes: `git diff <base> origin/main -- <path>`
   - List upstream commits: `git log --oneline <base>..origin/main -- <path>`
   - 3-way merge deterministic files using `<base>` (`git merge-file`).
4. **Slow-Laptop Verification Policy:** Do **not** run full Gradle compilation/tests after every small phase. Batch edits and run `verify` only after substantial multi-file code changes (when catching compile/type drift early saves rework) and at the final verification gate.
5. **Update `scripts/upstream_sync_state.json`** only after a sync cycle passes full verification and merges cleanly.

---

## 2. Windows Deterministic Python Tool (`scripts/upstream_sync.py`)

> **Committed in repo** (`scripts/upstream_sync.py` + `scripts/upstream_sync_state.json`). Uses Python 3 standard library + `git` + `gradlew.bat` (Windows-native, no bash `.sh` dependency).

### Subcommands (Deterministic Only — No AI Guessing)
| Subcommand | What It Does Deterministically | Safety Guarantee |
|---|---|---|
| `snapshot` | Checks git status (leaving untracked files untouched), creates unique `backup/pre-sync-YYYYMMDD-HHMMSS` branch + tag, switches to `sync/upstream-YYYYMMDD-HHMMSS`, prints exact rollback command. | Read-only to `main` history; reversible in 1 command. |
| `status` | Checks `origin/main` vs recorded base in `scripts/upstream_sync_state.json`; categorizes commits (`parser-core`, `database`, `aiaccess`, `backup`, `presentation`, `bugfix`, `other`); alerts if upstream `SCHEMA_VERSION` changed. | 100% read-only. |
| `reorg` | One-time mechanical fold of `ui/screens/<feature>/*` and the 4 feature ViewModels (`AppLock`, `Permission`, `Rules`, `BackgroundAccess`) into `presentation/<feature>/`, plus extracting `PennyWiseMigrations.kt` out of `PennyWiseDatabase.kt`. | Idempotent; uses `git mv` + deterministic package/import rewrites; no behavior changes. |
| `sync-parser-core` | 3-way merges `parser-core/` from `<base>` → `origin/main`; preserves `InvestmentDetector.kt`, `email/*`, `KTCCreditCardParser.kt`, `SouthIndianBankParser.kt`, `HDFCBankParser`/`SBIBankParser` nullability lines; applies the `BankParser.kt` rule (keep upstream `LOAN_REPAYMENT`/`AUTO_PAY_RAIL` + fork's 4 investment keywords); handles `build.gradle.kts` & supported-banks sync; runs `verify parser`. | Refuses to overwrite unhandled conflicts; stops and lists conflict files. |
| `inspect <sha>` | Inspects an upstream commit/PR: maps upstream `presentation/` paths, flags semantic/forbidden areas (`RefundLink`, `ReimbursementStatus`, `Insights`, `Wrangler`, `SettingsScreen`, `SCHEMA_VERSION`), and prints a structured patch summary. | 100% read-only. |
| `verify [parser\|app\|all]` | Windows equivalent of `init.sh`: locates JDK 21 (`JAVA_HOME` / `C:\Program Files\Java\jdk-21` / Android Studio JBR / standard Windows JDK installs) and runs `gradlew.bat :parser-core:test` and/or `:app:compileStandardDebugKotlin :app:testStandardDebugUnitTest`. | Non-destructive test run. |
| `advance-base <sha>` | Updates `scripts/upstream_sync_state.json` after a completed sync cycle. | Explicit confirmation only. |

---

## 3. `parser-core` Sync Strategy — **DECIDED: PULL**

`parser-core` is pure Kotlin with minimal fork divergence (`14` files in `1df2ca346`), syncing cleanly from `55edab802..origin/main` (`41` commits, `165` files).

### Fork-Owned Files in `parser-core` (Preserve Always)
- `parser-core/src/main/kotlin/com/pennywiseai/parser/core/InvestmentDetector.kt`
- `parser-core/src/main/kotlin/com/pennywiseai/parser/core/email/*` + tests (`EmailMessage.kt`, `EmailParser.kt`, `EmailParserFactory.kt`, `EmailParserRegistry.kt`, `EmailTextExtractor.kt`, `HdfcEmailParser.kt`, `EmailTextExtractorTest.kt`, `HdfcEmailParserTest.kt`)
- `KTCCreditCardParser.kt` & `SouthIndianBankParser.kt`
- `HDFCBankParser.kt` (lines 643, 714) & `SBIBankParser.kt` (line 684) `amount` nullability cleanup in `EMandateInfo` / `UPIMandateInfo`

### Known `BankParser.kt` Resolution (Automated in `sync-parser-core`)
- Keep upstream’s `LOAN_REPAYMENT` short-circuit (`if (LOAN_REPAYMENT.containsMatchIn(lowerMessage)) return false`) and `AUTO_PAY_RAIL.containsMatchIn(lowerMessage) && !LOAN_PAYEE.containsMatchIn(lowerMessage)` **and** keep the fork's 4 keywords (`"indian clearing corp"`, `"indmoney"`, `"ind money"`, `"prudent corporate advisory"`) in `investmentKeywords`.

### Build & Doc-Sync Checklist
1. `parser-core/build.gradle.kts`: Keep fork's dependency declarations (or add `dependency-analysis`, `kotlinx-datetime`, `junit-jupiter` to `gradle/libs.versions.toml`).
2. `SupportedBanksDocTest.kt` & `BankSamplesDocTest.kt`: Regenerate/update `docs/supported-banks.json`, `README.md` supported-banks markers, and `pennywise-web/server/src/main/resources/bank-samples.json` (`UPDATE_SUPPORTED_BANKS=true`).
3. Verify with `python scripts/upstream_sync.py verify parser`.

---

## 4. Database Schema & Room Migrations (`v76` Collision Rule) — **DECIDED: PORT AS `v77+`**

Both the fork and upstream independently bumped `PennyWiseDatabase.SCHEMA_VERSION` from **68 to 76** with incompatible histories.

### Mandatory Porting Rules
1. **NEVER pull upstream `69.json..76.json` or `MIGRATION_68_69..75_76` / `AutoMigration(72..75)`.**
2. **Consolidate all selected upstream schema additions into `MIGRATION_76_77`** on top of the fork's `v76` schema:
   - `account_balances` card bill columns (`#1333`: `card_due_day`, `card_bill_amount`, etc.)
   - `budgets.rollover_enabled` (`#1336`)
   - `subscriptions.total_payments` (`#1366`)
   - `transaction_groups.trip_start` / `trip_end` + `trip_exclusions` (`#1512`)
   - `transactions.date_time` index (from upstream v74->v75)
3. **SQLite 3.18 / API 26 compatibility:** No `HAVING` without `GROUP BY`, no `RETURNING`, test upgrade path on `Api26_Migration` AVD.
4. **Backup guard:** Every new column/entity/preference added to `BackupModels.kt` (including new Appearance toggles) must have a Kotlin default value (`BackupSchemaGuardTest`).

---

## 5. Package Reorganization — **DECIDED: MECHANICAL REORG IN FORK CODE FIRST**

- **Do:** Run `python scripts/upstream_sync.py reorg` to mechanically move `ui/screens/<feature>/*` + the 4 feature ViewModels (`AppLockViewModel`, `PermissionViewModel`, `RulesViewModel`, `BackgroundAccessViewModel`) into `presentation/<feature>/` and extract `PennyWiseMigrations.kt` from `PennyWiseDatabase.kt`. Zero behavior changes; future upstream paths under `presentation/` match 1:1.
- **Do NOT:** Pull upstream's internal screen file splits (`HomeScreen`, `TransactionDetailScreen`, `SettingsPages`, etc.) onto customized fork screens.

---

## 6. Fork vs. Upstream Decision Matrix

| Area / Upstream PRs | Decision | Rationale & Notes |
|---|---|---|
| **`parser-core` updates & 13 new parsers** | **PULL** | Automated via `sync-parser-core` + `BankParser.kt` merge rule. |
| **Package reorg (`ui/screens` -> `presentation`) & `PennyWiseMigrations.kt`** | **DO IN FORK** | Automated via `reorg`; zero behavior change, permanent path alignment. |
| **Refunds & Reimbursements UI/DB** (`#1455`, `#1745`, `#1789`, `#1792`) | **SKIP feature; TRANSLATE backups** | Fork `transaction_links` (`expense_amount` + `income_amount`) supports cross-currency; `BackupImporter.kt` imports upstream `refund_links` cleanly (§7). |
| **Keep-last-3 auto folder backups** (`#1788`) | **PORT** | ~69-line rotation in `FolderBackupWriter.kt` + `ScheduledFolderBackupConstants.kt`. |
| **Encrypted folder backups / CSV export** (`#1494`, `#1495`, `#1474`) | **SKIP feature; SUPPORT `PWENC` decrypt** | Fork already has Backup v2.0 (AES-256-GCM), Cron profiles, Drive PKCE, Beancount, and 19-col CSV. Add `PWENC` decryption in `BackupImporter` (§7). |
| **Emergency Runway / Plan Challenges / Conscience / Weekly Guess** (`#1331`, `#1403`, `#1432`, `#1453`, `#1402`) | **SKIP** | Fork's **Financial Brain** already outperforms these. |
| **Insights Page & Net Worth** (`#1330`, `#1335`, `#1733`) | **SKIP** | Keep fork's **Analytics** screen; do not add upstream Insights. |
| **Tasker `ADD_TRANSACTION` intent** (`#1490`) | **SKIP** | Fork's `AutomationBroadcastReceiver` (CREATE/EDIT/DELETE + secret key) already supersedes it. |
| **Hide/Reveal Amounts** (`#1416`, `#1491`) | **SKIP** | Fork already has `Lock Sensitive Data`, Custom PIN, Shake Lock, and 15s auto-relock. |
| **MCP `AiTools` + Self-Hosted `relay/` + Android Staged Proposal Approval (`reviewed.ts`)** (`#1048`, `#1476`, `#1479`, `#1482`, `#1483`, `#1527`, `#1655`) | **PORT & ADAPT** | Keep Node/SQLite `relay/` (never Cloudflare); port read + write tools + `reviewed.ts` to Node/SQLite + build Android proposal-approval UI with mode selector (`Review & Approve Proposals` default vs `Direct Auto-Apply`) (§9). |
| **UI: Dual-Design Toggle & Restyling Untouched Screens** (`#1370`) | **SKIP** | Keep compact design everywhere; **never** change main Settings, Transaction Details, or Analytics; skip pure restyles without new features/buttons. |
| **UI: `AmountKeyboardBar.kt` + Lightweight Theme/Density/Font/Motion Toggles** | **PORT** | Port `AmountKeyboardBar.kt` (+ `AmountExpression` / `AmountInput`) + `AppearanceScreen` toggles for UI Density, Font (`Google Sans Flex`), and Motion polish (`Odometer` / `Circular Theme Reveal`) (§8). |
| **High-value Bug Fixes** | **PORT** | Balance/transfer/card/dedup/DB/AI/input fixes (§10). |
| **Optional New Features** (`#1103`, `#1650`, `#1698`, `#1336`, `#1366`, `#1104`, `#1333`, `#1449`, `#1328`, `#1144`, `#1512`, widgets, `#1337`) | **PORT WITH GUARDS** | Port with `MIGRATION_76_77` and double-subtraction / privacy / freeze-period guards (§11). |

---

## 7. `.pennywisebackup` Cross-Compatibility (Upstream → Fork)

- Keep `transaction_links` (`TransactionLinkEntity`) internally and in fork exports (preserves cross-currency `expense_amount`/`income_amount` + `reimbursementEarnings` + existing `v76` DB and `.pennywisebackup` v2.0 files).
- In `BackupModels.kt` / `BackupImporter.kt`:
  1. Ensure `backupJson` has `ignoreUnknownKeys = true` so upstream-only JSON keys never fail import.
  2. Add an optional `@SerialName("refund_links") val refundLinks: List<UpstreamRefundLinkSnapshot> = emptyList()` field and translate each upstream `(purchase_id, refund_id, amount, created_at)` entry via `idMap` into `TransactionLinkEntity(expenseId, incomeId, expenseAmount = amount, incomeAmount = amount, createdAt)`.
  3. Add `PWENC` header sniffing + decryption fallback (`BackupCrypto` spec from `#1494`) in `BackupImporter.readBackupFile` so passphrase-encrypted upstream `.pennywisebackup` files restore cleanly too.

---

## 8. UI Design Scope — Compact Identity + `AmountKeyboardBar` + Lightweight Toggles

- **Single Compact UI Architecture:** Keep the fork's compact design everywhere. Do **not** pull `#1370` screen restyles onto untouched screens, and **never** alter main Settings (Bento hub), Transaction Details (in-place receipt editing), or Analytics.
- **Port `AmountKeyboardBar` (`AmountKeyboardBar.kt` + `AmountExpression.kt` + `AmountInput.kt`):** Wire the inline `+ − × ÷ = ✓` row above the keyboard when an amount field has focus in `TransactionEntryScreen`, `QuickAddSheet`, and `TransactionDetailScreen`.
- **Lightweight `AppearanceScreen` Toggles (Token/CompositionLocal Level — Backed Up in `BackupModels.kt`):**
  1. **UI Density:** `Compact` (default — preserves current fork spacing/padding/radii) vs. `Relaxed` (wider breathing room / rounder corners).
  2. **Font:** Current default vs. `Google Sans Flex`.
  3. **Motion Polish:** `Odometer` rolling numbers toggle + `Circular Theme Reveal` toggle.
- **Theme rule:** Always use `isDarkTheme()` (`LocalDarkTheme`), never `isSystemInDarkTheme()`.

---

## 9. MCP `AiTools`, Self-Hosted `relay/`, and Android Staged Proposals (`reviewed.ts`)

- **Hosting:** Keep self-hosted Docker/Node + SQLite `relay/` (`db.ts`, `hub.ts`, `oauth.ts`, `ssrf.ts`, `ratelimit.ts`) + `FinancialPlan.tsx`. Never pull Cloudflare `wrangler.jsonc` / `worker-configuration.d.ts` / `phone.ts`.
- **Relay `reviewed.ts` Port (Option A — Full Node/SQLite + Android Support):**
  - Port `reviewed.ts` (`X-PennyWise-Reviewed-Writes`, `propose_create_category`, `propose_set_merchant_aliases`, `propose_update_transactions`, planning/classification proposals, `get_change_status`, idempotency keys, expiry) into Node/SQLite (`relay/src/db.ts`, `relay/src/hub.ts`, `relay/src/index.ts`, `relay/src/reviewed.ts`).
  - Build the Android proposal-staging client handler + **Review & Approve Proposals** UI sheet/notification in `app/`.
  - **Write Mode Choice in `AiAccessScreen`:**
    1. **Review & Approve Proposals (Default):** AI writes stage proposals for explicit user approval on the phone before touching the database.
    2. **Direct Auto-Apply (`AiWriteAccess`):** Opt-in direct execution without per-proposal confirmation (still gated by explicit toggle + auth warning).
- **Android MCP Tools (`AiTools.kt` + `relay/src/tools.ts`):**
  - Port read additions (`list_categories`, `list_rules`, `aliases` grouping, `exclude_categories`, `exclude_tags`).
  - Port write tools (`AiWriteAccess`, `AiBudgetsGoals`, `create/update/delete_budget`, `create/update/delete_goal`, `categorize_merchants`, `set_merchant_aliases`, `update_transactions`, `create_category`, `create/update/preview/delete_rule`).
  - **Mandatory Fork Invariants on Every Write / Approved Proposal:**
    - Guard against `DemoModeManager.isDemoActive` (refuse or isolate writes).
    - Block mutations on `isFrozen == true` transactions, rows inside enabled `FreezePeriodEntity` windows, and `duplicateOfId != null` rows.
    - Enforce `NEEDS` / `WANTS` exclusivity and `CategoryEntity.defaultTag` when modifying categories or tags.

---

## 10. High-Value Upstream Bug Fixes to Port — **COMPLETED IN PHASE 5**

- **Balances, Cards & Transfers (Ported):** `#1783`, `#1785`, `#1778`, `#1765`, `#1769`, `#1719`, `#1720`, `#1721`, `#1713`, `#1714`, `#1705`, `#1708`, `#1627`, `#1649`, `#1546`, `#1543`, `#1534`, `#1533` (`SmsScanCleanup.kt` excluded as upstream-only; `#1783` `TRANSFER_TO_ACCOUNT` rule tests deferred until/unless that rule field is added).
- **Deduplication & DB Stability:** `#1633`, `#1504`, `#1499`, `#1791`, `#1405` ported; `#1505` (`MoneyAlertWorker`) **N/A** (upstream-only alerts worker removed in fork).
- **Input, Rules & On-Device AI:** `#1755`, `#1759`, `#1108` (adapted; `scripts/chat-eval/` excluded), `#1157` (adapted onto fork multi-model/`AiContextRepository`/Privacy/`DemoModeManager`) ported; `#1715` (`QuickAddSheet`) **skipped** (fork uses `QuickAddActivity`); `#1526` (`AmountInput.kt`) **deferred to Phase 7** alongside `AmountKeyboardBar.kt`.

---

## 11. Optional New Features to Port (With Fork Guards)

| Feature (PR) | DB Migration (`MIGRATION_76_77`)? | Fork Guards Required |
|---|---|---|
| **Teach PennyWise an SMS + auto-add after 3 confirmations** (`#1103`, `#1650`) | No (`TaughtTemplate` in prefs/backup) | Check `FreezePeriods` before auto-inserting; pairs with `MessageTemplate.kt`. |
| **Wallet account type (no 4-digit number)** (`#1698`) | Check vs. fork's `WALLET_ACCOUNT_MARKER` | Pairs with `PayZappWalletParser` & `PhonePeWalletParser`; check `Tracking-Only` & `AccountPickerSheet`. |
| **Bounded budget rollover** (`#1336`) | Yes (`budgets.rollover_enabled`) | Check `BackupModels.kt` defaults & `DemoDataStore`. |
| **Recurring ends after N payments** (`#1366`) | Yes (`subscriptions.total_payments`) | Check `RecurringTransactionEntity` & `MarkSubscriptionPaidUseCase`. |
| **Last working day budget cycle** (`#1104`) | No | Verify `CycleAwareDateRangeTest`. |
| **Card bills in Safe-to-Spend & CC totals** (`#1333`, `#1449`) | Yes (`card_due_day`, `card_bill_amount`, etc.) | **No double-subtraction:** `HomeViewModel.safeToSpend` and `FinancialBrainRepository` reserve `SubscriptionEntity` bills (`SafeToSpend.billsInWindow`), not card statement bills. Keep them disjoint and avoid double-counting if a manual card-bill subscription exists. |
| **SMS import check-up** (`#1328`) & **Learned merchant categories** (`#1144`) | No | Wire into fork's `SettingsPages` (do not touch main Settings Bento hub). |
| **Trips: date-range auto-collection + exclusions** (`#1512`, `#1520`, `#1523`) | Yes (`trip_start`, `trip_end`, `trip_exclusions`) | Respect `Tracking-Only`, `duplicateOfId == null`, and `TransactionLinkEntity` net amounts. |
| **M3 Expressive widgets + Next Bills + Tracking Check-up** (`#1446`, `#1447`, `#1448`, `#1456`) | No | Obey `AmountPrivacy` / `Lock Sensitive Data` and exclude `Tracking-Only` / `duplicateOfId != null`. |
| **PDF receipts & receipt size cap** (`#1337`) | No | Verify compatibility with `BeancountExporter` `.zip` receipt bundling & `TransactionDetailReceipt`. |

---

## 12. Phased Execution Plan

1. **Phase 1 — Safety Lock, Tooling & Docs (Done):** Created safety branch/tag (`backup/pre-sync-YYYYMMDD-HHMMSS`), working branch (`sync/upstream-YYYYMMDD-HHMMSS`), committed `docs/UPSTREAM_SYNC_GUIDE.md`, `scripts/upstream_sync.py`, `scripts/upstream_sync_state.json`, and doc links. Untracked `scripts/migrate_axio_to_pennywise*.py` left untouched.
2. **Phase 2 — Mechanical Reorg (`reorg`, Done):** Folded `ui/screens/*` + 4 ViewModels into `presentation/*` and extracted `PennyWiseMigrations.kt`.
3. **Phase 3 — `parser-core` (`sync-parser-core`, Done):** Updated from `55edab802..6986d0a5b`, merged `BankParser.kt`, synced `supported-banks.json` / `bank-samples.json`, verified `:parser-core:test`.
4. **Phase 4 — Backup Cross-Compatibility & Rotation (Done):** Added `PWENC` + `refund_links` import adapter in `BackupModels.kt` / `BackupImporter.kt` and `#1788` keep-last-3 rotation in `FolderBackupWriter.kt`.
5. **Phase 5 — High-Value Bug Fixes (Done):** Ported Section 10 fixes (`#1505` & `#1715` N/A, `#1108`/`#1157` adapted onto fork chat stack).
6. **Phase 6 — `MIGRATION_76_77` + Optional Features (Done):** Consolidated v76->v77 migration + Section 11 features (Taught templates `#1103`/`#1650`, Wallet type `#1698`, Bounded Rollover `#1336`, Recurring total payments `#1366`, Last working day `#1104`, Card bills in Safe-to-Spend `#1333`/`#1449`, SMS Checkup `#1328`, Learned categories `#1144`, Trips `#1512`/`#1520`/`#1523`, Expressive & Next Bills widgets `#1446`–`#1456`, PDF receipts `#1337`), verified compiled & green.
7. **Phase 7 — MCP Read+Write Tools, `reviewed.ts` + Android Proposal UI, & UI Additions (Done):** Ported `AmountKeyboardBar.kt` (`#1526`), `AppearanceScreen` toggles (UI Density `Compact`/`Relaxed`, `Google Sans Flex`, `ThemeReveal` + `OdometerDiff`), `AiTools` + `AiBudgetsGoals` + `AiWriteAccess` (`REVIEW_PROPOSALS` default vs `DIRECT_AUTO_APPLY` vs `READ_ONLY`) with Demo Mode/Freeze Period/`NEEDS`-`WANTS` guards, Node/SQLite `relay/` `reviewed.ts` (`#1655`), and Android `AiProposalStore` + Approval UI/Notification.
8. **Phase 8 — Docs, Localization & Full Gate (Done):** Updated docs, synced all 13 `values-*` locales, advanced `scripts/upstream_sync_state.json` to `6986d0a5b` / `v77`, and verified `relay/` (`npm test`), `:parser-core:test`, and `:app:compileStandardDebugKotlin :app:testStandardDebugUnitTest`.
