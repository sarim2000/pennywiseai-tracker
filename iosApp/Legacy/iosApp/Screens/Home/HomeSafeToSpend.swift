import Shared
import SwiftUI

struct HomeSafeToSpendCard: View {
    let snapshot: SafeToSpendSnapshot
    let showBreakdown: () -> Void
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        Button(action: showBreakdown) {
            VStack(alignment: .leading, spacing: AppSpacing.sm) {
                HStack {
                    Text("Safe to Spend").font(AppTypography.headline)
                    Spacer()
                    if !amountsHidden {
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                    }
                }
                if amountsHidden {
                    Text("Amounts hidden").font(AppTypography.caption).foregroundStyle(.secondary)
                } else {
                    Text("Through \(CardStatementDate.local(snapshot.through), format: .dateTime.month(.abbreviated).day())")
                        .font(AppTypography.caption).foregroundStyle(.secondary)
                    ForEach(snapshot.currencies, id: \.currency) { row in
                        HStack(alignment: .firstTextBaseline) {
                            Text(row.currency).font(AppTypography.caption)
                            Spacer()
                            if let amount = row.amountMinor?.int64Value {
                                MoneyText(minorUnits: amount, currency: row.currency)
                                    .font(AppTypography.amountMedium)
                                    .foregroundStyle(amount < 0 ? AppColors.expense : .primary)
                            } else {
                                Text("Estimate unavailable").font(AppTypography.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                    if snapshot.currencies.contains(where: \.isPartial) {
                        Label("Some balances or card payments need review", systemImage: "info.circle")
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .padding(AppSpacing.md)
            .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
        }
        .buttonStyle(.plain)
        .disabled(amountsHidden)
        .accessibilityHint(amountsHidden ? Text("") : Text("Shows the accounts, bills, and budget used for this estimate"))
    }
}

struct HomeSafeToSpendBreakdown: View {
    @ObservedObject var viewModel: HomeViewModel
    @ObservedObject private var appLock = AppLockManager.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @StateObject private var accounts = AccountsViewModel()
    @StateObject private var budgets = BudgetViewModel()
    @StateObject private var subscriptions: SubscriptionsViewModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false

    init(viewModel: HomeViewModel) {
        self.viewModel = viewModel
        _subscriptions = StateObject(wrappedValue: SubscriptionsViewModel(facade: viewModel.facade))
    }

    private var activeLedger: Bool {
        let facade = viewModel.facade
        return facade.isCurrentProfileScope && facade.profileId == profiles.activeProfile.id &&
            profiles.pendingErase?.profileID != facade.profileId
    }

    private var needsCover: Bool {
        !activeLedger || amountsHidden || appLock.isLocked || (appLock.appLockEnabled && scenePhase != .active)
    }

    var body: some View {
        NavigationStack {
            List {
                if let snapshot = viewModel.safeToSpend, !snapshot.currencies.isEmpty {
                    ForEach(snapshot.currencies, id: \.currency) { row in
                        breakdown(row, through: snapshot.through)
                    }
                } else {
                    Text("No Safe to Spend estimate available.")
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Safe to Spend")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
            }
            .onAppear { viewModel.refreshSafeToSpend() }
        }
        .accessibilityHidden(needsCover)
        .allowsHitTesting(!needsCover)
        .overlay {
            if needsCover { Color(uiColor: .systemBackground).ignoresSafeArea() }
        }
        .onChange(of: amountsHidden) { if $0 { dismiss() } }
        .onChange(of: appLock.isLocked) { if $0 { dismiss() } }
        .onChange(of: activeLedger) { if !$0 { dismiss() } }
    }

    @ViewBuilder private func breakdown(_ row: SafeToSpendCurrency, through: Int64) -> some View {
        Section {
            subtotal(Text("Recorded cash"), amount: row.balanceMinor, currency: row.currency)
            subtotal(Text("Set aside for known bills"), amount: row.commitmentsMinor, currency: row.currency)
            if let budget = row.budget {
                NavigationLink {
                    BudgetDetailScreen(budgetId: budget.id, viewModel: budgets)
                } label: {
                    VStack(alignment: .leading, spacing: AppSpacing.xs) {
                        LabeledContent("Budget remaining") { MoneyText(minorUnits: budget.remainingMinor, currency: row.currency) }
                        Text("\(budget.name) · Ends \(Date(epochMillis: budget.endEpochMillis - 1), format: .dateTime.month(.abbreviated).day())")
                            .font(AppTypography.caption).foregroundStyle(.secondary)
                    }
                }
            }
            subtotal(Text("Safe to spend"), amount: row.amountMinor, currency: row.currency)
                .font(AppTypography.headline)
            if let perDay = row.perDayMinor?.int64Value {
                LabeledContent("Per day") { MoneyText(minorUnits: perDay, currency: row.currency) }
            }
        } header: {
            Text("\(row.currency) through \(CardStatementDate.local(through), format: .dateTime.month(.abbreviated).day())")
        } footer: {
            if row.isPartial {
                Text("This estimate uses confirmed balances and known bills. Review the missing information before relying on it.")
            }
        }

        if !row.accounts.isEmpty {
            Section("Accounts · \(row.currency)") {
                ForEach(row.accounts, id: \.sourceID) { source in
                    NavigationLink {
                        AccountDetailScreen(bankName: source.account.bankName, accountLast4: source.account.accountLast4, viewModel: accounts)
                    } label: {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            subtotal(Text(verbatim: source.account.sourceLabel), amount: source.amountMinor, currency: row.currency)
                            if source.isTrackingGap {
                                Text("Negative cash balance excluded").font(AppTypography.caption).foregroundStyle(.secondary)
                            } else if source.isExcluded {
                                Text("Hidden from Home").font(AppTypography.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
        }

        if !row.commitments.isEmpty || !row.cardsNeedingStatement.isEmpty {
            Section("Bills · \(row.currency)") {
                ForEach(row.commitments, id: \.id) { bill in
                    NavigationLink {
                        billSource(bill)
                    } label: {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            LabeledContent(bill.name) { MoneyText(minorUnits: bill.amountMinor, currency: bill.currency) }
                            Text("Due \(CardStatementDate.local(bill.dueOn), format: .dateTime.month(.abbreviated).day())")
                                .font(AppTypography.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                ForEach(row.cardsNeedingStatement, id: \.sourceID) { card in
                    NavigationLink {
                        cardSource(bankName: card.bankName, last4: card.last4, currency: card.currency)
                    } label: {
                        Label("Review \(card.bankName) · ••\(card.last4)", systemImage: "creditcard")
                    }
                }
            }
        }
    }

    @ViewBuilder private func billSource(_ bill: SafeToSpendCommitment) -> some View {
        if let card = bill.cardLast4, let bank = bill.bankName {
            cardSource(bankName: bank, last4: card, currency: bill.currency)
        } else if let id = bill.subscriptionId?.int64Value,
                  let subscription = viewModel.facade.getAllSubscriptions().first(where: { $0.id == id }) {
            AddEditSubscriptionScreen(viewModel: subscriptions, editingSubscription: subscription, onSave: viewModel.refreshSafeToSpend)
        } else {
            Text("This bill is no longer available.")
        }
    }

    private func cardSource(bankName: String, last4: String, currency: String) -> some View {
        CardStatementScreen(facade: viewModel.facade, bankName: bankName, last4: last4, currency: currency,
                            onSave: viewModel.refreshSafeToSpend)
    }

    private func subtotal(_ title: Text, amount: KotlinLong?, currency: String) -> some View {
        LabeledContent {
            if let amount = amount?.int64Value {
                MoneyText(minorUnits: amount, currency: currency)
            } else {
                Text("Unavailable").foregroundStyle(.secondary)
            }
        } label: {
            title
        }
    }
}

private extension SafeToSpendAccount {
    var sourceID: String { "\(account.bankName.utf16.count):\(account.bankName):\(account.accountLast4)" }
}

private extension SafeToSpendCardGap {
    var sourceID: String { "\(bankName.utf16.count):\(bankName):\(last4)" }
}

private extension SharedAccountItem {
    var sourceLabel: String { accountLast4.isEmpty ? bankName : "\(bankName) · ••\(accountLast4)" }
}
