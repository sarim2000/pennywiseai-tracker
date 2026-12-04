# iOS / Android feature delta

Every user-facing feature that one app has and the other lacks, with a decision for the unified KMP codebase ([ADR-0004](adr/0004-one-kmp-codebase-with-compose-multiplatform.md)). Built from the source on `main` at `e676ea77b`: the Android app, the iOS SwiftUI app and its `shared` KMP module, and [ios-parity-roadmap.md](ios-parity-roadmap.md). Android's database is at v75 (`app/schemas/`), the iOS `SharedDatabase` at v22.

Decisions:

- **Port to common**: one implementation in commonMain, and both apps get the feature.
- **Platform-only**: stays on one platform behind `PlatformCapabilities`, so shared screens hide it elsewhere.
- **Drop**: not carried into the unified app.

Schema impact is measured against Android's canonical schema ([ADR-0005](adr/0005-android-schema-is-canonical.md)). "None" means the data already fits Android's tables or lives in preferences or files.

Path prefixes: `A/` = `app/src/main/java/com/pennywiseai/tracker/`, `I/` = `iosApp/iosApp/`, `S/` = `shared/src/commonMain/kotlin/com/pennywiseai/shared/`.

## Delta table

| Feature | Android | iOS | Decision | Schema impact | Notes / evidence |
|---|---|---|---|---|---|
| **Capture** | | | | | |
| SMS inbox scan and SMS receiver | Yes | No | Platform-only | None | No public iOS API reads the Messages inbox. `A/worker/OptimizedSmsReaderWorker.kt`, `A/receiver/SmsBroadcastReceiver.kt` |
| Notification listener capture | Yes | No | Platform-only | None. `bank_notifications` stays empty in iOS files | `A/receiver/BankNotificationListenerService.kt` |
| Bank message Shortcut (Message automation) with setup checkup | No | Yes | Platform-only | None | Intent identifiers stay frozen. `I/App/PennyWiseIntents.swift`, `I/Screens/Settings/BankSmsSetupScreen.swift` |
| SMS Checkup and background-access pages | Yes | No | Platform-only | None | `A/presentation/settings/SmsCheckupScreen.kt`, `A/presentation/settings/BackgroundAccessScreen.kt` |
| Learned senders (auto-add from taught senders) | Yes | No | Platform-only | None (preferences) | Depends on SMS sender IDs. `A/data/preferences/LearnedSendersStore.kt` |
| Paste a bank message | Partial: shared text opens Add | Yes | Port to common | None | Into the common SMS pipeline. `A/presentation/add/SharedTextTransaction.kt`, `I/Screens/Settings/BankSmsSetupScreen.swift` |
| Share extension inbox (text, files, photos) | No | Yes | Platform-only (review flow common) | None (App Group inbox) | `iosApp/PennyWiseShare/ShareViewController.swift`, `I/App/ShareInbox.swift` |
| Vision OCR draft from a photo | No | Yes | Platform-only (`ImageText`) | None | `I/App/SharedImportReview.swift` |
| On-device AI reading of unparsed messages, with a pending queue | No | Yes (Foundation Models) | Platform-only (`LlmService`); the pipeline step is common | None. The queue stays in files and moves in the iOS migration | `I/App/OnDeviceAI.swift` |
| Parser report with a redacted example | No (generic GitHub issue link) | Yes | Port to common | None | `I/Screens/Settings/ParserReportScreen.swift` |
| Quick category picker from the capture notification | Yes | No | Platform-only | None | `A/receiver/QuickCategoryPickerActivity.kt` |
| Contact names for UPI payees | Yes | No | Platform-only (`Contacts` capability) | None | `A/data/contacts/ContactsResolver.kt` |
| **Accounts, cards, FX** | | | | | |
| Card statement payments (link a debit to a statement, review, unlink) | Partial: bill amount on the account, payments inferred from later credits | Yes | Port to common | **New table** `card_statement_payments` | Android keeps the bill on `account_balances` (`card_bill_amount`, `card_bill_as_of`), so key payments to the credit account (`bank_name`, `account_last4`, `currency`) and statement date, not to a card row. `A/domain/spending/CardBill.kt`, `S/data/local/entity/SharedCardStatementPaymentEntity.kt`, `I/Screens/Accounts/CardStatementPaymentsScreen.swift` |
| Bank-reported available credit | No: computed as limit − outstanding | Yes (latest value per card) | Port to common | **New columns** on `cards`: `reported_available_credit` (decimal TEXT), `reported_available_credit_at` (date-time TEXT), both nullable | `A/domain/spending/CardTotals.kt`, `S/data/local/entity/SharedCardEntity.kt`, `I/Screens/Accounts/CardStatementScreen.swift` |
| Review a legacy card-credit value from the pasted original message | No | Yes | Port to common (with reported credit) | None beyond the row above | `I/Screens/Accounts/CardStatementScreen.swift` |
| Manual FX rates | Yes (`is_custom_rate`) | Yes | Port to common | None | One rate per pair on both. `A/data/database/entity/ExchangeRateEntity.kt`, `S/data/backup/SharedBackupManualRates.kt` |
| Civil-date evidence for smart-rule date conditions | Not needed | Yes (`rule_local_timestamp`) | Drop the column | None | iOS stores epoch millis, so it keeps the source's civil time apart. Android's `transactions.date_time` is already civil TEXT; the migrator writes the evidence into `date_time`. `S/data/local/entity/SharedTransactionEntity.kt` |
| Account capture aliases after a merge | Yes (SharedPreferences `account_prefs`, in backups) | Yes (Room table) | Port to common | None if kept in preferences (`core/datastore`, per profile on iOS) | Key shapes differ: Android maps bank + currency + short suffix → full suffix; iOS maps source bank/last four/currency → target. Open: preferences vs a Room table. `A/data/preferences/BankAccountMergeStore.kt`, `S/data/local/entity/SharedAccountCaptureAliasEntity.kt` |
| ATM withdrawals routed to a Cash account | Yes | No | Port to common | None | `A/data/ledger/AtmCashRouting.kt` |
| Balance discrepancy detection | Yes | No | Port to common | None | `A/domain/usecase/DetectBalanceDiscrepancyUseCase.kt` |
| **Planning** | | | | | |
| Investment budget buckets | Yes (`budget_categories.match_type`) | Yes | Port to common | None | `A/data/database/entity/BudgetCategoryEntity.kt`, `I/ViewModels/BudgetViewModel.swift` |
| Last-working-day budget cycles | Yes (one app-wide weekend country) | Yes (`weekend_region` per budget) | Port to common (Android model) | None | The migrator takes each profile's first non-empty region. `A/data/preferences/WeekendCountryStore.kt`, `S/data/local/entity/SharedBudgetEntity.kt` |
| Trip automation windows | Yes: always joins in-window spending, exclusions, backfill | Yes, with an on/off switch per trip | Port to common | **New column** `transaction_groups.automatic_assignment` INTEGER NOT NULL DEFAULT 1, only if the iOS opt-out is kept | Default 1 keeps existing Android trips auto-joining. `A/data/trip/Trips.kt`, `A/data/database/entity/TripExclusionEntity.kt`, `S/data/local/entity/SharedTripEntity.kt` |
| Trip "still on it?" check | Yes | No | Port to common | None | `A/worker/TripNudgeChecker.kt` |
| Loan repayments not linked to a transaction | No: repayments are transactions with `loan_id`, plus `loans.remaining_amount` | Yes (`shared_loan_payments.transaction_id` nullable) | Port to common (Android model) | None expected: unlinked amounts fold into `remaining_amount`. Verify `loan_shares` needs no `occurred_at` | `A/data/database/entity/LoanEntity.kt`, `S/data/local/entity/SharedLoanEntity.kt`, `S/data/local/entity/SharedBillShareEntity.kt` |
| Recurring income generated as transactions | Yes | No: income schedules feed the forecast only | Port to common (Android behaviour, confirmed by a golden test) | None | `A/domain/usecase/GenerateIncomeAutopayUseCase.kt` |
| **Rules** | | | | | |
| Rule history screen | Partial: every application is recorded, the UI shows only a count | Yes | Port to common | None (`rule_applications` exists) | `A/data/database/entity/RuleApplicationEntity.kt`, `A/presentation/rules/RulesScreen.kt`, `I/Screens/Settings/RulesScreen.swift` |
| Learned (saved) merchant categories screen | Yes | No screen; written only by AI Access review and restore | Port to common | None | `feature/learnedcategories`, `S/domain/review/ReviewedMerchantCategories.kt` |
| **Insights and notifications** | | | | | |
| Spending nudges (weekly pattern reminder) | No (closest: conscience notifications) | Yes | Port to common | None (preferences) | `I/Screens/Analytics/SpendingInsightNudges.swift` |
| Conscience notifications | Yes | No | Port to common | None | `A/data/manager/ConscienceNotifier.kt`, `A/presentation/settings/ConscienceScreen.kt` |
| Ledger summary reminders (daily, weekly) | Yes (workers) | Yes (scheduled local notifications) | Port to common; delivery via `Scheduler`/`Notifications` | None | `A/worker/DailySummaryWorker.kt`, `A/worker/WeeklySummaryWorker.kt`, `I/App/LedgerSummaryReminders.swift` |
| Weekly guess game | Yes | No | Port to common | None | `A/presentation/home/WeeklyGuess.kt` |
| "What was this?" reclassification | Yes | No | Port to common | None | `A/presentation/transactions/WhatWasThis.kt` |
| Mascot, celebrations, spotlight tutorial, What's New | Yes | No | Port to common | None | `A/ui/components/mascot/`, `A/ui/components/SpotlightTutorial.kt`, `A/ui/components/WhatsNew.kt` |
| **Profiles** | | | | | |
| Local profile storage | One database, Long IDs, "All profiles" filter, account-inherited profiles | One file per profile | Platform-specific storage behind a common `LedgerScope` | None | [ADR-0010](adr/0010-ios-profiles-are-one-canonical-database-file-each.md). `A/domain/model/ProfileFilters.kt`, `I/App/LocalProfiles.swift` |
| Confirmed, resumable profile erasure | No (profile delete only) | Yes | Platform-only (iOS file model) | None | `A/data/repository/ProfileRepository.kt`, `I/App/LocalProfiles.swift` |
| Shortcut destination profile | n/a | Yes | Platform-only (Shortcuts) | None (catalog in DataStore) | `I/App/LocalProfiles.swift` |
| **AI and integrations** | | | | | |
| AI Access reviewed writes (approve on the phone, replay-safe) | Partial: one "allow changes" switch, writes apply directly | Yes | Port to common; Android gains the approval step | None (session state) | `A/aiaccess/AiWriteAccess.kt`, `I/App/AIRelayReviewedSession.swift`, `I/Screens/Settings/AIRelayScreen.swift` |
| AI session Quick Settings tile | Yes | No | Platform-only | None | `A/aiaccess/AiSessionTileService.kt` |
| On-device chat model | LiteRT-LM (Qwen) | Foundation Models (iOS 26+) | Platform-only (`LlmService`); chat UI and tools common | None | `A/data/service/LlmServiceImpl.kt`, `I/App/OnDeviceAI.swift` |
| Chat history | Always kept (`chat_messages`) | Opt-in, in a file | Port to common on `chat_messages`, keep the opt-in setting | None | `I/Screens/Chat/ChatViewModel.swift` |
| Webhooks | Yes (Room tables) | Yes (development builds; stored outside Room) | Port to common | None (Android webhook tables, per iOS file) | `A/data/database/entity/WebhookEntities.kt`, `I/App/WebhookDelivery.swift` |
| Pro: Play Billing, license keys | Yes | No | Platform-only (`Entitlements`); iOS policy is open question Q3 | None | `A/billing/`, `A/core/entitlement/FreeTierLimits.kt` |
| In-app updates and reviews | Yes | No | Platform-only | None | `app/src/standard/` |
| **Backup** | | | | | |
| Folder backups | Yes (SAF folder, encryption, receipts) | Yes (Files bookmark, Keychain passphrase) | Port to common; folder access is platform | None | `A/worker/ScheduledFolderBackupWorker.kt`, `I/App/FolderBackup.swift` |
| Native iOS backup restore (versions 1–22) | No | Yes | Port to common as a legacy reader, so Android can restore old iPhone backups too | None | `I/Screens/Settings/ExportImportManager.swift` |
| "Android Ledger" export from iOS | n/a | Yes | Drop after cutover: iOS writes the canonical backup | None | `I/Screens/Settings/ExportImportManager.swift` |
| **Widgets and shell** | | | | | |
| Widget kinds: category pie, tracking checkup, single goal | Yes | No | Platform-only (WidgetKit kinds added later from the common snapshot builder) | None | `A/widget/`, `iosApp/PennyWiseWidgets/` |
| Quick Add in Control Center | No (Quick Settings tile instead) | Yes | Platform-only | None | `I/App/QuickAddControlIntent.swift`, `A/tile/QuickAddTileService.kt` |
| Widget privacy | Hide amounts while locked | Details opt-in, cleared when amounts are hidden, App Lock is on or the profile switches | Port to common (one rule set in the snapshot builder) | None | `A/data/preferences/PrivacyPreferences.kt`, `I/App/WidgetSnapshotPublisher.swift` |
| Shake to hide amounts | Yes | No | Port to common (shake detection is platform) | None | `A/ui/ShakeToHideAmounts.kt` |
| Appearance: fonts, 13 palettes, nav styles, hidden tabs | Yes | Partial: theme mode, accent, AMOLED | Port to common; Material You stays Android-only | None | `A/presentation/settings/AppearanceScreen.kt`, `I/Screens/Settings/AppearanceScreen.swift` |
| Settings search | Yes | No | Port to common | None | `A/presentation/settings/SettingsSearch.kt` |
| In-app language choice | System per-app setting (14 languages) | iOS Settings per-app language (2 languages) | Platform-only | None | `A/utils/AppLanguage.kt` |

