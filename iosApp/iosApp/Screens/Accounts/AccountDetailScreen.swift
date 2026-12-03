import Shared
import SwiftUI
import UIKit

struct AccountDetailScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject private var appLock = AppLockManager.shared
    @State var bankName: String
    let accountLast4: String
    @ObservedObject var viewModel: AccountsViewModel
    @State private var showEditSheet = false
    @State private var showLowBalanceAlert = false
    @State private var selectedTransaction: SharedRecentTransactionItem?
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpacing.lg) {
                balanceCard
                if let account = currentAccount, account.isCreditCard, !account.accountLast4.isEmpty {
                    VStack(alignment: .leading, spacing: AppSpacing.md) {
                        if let card = viewModel.cards.first(where: {
                            $0.bankName == account.bankName && $0.cardLast4 == account.accountLast4 &&
                                $0.cardType == "CREDIT" && $0.currency == account.currency
                        }) {
                            CardStatementSummary(
                                settings: card.statementSettings, currency: account.currency,
                                outstanding: account.balanceMinor, reportedCredit: card.reportedCredit
                            )
                            NavigationLink {
                                CardStatementPaymentsScreen(facade: viewModel.facade, bankName: account.bankName,
                                                           last4: account.accountLast4, currency: account.currency)
                            } label: {
                                Label("Statement Payments", systemImage: "creditcard.and.123")
                            }
                        }
                        NavigationLink {
                            CardStatementScreen(
                                facade: viewModel.facade, bankName: account.bankName, last4: account.accountLast4,
                                currency: account.currency, onSave: viewModel.loadAccounts
                            )
                        } label: {
                            Label("Card Schedule & Limit", systemImage: "calendar")
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(AppSpacing.md)
                    .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
                }
                if let account = currentAccount {
                    if account.supportsLowBalanceAlert {
                        Button {
                            showLowBalanceAlert = true
                        } label: {
                            HStack {
                                Label("Low Balance Alert", systemImage: "bell.badge")
                                Spacer()
                                if let threshold = account.lowBalanceThresholdMinor?.int64Value {
                                    MoneyText(minorUnits: threshold, currency: account.currency)
                                        .foregroundStyle(.secondary)
                                } else {
                                    Text("Off").foregroundStyle(.secondary)
                                }
                            }
                            .padding(AppSpacing.md)
                            .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
                        }
                    }
                    NavigationLink {
                        BalanceHistoryScreen(account: account)
                    } label: {
                        Label("Balance History", systemImage: "clock.arrow.circlepath")
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(AppSpacing.md)
                            .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
                    }
                }

                transactionsSection
            }
            .padding(.horizontal, AppSpacing.md)
            .padding(.top, AppSpacing.sm)
            .padding(.bottom, AppSpacing.xl)
        }
        .navigationTitle(bankName)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                if let account = currentAccount {
                    let identity = HomeAccountPreferences.Identity(account)
                    let isMain = viewModel.homePreferences.main == identity
                    let isHidden = viewModel.homePreferences.hidden.contains(identity)
                    Menu {
                        if !account.isCreditCard {
                            Button(isMain ? "Unpin Main Account" : "Set as Main Account", systemImage: isMain ? "pin.slash" : "pin") {
                                viewModel.toggleMainAccount(account)
                            }
                        }
                        Button(isHidden ? "Show on Home" : "Hide from Home", systemImage: isHidden ? "eye" : "eye.slash") {
                            viewModel.toggleHomeVisibility(account)
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                            .accessibilityLabel("Home account settings")
                    }
                }
                Button {
                    showEditSheet = true
                } label: {
                    Image(systemName: "pencil")
                }
            }
        }
        .onAppear {
            viewModel.loadAccounts()
            viewModel.loadAccountTransactions(
                bankName: bankName,
                accountLast4: accountLast4
            )
        }
        .sheet(isPresented: $showEditSheet) {
            NavigationStack {
                AddEditAccountScreen(
                    viewModel: viewModel,
                    editAccount: currentAccount,
                    onSave: { savedBank in
                        viewModel.loadAccounts()
                        bankName = savedBank
                        viewModel.loadAccountTransactions(
                            bankName: bankName,
                            accountLast4: accountLast4
                        )
                    }
                )
            }
        }
        .sheet(item: $selectedTransaction) { item in
            TransactionDetailSheet(item: item, onUpdate: {
                // A manual account's balance follows its transactions, so reload it too.
                viewModel.loadAccounts()
                viewModel.loadAccountTransactions(bankName: bankName, accountLast4: accountLast4)
            })
        }
        .sheet(isPresented: $showLowBalanceAlert) {
            if let account = currentAccount, account.supportsLowBalanceAlert, !appLock.isLocked {
                LowBalanceAlertEditor(account: account, facade: viewModel.facade, onSave: viewModel.loadAccounts)
            }
        }
        .onChange(of: appLock.isLocked) { locked in
            if locked { showLowBalanceAlert = false }
        }
    }

    private var currentAccount: SharedAccountItem? {
        viewModel.accounts.first {
            $0.bankName == bankName && $0.accountLast4 == accountLast4
        }
    }

    // MARK: - Balance Card

    @ViewBuilder
    private var balanceCard: some View {
        VStack(spacing: AppSpacing.md) {
            HStack(spacing: AppSpacing.md) {
                Image(systemName: currentAccount?.isCreditCard == true
                      ? "creditcard.fill" : "building.columns.fill")
                    .font(.title2)
                    .foregroundStyle(.blue)

                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    Text(bankName)
                        .font(AppTypography.headline)
                    HStack(spacing: AppSpacing.xs) {
                        Text("••\(accountLast4)")
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                        if let type = currentAccount?.accountType {
                            AccountTypeBadge(type: type)
                        }
                    }
                }

                Spacer()
            }

            Divider()

            VStack(spacing: AppSpacing.xs) {
                Text(currentAccount?.isCreditCard == true ? "Outstanding" : "Balance")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                MoneyText(
                    minorUnits: currentAccount?.balanceMinor ?? 0,
                    currency: currentAccount?.currency ?? CurrencyManager.shared.displayCurrency
                )
                .font(AppTypography.amountLarge)
            }

            if let account = currentAccount {
                if let threshold = account.lowBalanceThresholdMinor, account.balanceMinor <= threshold.int64Value {
                    Label("Balance is at or below your alert threshold", systemImage: "exclamationmark.triangle")
                        .font(AppTypography.caption)
                        .foregroundStyle(.orange)
                        .hiddenWhileAmountsHidden()
                }
                Text("Last updated: \(Date(epochMillis: account.lastUpdatedEpochMillis).formatted(as: "dd MMM yyyy, HH:mm"))")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.tertiary)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(AppSpacing.lg)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.large))
    }

    // MARK: - Transactions Section

    @ViewBuilder
    private var transactionsSection: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            HStack {
                Text("Transactions")
                    .font(AppTypography.headline)
                Spacer()
                Text("\(viewModel.detailTransactions.count)")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }

            if viewModel.detailTransactions.isEmpty {
                EmptyStateView(
                    title: "No Transactions",
                    systemImage: "tray",
                    message: "Transactions for this account will show here."
                )
            } else {
                ForEach(viewModel.detailTransactions, id: \.transactionId) { item in
                    Button { selectedTransaction = item } label: {
                        TransactionRow(item: item)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }
}

private struct LowBalanceAlertEditor: View {
    let account: SharedAccountItem
    let facade: PennyWiseSharedFacade
    let onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @State private var text = ""
    @State private var error: String?
    @State private var saving = false
    @State private var needsNotificationPermission = false
    private let original: AmountFormatter.ExistingEntry?

    init(account: SharedAccountItem, facade: PennyWiseSharedFacade, onSave: @escaping () -> Void) {
        self.account = account
        self.facade = facade
        self.onSave = onSave
        let original = account.lowBalanceThresholdMinor.map {
            AmountFormatter.ExistingEntry(minorUnits: $0.int64Value, currency: account.currency)
        }
        self.original = original
        _text = State(initialValue: original?.text ?? "")
    }

    private var isBlank: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    private var threshold: Int64? {
        guard !isBlank else { return nil }
        return original?.unchangedMinorUnits(field: text, currency: account.currency)
            ?? AmountFormatter.minorUnits(field: text, currency: account.currency)
    }

    private var invalid: Bool { !isBlank && (threshold == nil || (threshold ?? 0) < 0) }
    private var covered: Bool { appLock.isLocked || (appLock.appLockEnabled && scenePhase != .active) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("Current balance") {
                        MoneyText(minorUnits: account.balanceMinor, currency: account.currency)
                    }
                    LabeledContent("Balance threshold") {
                        TextField(account.currency, text: $text)
                            .keyboardType(.decimalPad)
                            .multilineTextAlignment(.trailing)
                    }
                    if invalid {
                        Text(AmountFormatter.entryProblem(field: text, currency: account.currency)
                             ?? String(localized: "Enter zero or a positive amount."))
                            .foregroundStyle(.red)
                    }
                } footer: {
                    Text("PennyWise can notify you when a bank message takes this account from above the threshold to at or below it. Leave the field blank to turn the alert off.")
                }
                if let error { Text(error).foregroundStyle(.red) }
                if needsNotificationPermission {
                    Section {
                        Button("Allow Notifications in Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                    } footer: {
                        Text("The threshold is saved. Allow notifications to receive low balance alerts.")
                    }
                }
            }
            .navigationTitle("Low Balance Alert")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await save() } }.disabled(invalid || saving)
                }
            }
            .disabled(saving)
        }
        .accessibilityHidden(covered)
        .allowsHitTesting(!covered)
        .overlay {
            if covered { Rectangle().fill(.background).ignoresSafeArea() }
        }
    }

    @MainActor private func save() async {
        guard !saving, !invalid else { return }
        saving = true
        defer { saving = false }
        do {
            try await facade.setLowBalanceAlert(bankName: account.bankName, accountLast4: account.accountLast4,
                                                currency: account.currency, thresholdMinor: threshold.map { KotlinLong(value: $0) })
            onSave()
            if threshold != nil, !(await BudgetAlerts.requestNotificationPermission()) {
                needsNotificationPermission = true
                return
            }
            dismiss()
        } catch {
            self.error = String(localized: "Couldn’t save this balance alert. Open the account again and retry.")
        }
    }
}

