# iOS / Android feature delta

Every user-facing feature that one app has and the other lacks, with a decision for the unified KMP codebase ([ADR-0004](adr/0004-one-kmp-codebase-with-compose-multiplatform.md)). Built from the source on `main` at `e676ea77b`: the Android app, the iOS SwiftUI app and its `shared` KMP module, and [ios-parity-roadmap.md](ios-parity-roadmap.md). Android's database is at v75 (`app/schemas/`), the iOS `SharedDatabase` at v22.

The iOS app has no users, so this audit decides what the new iOS app has, not what it must keep. Nothing is migrated from the legacy app.

Decisions for iOS-only features:

- **Port to common**: one implementation in commonMain, and both apps get the feature.
- **Keep as iOS platform integration**: Swift that calls common code, behind `PlatformCapabilities`. It works around an iOS limit or uses an Apple-only surface (M9).
- **Drop**: not carried into the unified app. This is the default, since no iOS user depends on anything. Where Android has its own version of the feature, iOS gets Android's version with the rest of the common code.

Android features missing on iOS come to iOS with the common code, unless they need an Android-only API. Schema impact is measured against Android's canonical schema ([ADR-0005](adr/0005-android-schema-is-canonical.md)).

Path prefixes: `A/` = `app/src/main/java/com/pennywiseai/tracker/`, `I/` = `iosApp/iosApp/`, `S/` = `shared/src/commonMain/kotlin/com/pennywiseai/shared/`.

## Decided by the maintainer (2026-12-04)

| iOS feature | Decision | Notes / evidence |
|---|---|---|
| Card statement payments (manually linking a debit to a statement) | **Port in Android's form, no schema change** | Android counts a transfer to the card toward its bill (`A/domain/spending/CardBill.kt`), but a bill paid from a bank account and recorded as an ordinary expense never counts. The common code asks on a bank debit that looks like a card bill payment ("Is this a payment for card …?"), and accepting turns it into a transfer to that card. The prompt is new on both platforms; Android has no such prompt today. The iOS link table (`S/data/local/entity/SharedCardStatementPaymentEntity.kt`) and `I/Screens/Accounts/CardStatementPaymentsScreen.swift` are dropped |
| Share extension: PDF, CSV and XLSX files | **Port** | Android's share target accepts `text/plain` only (`app/src/main/AndroidManifest.xml`). Add these types to the share intent filter and route them to the existing statement import. `iosApp/PennyWiseShare/ShareViewController.swift` |
| Share extension: images read with Vision OCR | **Keep on iOS; decide for Android later** | An `ImageText` platform service. Vision runs on the device and needs no extra library. Android has no OCR, and ML Kit is a Google dependency the `fdroid` flavor can't ship. `I/App/SharedImportReview.swift` |
| AI Access reviewed writes (approve each change on the phone) | **Port, after the two items above** | Android has one global write switch (`A/aiaccess/AiWriteAccess.kt`) and applies writes directly. `I/App/AIRelayReviewedSession.swift` |
| Trip "Automatically Add Spending" toggle and "Stop Automatic Assignment" | **Drop** | Android's model stays: a trip with dates adds new spending on its own, and stopping ends the trip now (`A/data/trip/Trips.kt`). Android also has the 14-day reminder, notification actions and the summary card |
| Overlapping trips | **Drop** | One running trip at a time, as on Android (`resolveTripSave` in `A/data/trip/Trips.kt`) |
| Fixing card credit from a pasted bank message | **Drop** | It repairs rows from an old iOS parser bug that Android never stored. `S/domain/cards/CardCreditCorrection.kt` |
| Separate ledger per profile | **Drop** | Android's single-database model on both platforms ([ADR-0010](adr/0010-one-database-with-profile-rows-on-both-platforms.md)). The iOS resumable per-file erasure and the Shortcut destination profile go with it. `I/App/LocalProfiles.swift` |
| Weekly spending-pattern notification (`SpendingInsightNudges`) | **Drop** | Conscience notifications already cover spending spikes (`A/data/manager/ConscienceNotifier.kt`). `I/Screens/Analytics/SpendingInsightNudges.swift` |
| AI reading unrecognized bank SMS and saving it automatically | **Drop** | Saving an unreviewed AI-read transaction is risky. Android suggests through a notification and the Teach flow (`A/presentation/unrecognized/`). `I/App/OnDeviceAI.swift` |
| Bank SMS Shortcut intent, Siri "Log expense", lock-screen widgets, Control Center control | **Keep as iOS platform integrations (M9)** | They work around iOS limits or use Apple-only surfaces. They are redesigned from Android's feature set, not kept compatible. `I/App/PennyWiseIntents.swift`, `I/App/QuickAddControlIntent.swift`, `iosApp/PennyWiseWidgets/` |
| Daily and weekly summaries, folder backups, bill shares, investment budget buckets, manual exchange rates | **Use Android's version** | Android already has them: `A/worker/DailySummaryWorker.kt` / `A/worker/WeeklySummaryWorker.kt`, `A/backup/folder/`, `A/presentation/split/`, the Investments group in `A/data/repository/BudgetGroupRepository.kt`, `isCustomRate` in `A/data/database/entity/ExchangeRateEntity.kt` |

