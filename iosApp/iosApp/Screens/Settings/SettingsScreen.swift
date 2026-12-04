import SwiftUI
import Shared

struct SettingsScreen: View {
    @ObservedObject private var profiles = LocalProfilesStore.shared
    private let facade = PennyWiseSharedFacade.companion.shared
    @ObservedObject private var appLockManager = AppLockManager.shared
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @AppStorage(WidgetSnapshotPublisher.enabledKey) private var widgetFinancialDetailsEnabled = false
    @AppStorage(BudgetAlerts.enabledKey) private var budgetAlertsEnabled = false
    @State private var budgetNotificationsEnabled = false
    @State private var updatingBudgetNotifications = false
    @State private var budgetNotificationPermissionDenied = false
    @StateObject private var exportImportManager = ExportImportManager()
    @State private var showingDocumentPicker = false
    @State private var showingStatementPicker = false
    @State private var statementDocument: StatementDocument?
    @State private var statementImportResult: String? = nil
    @Environment(\.isAmoledActive) private var isAmoled
    @Environment(\.scenePhase) private var scenePhase
    @State private var aiStatus = OnDeviceAI.status
    @State private var unrecognizedCount = 0
    @State private var backupPassphrase = ""
    @State private var showingBackupProtection = false
    @State private var pendingBackupExport: BackupProtectionSheet.Selection?

    var body: some View {
        List {
            Section("Profiles") {
                NavigationLink {
                    LocalProfilesScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Local Profiles")
                            MaskedText(profiles.activeProfile.name)
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "person.crop.rectangle.stack")
                            .foregroundStyle(.blue)
                    }
                }
            }
            // MARK: - Personalization

