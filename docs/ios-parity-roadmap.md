# PennyWise iOS feature parity

This roadmap compares the Android and iOS code on `main` at `c27e3ff53`. The iOS baseline includes the ledger and planning work in `13cca6539` (#1590). This is a source audit. App Store rollout and physical-device behavior still need verification.

The first release should help people bring their records to iOS and keep collecting new transactions there. Start with the iOS test gate, a shared import preview and commit flow, PennyWise CSV import, and better setup for the existing Message shortcut. Follow with direct Android backup import and broader bank statement support. The rest of the roadmap builds on the account, currency, and classification data those flows produce.

## Feature inventory

| Area | Available in the iOS source | Remaining Android behavior and iOS path |
| --- | --- | --- |
| Transaction capture | Manual entry, Siri expense logging, quick-add deep link, Message automation using the shared bank parsers, saved-SMS alerts, an unrecognized-message review queue, and an on-device AI fallback on eligible devices. | Add paste and share intake, automation health, review and local bank templates, and explicit opt-in parser reports. Use the processing improvements for ignored accounts, rule-based blocking, subscription matching and card metadata. Inbox history and cross-app notification capture need the alternatives below. [iOS intents] · [Android tracking] · [SMS importer] |
| Statements and CSV | CSV export and text-based GPay, PhonePe and slice PDFs through Settings, onboarding and document handoff. | Add preview, selectable rows, duplicate handling and balance reconciliation. Add PennyWise CSV import, custom CSV/XLSX column mapping, password-protected PDFs, and Paytm/ICICI parsing. Android supports XLSX and explicitly rejects legacy XLS. [iOS statements] · [Android statements] · [Android PDF formats] |
| Backup and restore | Native JSON versions 1–10, restore confirmation and atomic replacement of covered data. The snapshot includes transactions, categories, accounts, budgets, and the newer goal, loan, trip and transaction link fields. | Add Android v1.x import, the `PWENC` envelope, merge, and wider native coverage for subscriptions, rules, standalone card data, balance history, preferences and receipts as supported. Add portable export and optional folder backups after read compatibility. [iOS backups] · [Snapshot model] · [Android backup contract] |
| Transactions and receipts | Search, filters, sorting, expense/income/refund, analytics exclusion, tags, category splits and linked same-currency transfers. | Add photo/PDF receipts, selection and bulk edits, richer account, currency, tag and multi-category filters, calculator amount entry, merchant aliases, and navigation to related entries. Finish account and card drill-down while retaining the linked transfer semantics. [iOS transactions] · [Android transactions] |
| Accounts, cards and FX | Manual and SMS-derived accounts, basic cards, current balances and net worth by currency. The converter can read stored exchange rates. | Add sourcing and caching of rates, manual overrides, source versus converted display, and the remaining currencies in the picker. Add balance history, discrepancy correction, visibility and main-account settings, merge, card-account linking, statement cycles, limits, due dates, alerts and bank logos. Verify missing and stale rate behavior before enabling consolidated totals. [iOS accounts] · [iOS rates] · [Android accounts] · [Android rates] |
| Categories and rules | Flat custom categories with color and an ordered merchant-contains rule for category or type. | Add subcategories, emoji/icons, ordering, learned recategorization and editable mappings. Share the Android rule condition and action format, preserve current rule behavior, then add compound rules, preview and apply-to-past, history, templates and import/export. [iOS rule evaluator] · [Android rules] · [Android rule reference] |
| Budgets and cash flow | Weekly/monthly budgets, category limits, progress and daily allowance. | Add category/type groups, custom cycles including last working day, one-off budgets, history and bounded rollover. Add safe-to-spend after card commitments, pace and month-end projection once the inputs agree. [iOS budgets] · [Android budgets] · [Android spending calculations] |
| Recurring payments and bills | Manual subscriptions and an upcoming-bills card. | Add recurring transaction templates, charge detection and suggestions, price-change review, paid matching, bill calendar and reminders. Use an occurrence ID with launch catch-up and system-scheduled local notifications. [iOS subscriptions] · [Android recurring] · [Android subscriptions] |
| Goals, loans, trips and reimbursements | Goal deposits/withdrawals, loans with payments, trips with manual membership/date-range candidates, reimbursement status and list. | Link goal contributions and repayments to ledger entries, preserve original currency for linked contributions, add person-level bill shares and optional UPI requests where useful, add generic transaction groups, and support trip windows, exclusions, automatic assignment and nudges. [iOS planning entry points] · [Android goals] · [Android loans] · [Android groups] · [Android reimbursements] |
| Analytics and reporting | Category/merchant drill-down, trends, fixed periods and spending calendar. | Add custom dates, account/tag/weekday grouping, heatmaps, spending patterns and runway, weekly/monthly/yearly reviews, PDF reports and Share Studio. Reuse period and currency calculations when the results agree with ledger filters. Challenges, achievements and spending nudges follow after those calculations stabilize. [iOS analytics] · [Android analytics] · [Android insights] · [Android reviews] · [Android sharing] |
| Personalization and privacy | Appearance and AMOLED, App Lock, amount hiding, an app-switcher cover with App Lock, onboarding and help. | Add localized UI starting with Arabic and RTL, home section ordering, local profiles and their filters, privacy controls for new surfaces, and verified deletion/reset of app data. Treat Android local profiles separately from the household collaboration design. [iOS settings] · [Android personalization] · [Android profiles] |
| Widgets, quick actions and notifications | Siri and Back Tap quick add, and immediate SMS import alerts subject to permission. | Add WidgetKit budget, recent activity, spending, goals, bills, challenges and quick-add views in value order. Use Control Center controls for the Quick Settings tile on supported versions. Add actionable budget, bill and transaction notifications, summaries, and a tracking checkup suited to Shortcuts. [iOS setup] · [Android widgets] · [Android workers] · [Apple controls] |
| AI and remote integrations | Foundation Models chat on eligible iOS 26+ devices, including transaction suggestions with confirmation; on-device SMS fallback and retry. | Improve local group-by queries, period comparison, planning answers, source links and opt-in local conversation history. Add private dictation when on-device recognition is available. Evaluate StoreKit Pro, outbound webhooks and foreground AI Access/dashboard separately. [iOS chat] · [Android AI tools] · [AI Access design] · [Webhooks design] |

Material You, Play Billing, Play updates/reviews, and Android battery and SMS permission screens are Android integrations. The equivalent iOS work is native SwiftUI, Apple availability and permission flows, StoreKit where applicable, and a Shortcuts setup diagnostic. Android local profiles are in scope for parity. Shared households and other ideas in [the general roadmap](planned-features.md) need their own product scope and are not counted as gaps on the basis of a proposal.

## iOS input and background constraints

1. **New bank messages.** Keep the existing App Intent. Apple lets users configure Message automations by sender or message text and allows this trigger to run automatically. Add an onboarding test, last successful invocation, diagnostics that omit message bodies, and a review path for ambiguous input. Verify real sender IDs, locked and unlocked states, cold starts and retries on an iPhone. A sender supplied to the shortcut is a parsing hint. [Apple Message triggers] · [Apple automation settings] · [iOS setup]
2. **History.** Use Android backup, CSV and statements for bulk history. Offer explicit paste and a Share extension for text and files that the source app exposes. An extension can hand approved drafts or queued input to the host application through an App Group. Test entry points in Files and Mail, and document copy/paste when Messages does not provide a suitable share action. OCR is a follow-up that creates a reviewable draft. [Apple extensions]
3. **Messages and other apps.** The finance app cannot use a public iOS API to scan the Messages inbox, listen to other apps' notifications, or suppress the original SMS alert. Apple's IdentityLookup filter is limited to unknown-sender SMS/MMS and cannot write into a shared app container. TelephonyMessagingKit is for an opted-in default carrier messaging app on an eligible EU iPhone, so it does not solve general expense tracking. [Apple message filtering] · [Apple carrier messaging]
4. **Wallet.** Prototype the user-configured Wallet transaction trigger only after verifying which fields are supplied on device. FinanceKit is a separate entitlement-dependent option for eligible US and UK accounts with user consent. Neither is a prerequisite for broad international coverage. [Apple Wallet trigger] · [Apple FinanceKit]
5. **Background behavior.** Schedule known due dates with local notifications on save or refresh. Use foreground catch-up and optionally system-scheduled work for recurring entries, backups to a user-selected folder, or webhook retries. iOS determines when background tasks run. Scope AI Access to a visibly active phone session with clear disconnect behavior. [Apple background execution] · [Apple App Review] · [AI Access design]

## Implementation decisions

- **Share business rules and fixtures with platform adapters.** Android uses its own Room entities and decimal amounts. iOS uses the Room KMP store and integer minor units. Extract the pure statement mapping, matching, rule, currency, scheduling and analytics behavior as needed. Keep platform persistence and native UI adapters in their current layers. [Architecture] · [iOS database] · [Android database]
- **Separate ingestion from restore.** New transactions pass through normal validation, categorization, matching and one transactional commit path per operation. Restores preserve original classifications, amounts, relationships and timestamps. Preview runs without writes, and commit checks again against the current ledger. Tracked bank references or stable source keys take precedence. Ambiguous date/amount matches go to review so genuinely repeated purchases can survive. [Android statements] · [Shared statement import] · [iOS backups]
- **Keep the iOS 16 minimum.** Back the changed flows with focused async KMP APIs or an off-main Swift adapter and measure their launch and import paths. Adopt a broader async bridge only if that work demonstrates a need. Gate interactive widget and control features by OS, and gate Foundation Models by OS, device, model readiness and language. [Xcode project] · [iOS facade] · [Apple system model] · [Apple model languages] · [Apple speech]
- **Use App Groups for data needed by extensions.** Keep Room in the app sandbox. Share a bounded import inbox and privacy-filtered widget snapshots, with the host as the ledger writer. Treat moving an existing database into a group as a separate migration if an actual extension requirement justifies it. Verify locked-device content, stale snapshots, app-lock routes and amount hiding for every surface. [Apple app groups] · [Apple widget privacy]
- **Start Android migration with a merge.** Preserve the iOS 1–10 reader. Parse supported plaintext Android v1.x formats on-device and show supported, duplicate, incompatible and skipped records before merge. Preserve ID links across both inserted and matching rows, keep original currencies and use exact decimal conversion. Handle date-only fields separately and ask for or display the migration timezone for Android local timestamps. Materialize trip membership using the Android date window and exclusions. Flag rule actions that have no equivalent on iOS. Validate money and versions before writing. Add encrypted Android import next using known-answer NFC/PBKDF2/AES-GCM framing fixtures, then expand export and native backup coverage. Protect temporary data and clear it after success or failure. [Android backup contract] · [Android backup crypto] · [iOS backups]

OpenCode Claude Opus 5.5 (high) independently proposed the iOS CI gate, an async facade, Android backup translation, shared rule semantics, and a native extension strategy. After cross-checking with the two repository audits, this plan scopes async work to the paths being changed, retains iOS 16, uses extension snapshots and drafts, and keeps raw message retention out of the intake prerequisites. The statement preview and backup migration share normalization and duplicate checks where their write semantics permit.

## Delivery sequence

| Wave | PR scope and dependencies | Acceptance |
| --- | --- | --- |
| **0. Establish the baseline** | Add macOS CI for Xcode and Kotlin/Native tests. Capture synthetic baselines for existing iOS installs and backup readers. Move statement and preview work off the main actor as those paths change. Start the string catalog with new flows. | Existing tests build and run on the macOS gate. The pre-change iOS store opens with all data linked. Exercise first launch and main app flows with and without AI. |
| **1. Make transaction intake reliable** | Land a staging/preview and atomic commit API with native UI, then add PennyWise CSV import and wire PDF entry points into it. In parallel, improve Shortcuts setup, paste intake, diagnostics and review. Add statement passwords, Paytm/ICICI, CSV/XLSX mapping and reconciliation as subsequent PRs. | The user can cancel before any writes, select rows, see errors and duplicates, and retry without new copies. Text lost across PDF columns and valid same-day repeat purchases are covered. No Shortcut should report success for a failed write. |
| **2. Bring Android records over** | Build the Android v1.x read adapter and coverage report in parallel with wave 1 against agreed money and import contracts. Ship merge for the entities that can be mapped without changing their meaning. Then add `PWENC` support, extend native backups to omitted sections, and grow the migration coverage with each data feature. | Tests compare old/new iOS and Android fixtures, per-currency totals, relationships, row counts and repeated imports. Wrong passwords, unsupported versions and truncated files produce zero writes. Each uncovered field or feature is disclosed before the user confirms. |
| **3. Bring the ledger and planning forward** | Deliver FX and account/card history first, then richer rules, category hierarchy, receipts and local profiles. Follow with budget cycles/rollover/history, recurring bills, goal contributions from transactions, linked repayments, bill shares and trips/groups. Use separate schema PRs and include compatible backup handling in each. | Pure-Kotlin scenarios cover balance order, transfers, refunds, card spend versus payments, debt shares, goal links, missing FX, month-end/DST recurrence and rollback. Verify profile boundaries in lists, totals, rules and exports. Migrations and native restore pass with real SQLite. |
| **4. Expand insights and iOS surfaces** | Build analytics grouping and date ranges, review, runway, reports and Share Studio on wave 3 totals. Add bill/budget notifications, WidgetKit and Controls, share intake, native personalization and Arabic RTL. Simple quick-add and bill widget work can start once its limited data contract is stable. Add challenges, achievements and spending nudges after review metrics are in use. | Every report, tile, notification and drill-down reconciles to its ledger rows. Local alerts replace stale requests on schedule edits. On-device tests cover Dynamic Type, VoiceOver, RTL, light and dark, locked-device masking, widget refresh and denied permissions. |
| **5. Extend AI and opt-in integrations** | Add chat tools, source references and on-device voice. Separately decide which features are Pro and how existing purchases are recognized. Evaluate StoreKit, an explicit-save webhook with bounded retries, and foreground AI Access for custom/self-hosted relays. FinanceKit stays a separate regional experiment. | Confirm each suggested mutation before commit. Verify unavailable AI and speech locales, data export consent and redaction, disconnect/retry behavior, and StoreKit purchase restore if applicable. [Apple App Review] |

The first implementation batch has three parallel tracks. One owner adds the macOS gate and synthetic fixtures, one owns import staging and the Kotlin/Swift API, and one owns Shortcuts diagnostics and the import UI once the API is agreed. Start the Android read adapter after the money, time and stable-ID mapping contract is settled. Keep schema changes with one owner at a time and deliver one reviewable concern per PR.

## Implementation status

The parity work is grouped into [PR #1618](https://github.com/sarim2000/pennywiseai-tracker/pull/1618).

| Area | Implemented in the parity branch | Open work |
| --- | --- | --- |
| Intake | Shortcuts diagnostics, editable paste preview, ignored bank-message accounts, user-taught templates with confirmation, rule-based capture blocking, and explicit parser reports with an optional redacted example. Statements support selectable atomic import, deduplication, balance reconciliation, password-protected text PDFs, PennyWise/mapped CSV and XLSX. The Share extension queues text, files and photos for review. Vision OCR creates a local draft. | Credit-limit detection from incoming messages. |
| Backup | Android plaintext and `PWENC` merge shows coverage and timezone, imports supported refund flags and receipts, and can select one source profile at a time. Android v1.3 export carries the ledger, receipts and supported balances, budgets, groups, goals, loans, subscriptions, cards, rules, aliases and templates. Native v16 adds account capture aliases and subscription matching state to existing items, including category hierarchy, trip settings, card schedules and bill shares. Encryption is available for manual and daily foreground Files backups. | Android interoperability for individual bill-share repayment history and unsupported sections named in the import preview. |
| Ledger | Photo/PDF receipts, amount calculator, bulk edits, account/currency/multi-category filters, cached/manual FX, balance history, compatible account merge with an opt-in capture alias, card schedules and limits, main and hidden Home accounts, compound rules, portable rule files, historical reclassification, merchant aliases, and category hierarchy and customization. | Rule execution history, automated card-statement detection, and richer card alerts. |
| Planning | Repeating weekly and monthly cycles, one-off budgets, pace, bounded rollover, history and month-end outlook. Bill calendar and reminders, foreground recurring templates, recurring-charge suggestions, subscription price reviews and opt-in exact-charge matching. Same-currency goal and loan links, person-level bill shares, trip windows, automatic trip assignment with exclusions, and named transaction groups. Android imports start paused. | Optional payment requests and payday projections with multiple income schedules. |
| Insights | Custom dates and breakdowns, period reviews, PDF export, image Share Studio, currency-specific heatmap and cash runway, tracking achievements and seven-day spending challenges. Spending Insights compares completed weeks and months, identifies category changes and unusual purchases, and shows savings rates with source drill-down. | Scheduled nudges outside the application. |
| iOS surfaces | Separate local ledgers and Shortcut destinations, confirmed profile erasure, Home ordering, expanded Arabic strings, opt-in budget alerts, Quick Add widget and Control Center control, and amount-protected financial widgets. | Complete localization and physical-device validation of extensions, locks and triggers. See [extension signing](ios-extensions.md). |
| AI and integrations | On-device chat queries, source drill-down, dictation when supported, and opt-in device-local chat history. Development builds support profile-scoped outbound webhooks and foreground read-only AI Access with the standard or self-hosted relay. | StoreKit plans and Android-purchase recognition, production rollout of integrations, and reviewed AI write operations. Wallet automation needs real transaction-trigger samples. FinanceKit requires the Apple entitlement and eligible US or UK institutions. |

**Android Ledger export.** Use Android's Merge option with the same device time zone the iPhone used during export. An unchanged file keeps stable transaction hashes. Re-exporting a hashless transaction uses its original iPhone row ID. If the Android ledger already contains a hash-matched transaction that was edited independently, Android retains its original fields and may append different splits. If only one leg of a pair already exists, Android can retain a standalone leg. Use a fresh ledger or review any overlapping transfers and splits after merging. A full iPhone backup uses its own schema and retains the sections omitted from Android Ledger export.

## Release prerequisites

- The checked-in iPhone listing text describes PennyWise as free with no in-app purchases. StoreKit can verify App Store purchases and restore entitlements. A paid release needs a product and purchase policy, active App Store Connect products, a cross-store entitlement policy, and StoreKit sandbox verification. [iPhone listing source](../iosApp/fastlane/metadata/en-US/description.txt) · [StoreKit entitlements](https://developer.apple.com/documentation/storekit/transaction/currententitlements) · [Restore purchases](https://developer.apple.com/documentation/storekit/appstore/sync())
- The Android webhook and remote AI features require Pro in the store build. An iPhone rollout needs an entitlement and consent policy for sending financial data off-device. Release builds require deliberate enablement through `PENNYWISE_WEBHOOK_DELIVERY_ENABLED` and `PENNYWISE_AI_RELAY_ENABLED`. [Webhook contract](webhooks.md) · [AI Access protocol](adr/0002-ai-access-via-worker-relay.md)
- Wallet transaction automation needs an eligible physical iPhone and a real Wallet trigger. FinanceKit separately requires a managed entitlement and eligible accounts. Production widgets and Share extension distribution need matching App Group provisioning for the app and both extensions. [Apple Wallet trigger] · [Apple FinanceKit] · [Extension signing](ios-extensions.md)

## Verification

- Keep `./init.sh app` for app and shared Android-host validation and `./init.sh parser` when parser-core changes. Add `:shared:iosSimulatorArm64Test` and `:parser-core:iosSimulatorArm64Test` on macOS, plus `xcodebuild test -project iosApp/iosApp.xcodeproj -scheme iosApp -destination 'platform=iOS Simulator,id=<UDID>'`. Pin a macOS/Xcode runner and compatible JDK 21 after the first successful run. The existing Xcode scheme and XCTest target are present. [Current CI] · [Shared Gradle] · [Parser Gradle] · [Xcode project]
- Cover zero-, two- and three-decimal currencies, insufficient or stale FX, signed amounts, and empty/legacy backups. Keep the v1 iOS fixed-scale bridge and the v10 reader range. Ensure all new backup-serialized fields are defaulted. When Android Room changes, also run the existing API 26 upgrade check. [Database migrations] · [Android backup contract]
- Run UI checks on the oldest supported iOS and a current iPhone/iPad, using physical hardware for bank SMS, protected data while locked, Apple Intelligence, biometrics, and Wallet or FinanceKit if implemented. Test on-device with synthetic data and verify that the files and logs contain no personal data.

The iPhone 11 simulator on iOS 27.2 upgraded a populated v12 database to v13. All five live synthetic transactions and the recurring template remained, and SQLite integrity and foreign-key checks passed. Simulator UI checks covered bulk analytics edits, recurrence across two launches, Android Ledger export preview, Share Studio through the Share extension into a Vision draft, and encrypted Files backups using the same bookmark and Keychain passphrase after relaunch. The verification run passed 180 XCTest cases and 323 Kotlin/Native cases. [Simulator screenshots](pr-assets/ios-parity)

The same simulator later upgraded the ledger to v15. A new Sample Business profile started with no transactions, held one synthetic purchase, and returned to zero after explicit erasure. Personal retained its six live test transactions and both databases passed SQLite integrity and foreign-key checks. An Android receipt retry attached its PDF to the existing transaction without adding a duplicate. The synthetic PDF opened in transaction details. The template editor saved a JOD message shape after the user chose its decimal separator. The final gate passed 190 XCTest cases, 348 Kotlin/Native cases and `./init.sh`.

The v16 upgrade preserved the six Personal fixture transactions. Selecting Sample Work from a two-profile Android file imported its 20 synthetic transactions into Sample Business and left the excluded transaction out of both ledgers. SQLite integrity and foreign-key checks passed for both profiles. Spending Insights opened the supporting November Shopping transactions and the three earlier comparison months. A loopback Webhook accepted the synthetic payload, and a loopback AI relay received read results, a rejected write, and a connection close when PennyWise left the foreground. The final gate passed 210 XCTest cases, 372 Kotlin/Native cases and `./init.sh`.

[iOS intents]: ../iosApp/iosApp/App/PennyWiseIntents.swift
[Android tracking]: ../app/src/main/java/com/pennywiseai/tracker/presentation/settings/SettingsTrackingPage.kt
[SMS importer]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/domain/usecase/ImportBankSmsUseCase.kt
[iOS setup]: ../iosApp/iosApp/Screens/Settings/BankSmsSetupScreen.swift
[iOS statements]: ../iosApp/iosApp/Extensions/StatementImportService.swift
[Android statements]: ../app/src/main/java/com/pennywiseai/tracker/data/statement/ImportStatementUseCase.kt
[Android PDF formats]: ../app/src/main/java/com/pennywiseai/tracker/data/statement/PdfParserFactory.kt
[Shared statement import]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/domain/usecase/ImportStatementUseCase.kt
[iOS backups]: ../iosApp/iosApp/Screens/Settings/ExportImportManager.swift
[Snapshot model]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/data/backup/SharedBackupSnapshot.kt
[Android backup contract]: backup-format.md
[Android backup crypto]: ../app/src/main/java/com/pennywiseai/tracker/data/backup/BackupCrypto.kt
[iOS transactions]: ../iosApp/iosApp/Screens/Transactions
[Android transactions]: ../app/src/main/java/com/pennywiseai/tracker/presentation/transactions
[iOS accounts]: ../iosApp/iosApp/Screens/Accounts
[iOS rates]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/data/repository/RoomSharedExchangeRateRepository.kt
[Android accounts]: ../app/src/main/java/com/pennywiseai/tracker/presentation/accounts
[Android rates]: ../feature/exchangerates
[iOS rule evaluator]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/domain/rules/SharedRuleEvaluator.kt
[Android rules]: ../app/src/main/java/com/pennywiseai/tracker/domain/service/RuleEngine.kt
[Android rule reference]: rules.md
[iOS budgets]: ../iosApp/iosApp/Screens/Budgets
[Android budgets]: ../app/src/main/java/com/pennywiseai/tracker/presentation/budgetgroups
[Android spending calculations]: ../app/src/main/java/com/pennywiseai/tracker/domain/spending
[iOS subscriptions]: ../iosApp/iosApp/Screens/Subscriptions
[Android recurring]: ../app/src/main/java/com/pennywiseai/tracker/presentation/recurring
[Android subscriptions]: ../app/src/main/java/com/pennywiseai/tracker/presentation/subscriptions
[iOS planning entry points]: ../iosApp/iosApp/Screens/Settings/SettingsScreen.swift
[Android goals]: ../app/src/main/java/com/pennywiseai/tracker/presentation/goals
[Android loans]: ../app/src/main/java/com/pennywiseai/tracker/presentation/loans
[Android groups]: ../app/src/main/java/com/pennywiseai/tracker/presentation/groups
[Android reimbursements]: ../app/src/main/java/com/pennywiseai/tracker/presentation/reimbursements
[iOS analytics]: ../iosApp/iosApp/Screens/Analytics
[Android analytics]: ../app/src/main/java/com/pennywiseai/tracker/presentation/analytics
[Android insights]: ../app/src/main/java/com/pennywiseai/tracker/presentation/insights
[Android reviews]: ../app/src/main/java/com/pennywiseai/tracker/presentation/review
[Android sharing]: ../app/src/main/java/com/pennywiseai/tracker/presentation/share
[iOS settings]: ../iosApp/iosApp/Screens/Settings
[Android personalization]: ../app/src/main/java/com/pennywiseai/tracker/presentation/settings/SettingsPersonalizationPages.kt
[Android profiles]: ../app/src/main/java/com/pennywiseai/tracker/data/repository/ProfileRepository.kt
[Android widgets]: ../app/src/main/java/com/pennywiseai/tracker/widget
[Android workers]: ../app/src/main/java/com/pennywiseai/tracker/worker
[iOS chat]: ../iosApp/iosApp/Screens/Chat
[Android AI tools]: ../app/src/main/java/com/pennywiseai/tracker/data/service/PennyWiseTools.kt
[AI Access design]: ai-access.md
[Webhooks design]: webhooks.md
[Architecture]: architecture.md
[iOS database]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/data/local/SharedDatabase.kt
[Android database]: ../app/src/main/java/com/pennywiseai/tracker/data/database/PennyWiseDatabase.kt
[iOS facade]: ../shared/src/commonMain/kotlin/com/pennywiseai/shared/PennyWiseSharedFacade.kt
[Xcode project]: ../iosApp/iosApp.xcodeproj/project.pbxproj
[Current CI]: ../.github/workflows/test.yml
[Shared Gradle]: ../shared/build.gradle.kts
[Parser Gradle]: ../parser-core/build.gradle.kts
[Database migrations]: database-migrations.md
[Apple Message triggers]: https://support.apple.com/en-bh/guide/shortcuts/apdd711f9dff/ios
[Apple automation settings]: https://support.apple.com/guide/shortcuts/add-automations-apdfbdbd7123/ios
[Apple Wallet trigger]: https://support.apple.com/en-ae/guide/shortcuts/apd65c67538a/ios
[Apple message filtering]: https://developer.apple.com/documentation/identitylookup/sms-and-mms-message-filtering
[Apple carrier messaging]: https://developer.apple.com/documentation/telephonymessagingkit
[Apple FinanceKit]: https://developer.apple.com/financekit/
[Apple background execution]: https://developer.apple.com/documentation/backgroundtasks/choosing-background-strategies-for-your-app
[Apple App Review]: https://developer.apple.com/app-store/review/guidelines/
[Apple controls]: https://developer.apple.com/documentation/widgetkit/creating-controls-to-perform-actions-across-the-system
[Apple extensions]: https://developer.apple.com/documentation/technologyoverviews/app-extensions
[Apple app groups]: https://developer.apple.com/documentation/xcode/configuring-app-groups
[Apple widget privacy]: https://developer.apple.com/documentation/widgetkit/creating-a-widget-extension
[Apple system model]: https://developer.apple.com/documentation/foundationmodels/systemlanguagemodel
[Apple model languages]: https://developer.apple.com/documentation/foundationmodels/supporting-languages-and-locales-with-foundation-models
[Apple speech]: https://developer.apple.com/documentation/speech/sfspeechrecognizer/supportsondevicerecognition