## Still open: recommendation, awaiting maintainer

| iOS feature | Android today | Recommendation (awaiting maintainer) |
|---|---|---|
| **Reported available credit observations**: the latest bank-reported available credit per card, with its time, kept apart from limit and outstanding (`shared_cards.reported_available_credit_minor` and `…_at_epoch_millis` in `S/data/local/entity/SharedCardEntity.kt`, shown in `I/Screens/Accounts/CardStatementScreen.swift`) | Already captured, in a different shape. The SMS's available limit (`ParsedTransaction.creditLimit`) is stored on the new `account_balances` row as the total limit, available + outstanding (#486, in `A/worker/smsscan/ScanTransactionWriter.kt` and `A/data/manager/SmsTransactionProcessor.kt`). Available credit is shown as limit − balance (`BalanceCalculator.availableCredit` in `A/data/ledger/BalanceCalculator.kt`, used by `A/presentation/accounts/AccountDetailScreen.kt` and `ManageAccountsDialogs.kt`), which equals the bank's own figure on the row its SMS reported. Later rows carry the limit along with the balance (#1621, `A/data/repository/AccountBalanceRepository.kt`), and `A/domain/spending/CardTotals.kt` totals it per currency. The parsers that fill iOS's stricter `reportedAvailableCredit` also fill `creditLimit` from the same message (for example `DubaiFirstParser`, `NationalBankOfEgyptParser`) | **Drop; use Android's version.** Android already shows the bank's figure, with a dated history in the balance rows. A second stored "available" figure could disagree with limit − balance on the same screen. No schema change. Follow-up for the `:shared` removal (M5): `ParsedTransaction.reportedAvailableCredit` in parser-core is read only by `shared/src/bankParserMain/.../BankParserBridge.kt`, so it becomes unused there and can be removed in a parser-core PR |
| **Account capture aliases**: after a confirmed merge, any captured bank + last digits + currency redirects to the merge target, even another bank (`S/data/local/entity/SharedAccountCaptureAliasEntity.kt`, a Room table) | Has the same feature for the case that occurs in practice. `A/data/preferences/BankAccountMergeStore.kt` maps bank + currency + a 2–3-digit masked suffix to the account's full 4-digit suffix (#1139, #873), written only when the user confirms a merge that `duplicatePairs` suggests in `A/presentation/accounts/ManageAccountsScreen.kt`. Captures resolve through it in the SMS processor and the inbox scan. Stored in SharedPreferences `account_prefs` under `bank_account_merges`, and backed up as `bank_account_merges` in `A/data/backup/BackupModels.kt` (full-privacy exports only) | **Drop; use Android's version.** Android's narrower rule is deliberate: it only ever redirects a masked suffix to a full one in the same bank and currency, so a merge can't silently reroute another account's captures. No schema change. The store moves with the preferences in M3.5. It's SharedPreferences today, not DataStore, so M3.5 must give it a common home and keep the key and backup field |
| **Rule history**: the 50 most recent rule applications, for all rules or one rule, with what each changed (`RuleHistoryScreen` in `I/Screens/Settings/RulesScreen.swift`) | Records the same data and shows only a count. Every application is written to `rule_applications` (rule ID and name, transaction ID, `fields_modified` JSON, `applied_at`; `A/data/database/entity/RuleApplicationEntity.kt`) and backed up as `rule_applications`. The only UI read is `RuleApplicationDao.getApplicationCountForRule`, the "Used N times" line on each rule card (`A/presentation/rules/RulesScreen.kt`, `R.plurals.rules_used_times`). `getAllApplications` is used only by backup export | **Port to common, in wave B with the rules screens.** Tapping "Used N times" opens that rule's recent applications. It answers "why did this transaction change?" on both platforms from data Android already stores. No schema change: a limited DAO query, with the profile taken from each row's transaction because `rule_applications` has no `profile_id`. It's a visible Android addition, so it needs the maintainer's approval. Dropping it costs nothing if not wanted |

## Other iOS-only features and iOS variants

Not in the maintainer's table, so the default applies.

| Feature | Decision | Notes / evidence |
|---|---|---|
| Paste a bank message | Port to common | Android opens Add from shared text (`A/presentation/add/SharedTextTransaction.kt`). Both feed the common SMS pipeline |
| Share extension inbox for text | Keep as iOS platform integration (review flow common) | An App Group inbox the host app reviews in the common `importer` feature (M9.4). `I/App/ShareInbox.swift` |
| On-device chat model | Keep as iOS platform integration (`LlmService`) | Foundation Models adapter (M9.2); chat UI and tools are common. `I/App/OnDeviceAI.swift`, `A/data/service/LlmServiceImpl.kt` |
| Parser report with a redacted example | Drop; use Android's version | Android reports an SMS from the unrecognized list and transaction detail (`A/utils/SmsReportUrlBuilder.kt`). `I/Screens/Settings/ParserReportScreen.swift` |
| Civil-date evidence for smart-rule date conditions (`rule_local_timestamp`) | Drop | Android's `transactions.date_time` is already civil TEXT. `S/data/local/entity/SharedTransactionEntity.kt` |
| Weekend region per budget (last-working-day cycles) | Drop; use Android's version | Android has one app-wide weekend country (`A/data/preferences/WeekendCountryStore.kt`). `S/data/local/entity/SharedBudgetEntity.kt` |
| Loan repayments not linked to a transaction | Drop; use Android's version | Android records repayments as transactions with `loan_id`, plus `loans.remaining_amount`. `A/data/database/entity/LoanEntity.kt`, `S/data/local/entity/SharedLoanEntity.kt` |
| Opt-in chat history kept in a file | Drop; use Android's version | Android keeps chat in `chat_messages`. `I/Screens/Chat/ChatViewModel.swift` |
| Widget privacy: details opt-in, cleared on amount hiding, App Lock or profile switch | Drop; use Android's version | One rule set in the common widget snapshot builder: amounts hidden, App Lock and the profile in use (M9.3). `A/data/preferences/PrivacyPreferences.kt`, `I/App/WidgetSnapshotPublisher.swift` |
| Webhooks stored outside Room (development builds) | Drop; use Android's version | Android's webhook tables. `A/data/database/entity/WebhookEntities.kt`, `I/App/WebhookDelivery.swift` |
| Native iOS backup restore (versions 1–22) and the "Android Ledger" export | Drop | iOS reads and writes Android's backup format. With no users, no legacy reader is needed. `I/Screens/Settings/ExportImportManager.swift` |
| In-app language via iOS Settings | Keep as iOS platform integration | Per-app language in iOS Settings, now with every Crowdin locale. `A/utils/AppLanguage.kt` |

## Android features iOS gains

| Feature | On iOS | Notes / evidence |
|---|---|---|
| SMS inbox scan and SMS receiver | No: Android platform | No public iOS API reads the Messages inbox. `A/worker/OptimizedSmsReaderWorker.kt`, `A/receiver/SmsBroadcastReceiver.kt` |
| Notification listener capture | No: Android platform | `A/receiver/BankNotificationListenerService.kt`. `bank_notifications` stays empty on iOS |
| SMS Checkup and background-access pages | No: Android platform | `A/presentation/settings/SmsCheckupScreen.kt`, `A/presentation/settings/BackgroundAccessScreen.kt` |
| Learned senders (auto-add from taught senders) | No: Android platform | Depends on SMS sender IDs. `A/data/preferences/LearnedSendersStore.kt` |
| Quick category picker from the capture notification | No: Android platform | `A/receiver/QuickCategoryPickerActivity.kt` |
| Contact names for UPI payees | No: Android platform (a `Contacts` capability could add it later) | `A/data/contacts/ContactsResolver.kt` |
| AI session Quick Settings tile, in-app updates and reviews | No: Android platform | `A/aiaccess/AiSessionTileService.kt`, `app/src/standard/` |
| Pro: Play Billing, license keys | No: nothing is Pro on iPhone | iOS is always entitled, like the `fdroid` flavor, with no Pro UI. `A/billing/`, `A/core/entitlement/FreeTierLimits.kt` |
| Appearance: fonts, Blue Owl, Rosé Pine accents, 13 palettes, AMOLED, nav styles, hidden tabs | Yes, minus Dynamic (Material You) | Blue Owl is the default on iOS. `A/presentation/settings/AppearanceScreen.kt` |
| Widget kinds: category pie, tracking checkup, single goal, and the rest of Android's set | Yes, in WidgetKit (M9.3) | From the common snapshot builder. `A/widget/` |
| ATM withdrawals routed to a Cash account | Yes | `A/data/ledger/AtmCashRouting.kt` |
| Balance discrepancy detection | Yes | `A/domain/usecase/DetectBalanceDiscrepancyUseCase.kt` |
| Trip "still on it?" check | Yes | `A/worker/TripNudgeChecker.kt` |
| Recurring income generated as transactions | Yes | `A/domain/usecase/GenerateIncomeAutopayUseCase.kt` |
| Learned (saved) merchant categories screen | Yes | `feature/learnedcategories` |
| Conscience notifications | Yes | `A/data/manager/ConscienceNotifier.kt`, `A/presentation/settings/ConscienceScreen.kt` |
| Weekly guess game, "What was this?" reclassification | Yes | `A/presentation/home/WeeklyGuess.kt`, `A/presentation/transactions/WhatWasThis.kt` |
| Mascot, celebrations, spotlight tutorial, What's New | Yes | `A/ui/components/mascot/`, `A/ui/components/SpotlightTutorial.kt`, `A/ui/components/WhatsNew.kt` |
| Shake to hide amounts | Yes (shake detection is platform) | `A/ui/ShakeToHideAmounts.kt` |
| Settings search | Yes | `A/presentation/settings/SettingsSearch.kt` |
| Profiles: one database, "All profiles" filter, account-inherited profiles | Yes | [ADR-0010](adr/0010-one-database-with-profile-rows-on-both-platforms.md). `A/domain/model/ProfileFilters.kt` |

## On both, behaviour to reconcile

These exist in both apps, so they aren't deltas, but the two implementations differ and domain unification picks one with a golden test before deleting the other: Safe to Spend (iOS reserves bills and unpaid card statements per currency), subscription matching (Android always matches captured charges; iOS has opt-in exact-charge matching), spending challenges (Android's set vs iOS seven-day challenges), achievements, period reviews, payday projection, month-end outlook and runway, transfers (iOS `transfer_pair_id` + `is_transfer_in` vs Android `transfer_pair_id` + from/to accounts), taught message templates (both in preferences), home section sets (Android 13 sections, iOS 8).