private struct BalanceHistoryScreen: View {
    let account: SharedAccountItem
    private let facade = PennyWiseSharedFacade.companion.shared
    @State private var checkpoints: [SharedBalanceCheckpoint] = []
    @State private var hasMore = true
    @State private var loading = true
    @State private var loadFailed = false

    var body: some View {
        List {
            Section {
                ForEach(checkpoints, id: \.id) { checkpoint in
                    LabeledContent {
                        AmountText(amountMinor: checkpoint.balanceMinor, currency: checkpoint.currency)
                    } label: {
                        Text(Date(epochMillis: checkpoint.timestampEpochMillis), format: .dateTime.year().month().day().hour().minute())
                    }
                }
                if loading {
                    ProgressView()
                } else if loadFailed {
                    Button("Retry loading balances") { Task { await loadNextPage() } }
                } else if checkpoints.isEmpty {
                    Text("No balance checkpoints")
                        .foregroundStyle(.secondary)
                } else if hasMore {
                    Button("Load more") { Task { await loadNextPage() } }
                }
            } footer: {
                Text("Shows saved balance checkpoints for this account. The current balance can also reflect transactions added since the latest checkpoint.")
            }
        }
        .navigationTitle("Balance History")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if checkpoints.isEmpty { await loadNextPage() }
        }
    }

    private func loadNextPage() async {
        loading = true
        defer { loading = false }
        do {
            let more = try await facade.accountBalanceHistory(
                bankName: account.bankName, accountLast4: account.accountLast4,
                beforeTime: checkpoints.last?.timestampEpochMillis ?? .max,
                beforeId: checkpoints.last?.id ?? .max
            )
            checkpoints.append(contentsOf: more)
            loadFailed = false
            hasMore = more.count == 50
        } catch {
            loadFailed = true
        }
    }
}
