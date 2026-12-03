import Shared
import SwiftUI

struct AccountDetailScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @State var bankName: String
    let accountLast4: String
    @ObservedObject var viewModel: AccountsViewModel
    @State private var showEditSheet = false
    @State private var selectedTransaction: SharedRecentTransactionItem?
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpacing.lg) {
                balanceCard
                if let account = currentAccount {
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
            ToolbarItem(placement: .primaryAction) {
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
                    editBankName: bankName,
                    editAccountLast4: accountLast4,
                    editAccount: currentAccount,
                    onSave: {
                        viewModel.loadAccounts()
                        if let updated = viewModel.accounts.first(where: { $0.accountLast4 == accountLast4 }) {
                            bankName = updated.bankName
                        }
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

private struct BalanceHistoryScreen: View {
    let account: SharedAccountItem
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
            let more = try await PennyWiseSharedFacade.companion.shared.accountBalanceHistory(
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
