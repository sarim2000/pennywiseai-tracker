import SwiftUI
import PDFKit
import Shared

struct SettingsScreen: View {
    @ObservedObject private var appLockManager = AppLockManager.shared
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @StateObject private var exportImportManager = ExportImportManager()
    @State private var showingDocumentPicker = false
    @State private var showingStatementPicker = false
    @State private var statementImportResult: String? = nil
    @Environment(\.isAmoledActive) private var isAmoled
    @Environment(\.scenePhase) private var scenePhase
    @State private var aiStatus = OnDeviceAI.status
    @State private var unrecognizedCount = 0

    var body: some View {
        List {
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
            }

            // MARK: - Data Management

            Section("Data Management") {
                NavigationLink {
                    CategoriesScreen(facade: PennyWiseSharedFacade.companion.shared)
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
                            Text("Import Bank Statement")
                                .font(AppTypography.body)
                            Text("Import GPay, PhonePe, or slice PDF")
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

                Button {
                    exportImportManager.exportBackup()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text("Export Backup")
                                .font(AppTypography.body)
                            Text("Save your data as a JSON file")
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
                            Text("Restore from a backup file")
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

            // MARK: - Support

            Section("Support") {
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
                unrecognizedCount = Int(PennyWiseSharedFacade.companion.shared.countUnrecognizedSms())
            }
        }
        // Back from the list, or a Shortcut held one while the app was away.
        .onAppear { unrecognizedCount = Int(PennyWiseSharedFacade.companion.shared.countUnrecognizedSms()) }
        .sheet(isPresented: $showingDocumentPicker) {
            DocumentPicker { url in
                exportImportManager.importBackup(from: url)
            }
        }
        .sheet(isPresented: $showingStatementPicker) {
            PDFDocumentPicker { url in
                importBankStatement(from: url)
            }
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
        .alert("Replace Your Data?", isPresented: Binding(
            get: { exportImportManager.pendingRestore != nil },
            set: { if !$0 { exportImportManager.pendingRestore = nil } }
        )) {
            Button("Replace", role: .destructive) { exportImportManager.confirmRestore() }
            Button("Cancel", role: .cancel) { exportImportManager.pendingRestore = nil }
        } message: {
            if let pending = exportImportManager.pendingRestore {
                Text(pending.message)
            }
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

    private func importBankStatement(from url: URL) {
        statementImportResult = StatementImportService.importPDF(at: url)
    }
}