## On both, behaviour to reconcile

These exist in both apps, so they aren't deltas, but the two implementations differ and domain unification picks one with a golden test before deleting the other: Safe to Spend (iOS reserves bills and unpaid card statements per currency), subscription matching (Android always matches captured charges; iOS has opt-in exact-charge matching), spending challenges (Android's set vs iOS seven-day challenges), achievements, period reviews, payday projection, month-end outlook and runway, transfers (iOS `transfer_pair_id` + `is_transfer_in` vs Android `transfer_pair_id` + from/to accounts), taught message templates (both in preferences), home section sets (Android 13 sections, iOS 8).

Also on both with no delta: category hierarchy and icons, tags, splits, receipts, bulk edit, calculator, account merge, balance history, card schedule and limit, low-balance alerts, merchant aliases, compound rules with presets and import/export, budgets with cycles, rollover and history, bill calendar with Mark Paid/Skip, recurring templates and suggestions, price reviews, goals with linked contributions, loans with bill shares and UPI requests, trips and groups, reimbursements, analytics with custom dates and tag/weekday grouping, spending calendar, PDF report, Share Studio, statement import (PDF passwords, CSV/XLSX mapping), CSV export, PWENC backups, App Lock with an app-switcher cover (each platform's own mechanism), amount privacy, budget alerts, unrecognized message review, onboarding, FAQ, Arabic and RTL.

## Schema superset for M3.4

From the rows marked "Port to common" that need canonical schema changes. Each is a separate additive Android migration with Kotlin defaults, matching `BackupModels` fields with defaults, a `BackupSchemaGuardTest` update and the API 26 update check ([database-migrations.md](database-migrations.md), [backup-format.md](backup-format.md)).

1. **`card_statement_payments`** (new table): the payment transaction, an optional counterpart transaction (the card-side receipt), the credit account key (`bank_name`, `account_last4`, `currency`), the statement date, and the amount as decimal TEXT. Source: `shared_card_statement_payments`.
2. **`cards.reported_available_credit`** and **`cards.reported_available_credit_at`** (new nullable columns). Source: `shared_cards.reported_available_credit_minor` and `reported_available_credit_at_epoch_millis`. parser-core results must carry the reported value for Android capture to fill them.
3. **`transaction_groups.automatic_assignment`** (new column, NOT NULL DEFAULT 1), only if the per-trip opt-out is kept. Source: `shared_transaction_groups.automatic_assignment`.

Checked and not needed: manual FX rates (`exchange_rates.is_custom_rate` exists), civil-date rule evidence (`transactions.date_time` is civil), investment buckets (`budget_categories.match_type` exists), rule history (`rule_applications` exists), account capture aliases (preferences, unless the maintainer prefers a table), unlinked loan payments (folded into `loans.remaining_amount`, to be confirmed when the migrator maps `shared_loan_payments`).