            Section("Personalization") {
                NavigationLink {
                    AppearanceScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Appearance")
                                .font(AppTypography.body)
                            Text("Theme, accent color, dark mode")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "paintbrush.fill")
                            .foregroundStyle(.orange)
                    }
                }

                // The picker existed but nothing navigated to it, so every user
                // was stuck on the INR default for display formatting.
                NavigationLink {
                    CurrencyPickerScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Currency")
                                .font(AppTypography.body)
                            Text("Default currency for totals and new entries")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "banknote.fill")
                            .foregroundStyle(.green)
                    }
                }

                NavigationLink {
                    ExchangeRatesScreen()
                } label: {
                    Label("Exchange Rates", systemImage: "arrow.left.arrow.right.circle.fill")
                }
            }

            // MARK: - PennyWise AI

            // Only when the phone can run it but Apple Intelligence is off or not ready;
            // an ineligible phone never hears about it.
            if case .needsSetup(let explanation) = aiStatus {
                Section("PennyWise AI") {
                    Button {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    } label: {
                        Label {
                            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                                Text("Turn on Apple Intelligence")
                                    .font(AppTypography.body)
                                Text(explanation)
                                    .font(AppTypography.caption)
                                    .foregroundStyle(.secondary)
                            }
                        } icon: {
                            Image(systemName: "sparkles")
                                .foregroundStyle(.purple)
                        }
                    }
                }
            }

            // MARK: - Planning

            Section("Planning") {
                NavigationLink {
                    BudgetListScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Budgets")
                                .font(AppTypography.body)
                            Text("Set spending limits by category")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "chart.pie.fill")
                            .foregroundStyle(.green)
                    }
                }
                Toggle(isOn: $budgetAlertsEnabled) {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Budget Alerts")
                            Text("Show an in-app notice when a spending budget reaches 80% or its limit.")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "bell.badge").foregroundStyle(.green)
                    }
                }
                if budgetAlertsEnabled {
                    Toggle(isOn: Binding(
                        get: { budgetNotificationsEnabled },
                        set: { enabled in Task { await updateBudgetNotifications(enabled) } }
                    )) {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Budget Notifications")
                            Text("Show a notification if a Shortcuts bank message reaches a budget threshold while PennyWise is closed.")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .disabled(updatingBudgetNotifications)
                    .onAppear { budgetNotificationsEnabled = BudgetAlerts.notificationsEnabled(facade.profileId) }
                    if budgetNotificationPermissionDenied {
                        Button("Allow Notifications in Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                    }
                }

                NavigationLink {
                    LedgerSummaryReminderSettings(facade: facade)
                } label: {
                    Label("Spending Summary Reminders", systemImage: "calendar.badge.clock")
                }

                NavigationLink {
                    SubscriptionsScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Subscriptions")
                                .font(AppTypography.body)
                            Text("Track recurring payments")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "repeat")
                            .foregroundStyle(.indigo)
                    }
                }

                NavigationLink {
                    GoalsScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Savings Goals")
                                .font(AppTypography.body)
                            Text("Save toward an amount")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "target")
                            .foregroundStyle(.mint)
                    }
                }

                NavigationLink {
                    LoansScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Loans")
                                .font(AppTypography.body)
                            Text("Money you lent or borrowed")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "arrow.left.arrow.right")
                            .foregroundStyle(.orange)
                    }
                }

                NavigationLink {
                    TripsScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Trips")
                                .font(AppTypography.body)
                            Text("What a trip cost, per currency")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "airplane")
                            .foregroundStyle(.cyan)
                    }
                }

                NavigationLink {
                    ReimbursementsScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Reimbursements")
                                .font(AppTypography.body)
                            Text("Expenses someone pays you back")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "clock.arrow.circlepath")
                            .foregroundStyle(.purple)
                    }
                }

                NavigationLink {
                    TrackingAchievementsScreen()
                } label: {
                    Label("Achievements", systemImage: "medal")
                }

                NavigationLink {
                    SpendingChallengesScreen()
                } label: {
                    Label("Spending Challenges", systemImage: "flag.checkered")
                }
            }

            // MARK: - Data Management

            Section("Data Management") {
                NavigationLink {
                    CategoriesScreen(facade: facade)
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Categories")
                                .font(AppTypography.body)
                            Text("Manage expense and income categories")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "square.grid.2x2.fill")
                            .foregroundStyle(.purple)
                    }
                }

                NavigationLink {
                    AccountListScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Accounts")
                                .font(AppTypography.body)
                            Text("Manage bank accounts and cards")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "building.columns.fill")
                            .foregroundStyle(.blue)
                    }
                }

                NavigationLink {
                    RulesScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Smart Rules")
                                .font(AppTypography.body)
                            Text("Auto-categorize transactions")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "wand.and.stars")
                            .foregroundStyle(.pink)
                    }
                }

                Button {
                    showingStatementPicker = true
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Import Statement")
                                .font(AppTypography.body)
                            Text("Preview PDF, CSV or Excel statements")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "doc.text.magnifyingglass")
                            .foregroundStyle(.orange)
                    }
                }
                // Action rows read like the NavigationLink rows around them:
                // primary title, secondary subtitle, not accent-tinted text.
                .tint(.primary)

                NavigationLink {
                    BankSmsSetupScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Auto-add bank SMS")
                                .font(AppTypography.body)
                            Text("Save bank texts with a Shortcuts automation")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "message.fill")
                            .foregroundStyle(.green)
                    }
                }

                NavigationLink {
                    UnrecognizedSmsScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Unrecognized bank messages")
                                .font(AppTypography.body)
                            Text(unrecognizedCount == 0
                                ? "Bank texts PennyWise couldn't read"
                                : "\(unrecognizedCount) waiting to be added")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "questionmark.bubble.fill")
                            .foregroundStyle(.green)
                    }
                }

                NavigationLink {
                    BankMessageAccountsScreen()
                } label: {
                    Label("Bank Message Accounts", systemImage: "building.columns")
                }

                NavigationLink {
                    TaughtBankSmsScreen()
                } label: {
                    Label("Bank Message Templates", systemImage: "text.badge.plus")
                }

                Button {
                    showingBackupProtection = true
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Export Backup")
                                .font(AppTypography.body)
                            Text("Save an encrypted or plain backup with receipts")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "square.and.arrow.up")
                            .foregroundStyle(.teal)
                    }
                }
                .tint(.primary)
                .disabled(exportImportManager.isExporting)

                Button {
                    showingDocumentPicker = true
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Import Backup")
                                .font(AppTypography.body)
                            Text("Restore iOS data or merge an Android backup")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "square.and.arrow.down")
                            .foregroundStyle(.teal)
                    }
                }
                .tint(.primary)
                .disabled(exportImportManager.isImporting)

                NavigationLink {
                    FolderBackupScreen()
                } label: {
                    Label("Automatic Folder Backups", systemImage: "folder.badge.clock")
                }
            }

            // MARK: - Privacy & Security

            Section("Privacy & Security") {
                Toggle(isOn: $amountsHidden) {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Hide Amounts")
                                .font(AppTypography.body)
                            Text("Show •••• instead of figures. Edit forms still show the amount you're editing.")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "eye.slash.fill")
                            .foregroundStyle(.gray)
                    }
                }

                Toggle(isOn: $widgetFinancialDetailsEnabled) {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Show Financial Details in Widgets")
                            Text("Widgets hide these details when App Lock or Hide Amounts is on.")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "rectangle.grid.1x2")
                            .foregroundStyle(.blue)
                    }
                }

                if appLockManager.canUseBiometric {
                    Toggle(isOn: $appLockManager.appLockEnabled) {
                        Label {
                            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                                Text("App Lock")
                                    .font(AppTypography.body)
                                Text("Require \(appLockManager.biometricType) to open")
                                    .font(AppTypography.caption)
                                    .foregroundStyle(.secondary)
                            }
                        } icon: {
                            Image(systemName: "lock.fill")
                                .foregroundStyle(.red)
                        }
                    }

                    if appLockManager.appLockEnabled {
                        Picker(selection: $appLockManager.lockTimeoutMinutes) {
                            Text("Immediately").tag(0)
                            Text("After 1 minute").tag(1)
                            Text("After 5 minutes").tag(5)
                            Text("After 15 minutes").tag(15)
                        } label: {
                            Label {
                                Text("Lock Timeout")
                                    .font(AppTypography.body)
                            } icon: {
                                Image(systemName: "clock.fill")
                                    .foregroundStyle(.red)
                            }
                        }
                    }
                }
            }

            if WebhookAccess.isAvailable || AIRelayAccess.isAvailable {
                Section("Integrations") {
                    if WebhookAccess.isAvailable {
                        NavigationLink {
                            WebhooksScreen(facade: facade)
                        } label: {
                            Label("Webhooks", systemImage: "arrow.up.right.square")
                        }
                    }
                    if AIRelayAccess.isAvailable {
                        NavigationLink {
                            AIRelayScreen(facade: facade)
                        } label: {
                            Label("AI Access", systemImage: "link.circle")
                        }
                    }
                }
            }

            // MARK: - Support

            Section("Support") {
                NavigationLink {
                    ParserReportScreen()
                } label: {
                    Label("Report Bank Parser Issue", systemImage: "envelope.badge.shield.half.filled")
                }
                NavigationLink {
                    FAQScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("FAQ")
                                .font(AppTypography.body)
                            Text("Frequently asked questions")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "questionmark.circle.fill")
                            .foregroundStyle(.blue)
                    }
                }

                Button {
                    if let url = URL(string: AppLinks.newIssue) {
                        UIApplication.shared.open(url)
                    }
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Report an Issue")
                                .font(AppTypography.body)
                                .foregroundStyle(.primary)
                            Text("Open a bug report on GitHub")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "ladybug.fill")
                            .foregroundStyle(.orange)
                    }
                }
                .tint(.primary)
            }

            // MARK: - About

            Section("About") {
                NavigationLink {
                    AboutScreen()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("About PennyWise")
                                .font(AppTypography.body)
                            Text("Version, links, and credits")
                                .font(AppTypography.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "info.circle.fill")
                            .foregroundStyle(.gray)
                    }
                }
            }
        }
        .scrollContentBackground(isAmoled ? .hidden : .visible)
        .background(isAmoled ? AppColors.amoledBackground : Color.clear)
        .navigationTitle("Settings")
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                aiStatus = OnDeviceAI.status
                unrecognizedCount = Int(facade.countUnrecognizedSms())
            }
        }
        // Back from the list, or a Shortcut held one while the app was away.
        .onAppear { unrecognizedCount = Int(facade.countUnrecognizedSms()) }
        .sheet(isPresented: $showingDocumentPicker) {
            DocumentPicker { url in
                exportImportManager.importBackup(from: url)
            }
        }
        .sheet(isPresented: $showingBackupProtection, onDismiss: {
            guard let selection = pendingBackupExport else { return }
            pendingBackupExport = nil
            if !appLockManager.isLocked {
                exportImportManager.exportBackup(passphrase: selection.passphrase, format: selection.format)
            }
        }) {
            BackupProtectionSheet { mode in pendingBackupExport = mode }
        }
        .onChange(of: appLockManager.isLocked) { locked in
            guard locked else { return }
            pendingBackupExport = nil
            showingBackupProtection = false
            backupPassphrase = ""
            exportImportManager.cancelPassphrase()
            exportImportManager.discardPortableExport()
        }
        .sheet(item: $exportImportManager.portableExport, onDismiss: exportImportManager.discardPortableExport) { export in
            NavigationStack {
                Form {
                    Section("Included") { Text(export.summary) }
                    if !export.omitted.isEmpty {
                        Section("Omitted") { Text(export.omitted) }
                    }
                    Section {
                        ShareLink(item: export.url) {
                            Label("Save or Share", systemImage: "square.and.arrow.up")
                        }
                    } footer: {
                        Text("Import with Merge on Android. Match the time zone used to export this file (\(export.zone)).")
                    }
                }
                .navigationTitle("Android Export Preview")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Done") { exportImportManager.portableExport = nil }
                    }
                }
            }
        }
        .fileImporter(isPresented: $showingStatementPicker, allowedContentTypes: StatementDocument.contentTypes) { result in
            switch result {
            case .success(let url): statementDocument = StatementDocument(url: url)
            case .failure(let error): statementImportResult = error.localizedDescription
            }
        }
        .sheet(item: $statementDocument) { document in
            StatementImportFlow(document: document) { statementImportResult = $0 }
        }
        .sheet(item: $statementDocument) { document in
            StatementImportFlow(document: document) { statementImportResult = $0 }
        }
        .alert("Import Result", isPresented: Binding(
            get: { statementImportResult != nil },
            set: { if !$0 { statementImportResult = nil } }
        )) {
            Button("OK") { statementImportResult = nil }
        } message: {
            if let result = statementImportResult {
                Text(result)
            }
        }
        .alert("Can't Import Backup", isPresented: Binding(
            get: { exportImportManager.importRefusal != nil },
            set: { if !$0 { exportImportManager.importRefusal = nil } }
        )) {
            Button("OK") { exportImportManager.importRefusal = nil }
        } message: {
            if let refusal = exportImportManager.importRefusal {
                Text(refusal)
            }
        }
        .sheet(isPresented: Binding(
            get: { exportImportManager.needsPassphrase },
            set: { if !$0 { exportImportManager.cancelPassphrase() } }
        ), onDismiss: { backupPassphrase = "" }) {
            NavigationStack {
                Form {
                    Section {
                        SecureField("Passphrase", text: $backupPassphrase)
                    } footer: {
                        Text("Enter the passphrase used to encrypt this backup.")
                    }
                }
                .navigationTitle("Unlock Backup")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { exportImportManager.cancelPassphrase() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Unlock") {
                            exportImportManager.unlockBackup(passphrase: backupPassphrase)
                            backupPassphrase = ""
                        }
                        .disabled(backupPassphrase.isEmpty || exportImportManager.isImporting)
                    }
                }
            }
        }
        .sheet(isPresented: Binding(
            get: { exportImportManager.pendingRestore != nil || exportImportManager.pendingAndroidSource != nil },
            set: { if !$0 { exportImportManager.cancelRestoreReview() } }
        )) {
            BackupRestoreReview(manager: exportImportManager)
        }
        .overlay {
            if let message = exportImportManager.statusMessage {
                VStack {
                    Spacer()
                    Text(message)
                        .font(AppTypography.caption)
                        .padding(AppSpacing.md)
                        .background(.regularMaterial)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .padding(.bottom, AppSpacing.lg)
                }
                .onTapGesture {
                    exportImportManager.statusMessage = nil
                }
                .onAppear {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 4) {
                        exportImportManager.statusMessage = nil
                    }
                }
            }
        }
    }

    @MainActor private func updateBudgetNotifications(_ enabled: Bool) async {
        guard !updatingBudgetNotifications, facade.isCurrentProfileScope else { return }
        updatingBudgetNotifications = true
        defer { updatingBudgetNotifications = false }
        if enabled {
            let allowed = await BudgetAlerts.requestNotificationPermission()
            guard facade.isCurrentProfileScope, budgetAlertsEnabled else { return }
            budgetNotificationPermissionDenied = !allowed
            if !allowed { return }
        } else {
            budgetNotificationPermissionDenied = false
        }
        await BudgetAlerts.setNotifications(enabled, profileID: facade.profileId)
        budgetNotificationsEnabled = enabled
    }
}