Also on both with no delta: category hierarchy and icons, tags, splits, receipts, bulk edit, calculator, account merge, balance history, card schedule and limit, low-balance alerts, merchant aliases, compound rules with presets and import/export, budgets with cycles, rollover and history, bill calendar with Mark Paid/Skip, recurring templates and suggestions, price reviews, goals with linked contributions, loans with bill shares and UPI requests, trips and groups, reimbursements, analytics with custom dates and tag/weekday grouping, spending calendar, PDF report, Share Studio, statement import (PDF passwords, CSV/XLSX mapping), CSV export, PWENC backups, App Lock with an app-switcher cover (each platform's own mechanism), amount privacy, budget alerts, unrecognized message review, onboarding, FAQ, Arabic and RTL.

## Schema superset for M3.4

**Empty.** No decided port needs a canonical schema change: card statement payments become transfers to the card, the Share extension types and reviewed AI writes need no columns, and every other iOS feature is dropped or replaced by Android's version. The three recommendations above need none either.

That changes only if the maintainer overrides a recommendation:

- Porting reported available credit as iOS stores it would add nullable `cards.reported_available_credit` (decimal TEXT) and `cards.reported_available_credit_at` (date-time TEXT).
- Porting account capture aliases as a Room table would add one table keyed by source bank, last digits and currency.

Each would be a separate additive Android migration with Kotlin defaults, matching `BackupModels` fields with defaults, a `BackupSchemaGuardTest` update and the API 26 update check ([database-migrations.md](database-migrations.md), [backup-format.md](backup-format.md)).