private struct BankMessageAccountsScreen: View {
    @AppStorage private var stored: Data
    @State private var accounts: [SharedAccountItem] = []
    private let facade: PennyWiseSharedFacade

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.facade = facade
        _stored = AppStorage(wrappedValue: Data(), LocalProfilePreferences.key(BankMessagePreferences.storageKey, profileId: facade.profileId))
    }

    var body: some View {
        List {
            Section {
                if accounts.isEmpty {
                    Text("Add an account or import its first bank message to manage it here.")
                }
                ForEach(accounts, id: \.accountKey) { account in
                    let key = BankMessagePreferences.Account(bank: account.bankName, last4: account.accountLast4)
                    Toggle(isOn: allowsMessages(key)) {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text(account.bankName)
                            Text("••\(account.accountLast4) · \(account.currency)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            } footer: {
                Text("Turn an account off to skip new bank messages when PennyWise can identify it.")
            }
        }
        .navigationTitle("Bank Message Accounts")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            accounts = facade.getAllAccounts().filter { !$0.accountLast4.isEmpty }
        }
    }

    private func allowsMessages(_ key: BankMessagePreferences.Account) -> Binding<Bool> {
        Binding(get: {
            !BankMessagePreferences.entries(in: stored).contains {
                $0.bank.caseInsensitiveCompare(key.bank) == .orderedSame && $0.last4 == key.last4
            }
        }, set: { enabled in
            var entries = BankMessagePreferences.entries(in: stored)
            if enabled {
                entries = entries.filter { $0.bank.caseInsensitiveCompare(key.bank) != .orderedSame || $0.last4 != key.last4 }
            } else {
                entries.insert(key)
            }
            if let encoded = try? JSONEncoder().encode(entries) { stored = encoded }
        })
    }
}

private struct BackupProtectionSheet: View {
    struct Selection {
        let passphrase: String?
        let format: BackupExportFormat
    }

    let onExport: (Selection) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var encrypted = true
    @State private var format = BackupExportFormat.iphone
    @State private var passphrase = ""
    @State private var confirmation = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Format", selection: $format) {
                        Text("iPhone Backup").tag(BackupExportFormat.iphone)
                        Text("Android Ledger").tag(BackupExportFormat.android)
                    }
                } footer: {
                    if format == .android {
                        Text("Import with Merge into a fresh Android ledger using the same time zone. If transactions already overlap, check their splits and transfers after import.")
                        Text("This file carries transactions, receipts and supported planning records. Review its coverage before sharing. Choose iPhone Backup for the full iPhone archive.")
                    }
                }
                Section {
                    Toggle("Encrypt backup", isOn: $encrypted)
                    if encrypted {
                        SecureField("Passphrase", text: $passphrase).textContentType(.newPassword)
                        SecureField("Confirm passphrase", text: $confirmation).textContentType(.newPassword)
                    }
                } footer: {
                    if encrypted {
                        Text("Use at least \(AndroidBackupReader.minimumNewPassphraseLength) characters. You’ll need this passphrase to restore the backup.")
                    } else {
                        Text("Anyone who opens an unencrypted backup can read its transactions and receipts.")
                    }
                }
            }
            .navigationTitle("Export Backup")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Export") {
                        onExport(Selection(passphrase: encrypted ? passphrase : nil, format: format))
                        passphrase = ""
                        confirmation = ""
                        dismiss()
                    }
                    .disabled(encrypted && (passphrase.utf16.count < AndroidBackupReader.minimumNewPassphraseLength ||
                                            passphrase != confirmation))
                }
            }
        }
    }
}
