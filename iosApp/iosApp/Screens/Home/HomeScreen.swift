import Shared
import SwiftUI

extension SharedRecentTransactionItem: @retroactive Identifiable {
    public var id: Int64 { transactionId }
}

struct HomeScreen: View {
    var onSeeAllTransactions: (() -> Void)? = nil

    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject private var themeManager = ThemeManager.shared
    @ObservedObject private var appLock = AppLockManager.shared
    @StateObject private var viewModel = HomeViewModel()
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @AppStorage(HomeSectionOrder.storageKey) private var sectionOrder = ""
    @AppStorage private var homeAccountVisibility: Data?
    @State private var showAddTransaction = false
    @State private var selectedDetail: SharedRecentTransactionItem?
    @State private var appeared = false
    @State private var fabExpanded = false
    @State private var showImportPicker = false
    @State private var statementDocument: StatementDocument?
    @State private var importResult: String?
    @State private var pendingDelete: SharedRecentTransactionItem?
    @State private var showingSafeToSpend = false
    @State private var homeVisible = false
    @Environment(\.isAmoledActive) private var isAmoled
    @Environment(\.scenePhase) private var scenePhase

    init(onSeeAllTransactions: (() -> Void)? = nil) {
        self.onSeeAllTransactions = onSeeAllTransactions
        let profileId = PennyWiseSharedFacade.companion.shared.profileId
        _homeAccountVisibility = AppStorage(LocalProfilePreferences.key(HomeAccountPreferences.storageKey, profileId: profileId))
    }

    @ViewBuilder
    private func homeSection(_ section: HomeSectionOrder) -> some View {
        switch section {
        case .spending:
            SpendingSummaryCard(expense: viewModel.monthlyExpense, income: viewModel.monthlyIncome, net: viewModel.monthlyNet)
        case .safeToSpend:
            if let snapshot = viewModel.safeToSpend, !snapshot.currencies.isEmpty {
                HomeSafeToSpendCard(snapshot: snapshot, showBreakdown: { showingSafeToSpend = true })
            } else if viewModel.safeToSpendUnavailable, !amountsHidden, !viewModel.accounts.isEmpty {
                Button("Retry loading Safe to Spend") { viewModel.refreshSafeToSpend() }
                    .font(AppTypography.caption)
            }
        case .budgets:
            if !viewModel.budgets.isEmpty { BudgetCarousel(budgets: viewModel.budgets) }
        case .accounts:
            if !viewModel.accounts.isEmpty {
                ProfileAccountCarousel(accounts: viewModel.accounts, profileId: viewModel.facade.profileId)
            }
        case .subscriptions:
            if viewModel.subscriptionCount > 0 { subscriptionSummaryCard }
        case .upcomingBills:
            if let bills = viewModel.upcomingBills, !bills.bills.isEmpty { UpcomingBillsCard(upcoming: bills) }
        case .goals:
            if !viewModel.goals.isEmpty { GoalsCard(goals: viewModel.goals) }
        case .transactions:
            recentTransactionsSection
        }
    }

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpacing.lg) {
                    // Greeting Card
                    GreetingCard()
                        .opacity(appeared ? 1 : 0)
                        .offset(y: appeared ? 0 : 10)

                    ForEach(HomeSectionOrder.sections(from: sectionOrder)) { section in
                        homeSection(section)
                            .opacity(appeared ? 1 : 0)
                            .offset(y: appeared ? 0 : 14)
                    }

                    // Error / Import messages
                    statusMessages
                }
                .padding(.horizontal, AppSpacing.md)
                .padding(.top, AppSpacing.sm)
                // Clears the floating + (56pt + its 24pt padding) so the last
                // row and the empty state are never under it.
                .padding(.bottom, 104)
            }
            .refreshable {
                viewModel.loadHome()
            }

            // Floating Add Button
            addButton
        }
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                HideAmountsButton()
            }
        }
        .onAppear {
            homeVisible = true
            viewModel.observeSafeToSpend(active: scenePhase == .active && !appLock.isLocked)
            viewModel.loadHome()
            withAnimation(.easeOut(duration: 0.5).delay(0.1)) {
                appeared = true
            }
        }
        .onDisappear {
            homeVisible = false
            if !showingSafeToSpend { viewModel.observeSafeToSpend(active: false) }
        }
        // Back from the background, possibly on a later day: re-place the bills due.
        .onChange(of: scenePhase) { phase in
            viewModel.observeSafeToSpend(active: (homeVisible || showingSafeToSpend) && phase == .active && !appLock.isLocked)
            if phase == .active { viewModel.loadHome() }
        }
        .onChange(of: appLock.isLocked) { locked in
            if locked { showingSafeToSpend = false }
            viewModel.observeSafeToSpend(active: (homeVisible || showingSafeToSpend) && scenePhase == .active && !locked)
        }
        .onChange(of: amountsHidden) { if $0 { showingSafeToSpend = false } }
        .onChange(of: homeAccountVisibility) { _ in viewModel.refreshSafeToSpend() }
        .sheet(isPresented: $showingSafeToSpend, onDismiss: {
            if !homeVisible { viewModel.observeSafeToSpend(active: false) }
        }) {
            HomeSafeToSpendBreakdown(viewModel: viewModel)
        }
        .onReceive(NotificationCenter.default.publisher(for: .statementImportDidCommit)) { _ in
            viewModel.loadHome()
        }
        .onReceive(NotificationCenter.default.publisher(for: .transactionsDidPost)) { _ in
            viewModel.loadHome()
        }
        // Midnight passed with the app open: the same.
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
            viewModel.loadHome()
        }
        .sheet(isPresented: $showAddTransaction) {
            NavigationStack {
                AddEditTransactionView(facade: viewModel.facade, onSave: {
                    viewModel.loadHome()
                }, showsCancel: true)
            }
        }
        .sheet(item: $selectedDetail) { item in
            TransactionDetailSheet(item: item, onUpdate: { viewModel.loadHome() })
        }
        .fileImporter(
            isPresented: $showImportPicker,
            allowedContentTypes: StatementDocument.contentTypes
        ) { result in
            switch result {
            case .success(let url): statementDocument = StatementDocument(url: url)
            case .failure(let error): importResult = error.localizedDescription
            }
        }
        .sheet(item: $statementDocument) { document in
            StatementImportFlow(document: document) { result in
                importResult = result
                viewModel.loadHome()
            }
        }
        // Same confirmation as the detail screen's Delete.
        .alert(
            "Delete Transaction",
            isPresented: Binding(
                get: { pendingDelete != nil },
                set: { if !$0 { pendingDelete = nil } }
            ),
            presenting: pendingDelete
        ) { item in
            Button("Delete", role: .destructive) {
                viewModel.deleteTransaction(id: item.transactionId)
            }
            Button("Cancel", role: .cancel) {}
        } message: { item in
            let merchant = AmountPrivacy.spoken(AmountPrivacy.maskAmounts(in: item.merchantName, hidden: amountsHidden))
            if item.transferPairId != nil {
                Text("\"\(merchant)\" is one side of a transfer. This deletes both sides.")
            } else {
                Text("Are you sure you want to delete the transaction \"\(merchant)\"?")
            }
        }
        .alert(
            "Statement Import",
            isPresented: Binding(
                get: { importResult != nil },
                set: { if !$0 { importResult = nil } }
            )
        ) {
            Button("OK", role: .cancel) { importResult = nil }
        } message: {
            Text(importResult ?? "")
        }
    }

    // MARK: - Recent Transactions Section

    @ViewBuilder
    private var recentTransactionsSection: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            HStack {
                Text("Recent Transactions")
                    .font(AppTypography.headline)
                Spacer()
                Button("See All") {
                    onSeeAllTransactions?()
                }
                .font(AppTypography.caption)
            }

            if viewModel.recentTransactions.isEmpty {
                emptyTransactionsView
            } else {
                ForEach(Array(viewModel.recentTransactions.prefix(5))) { item in
                    Button { selectedDetail = item } label: {
                        TransactionRow(item: item)
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        Button(role: .destructive) {
                            pendingDelete = item
                        } label: {
                            Label("Delete", systemImage: "trash")
                        }
                    }
                }
            }
        }
    }

    private var emptyTransactionsView: some View {
        EmptyStateView(
            title: "No Transactions Yet",
            systemImage: "tray",
            message: "Add one by hand or import a statement."
        ) {
            Button("Add Transaction") { showAddTransaction = true }
                .buttonStyle(.borderedProminent)
        }
    }

    // MARK: - Status Messages

    @ViewBuilder
    private var statusMessages: some View {
        if let errorMessage = viewModel.errorMessage {
            Text(errorMessage)
                .foregroundStyle(.red)
                .font(.footnote)
        }
        if let importResultText = viewModel.importResultText {
            Text(importResultText)
                .foregroundStyle(.green)
                .font(.footnote)
        }
    }

    // MARK: - Subscription Summary

    @ViewBuilder
    private var subscriptionSummaryCard: some View {
        HStack {
            Label {
                Text("Subscriptions")
                    .font(AppTypography.body)
            } icon: {
                Image(systemName: "repeat")
                    .foregroundStyle(.indigo)
            }
            Spacer()
            Text("\(viewModel.subscriptionCount)")
                .font(AppTypography.caption)
                .padding(.horizontal, AppSpacing.sm)
                .padding(.vertical, AppSpacing.xs)
                .background(Capsule().fill(Color.indigo.opacity(0.15)))
                .foregroundStyle(.indigo)
            // One line per currency: never one cross-currency sum.
            VStack(alignment: .trailing, spacing: 2) {
                ForEach(viewModel.subscriptionTotals, id: \.currency) { total in
                    MoneyText(minorUnits: total.amountMinor, currency: total.currency)
                        .font(AppTypography.headline)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                }
            }
        }
        .padding(AppSpacing.md)
        .background(RoundedRectangle(cornerRadius: 12).fill(AppColors.surface(isAmoled: isAmoled)))
    }

    // MARK: - Floating Add Button

    /// Android-style speed dial: + expands into labeled actions instead of
    /// jumping straight to one form, so statement import is one tap away.
    private var addButton: some View {
        VStack(alignment: .trailing, spacing: AppSpacing.md) {
            if fabExpanded {
                fabAction(
                    label: String(localized: "Import Statement"),
                    systemImage: "doc.text.fill"
                ) {
                    showImportPicker = true
                }
                fabAction(
                    label: String(localized: "Add Transaction"),
                    systemImage: "square.and.pencil"
                ) {
                    showAddTransaction = true
                }
            }

            Button {
                withAnimation(.spring(response: 0.3, dampingFraction: 0.75)) {
                    fabExpanded.toggle()
                }
            } label: {
                Image(systemName: "plus")
                    .font(.title2.bold())
                    .foregroundStyle(themeManager.onAccentColor)
                    .rotationEffect(.degrees(fabExpanded ? 45 : 0))
                    .frame(width: 56, height: 56)
                    .background(Circle().fill(themeManager.accentColor))
                    .shadow(color: themeManager.accentColor.opacity(0.3), radius: 8, x: 0, y: 4)
            }
        }
        .padding(AppSpacing.lg)
    }

    private func fabAction(
        label: String,
        systemImage: String,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            withAnimation(.spring(response: 0.3, dampingFraction: 0.75)) {
                fabExpanded = false
            }
            action()
        } label: {
            HStack(spacing: AppSpacing.sm) {
                Text(label)
                    .font(AppTypography.caption)
                    .fontWeight(.semibold)
                Image(systemName: systemImage)
                    .font(.body)
            }
            .foregroundStyle(themeManager.onAccentColor)
            .padding(.horizontal, AppSpacing.md)
            .frame(height: 44)
            .background(Capsule().fill(themeManager.accentColor))
            .shadow(color: themeManager.accentColor.opacity(0.25), radius: 6, x: 0, y: 3)
        }
        .transition(.scale(scale: 0.6, anchor: .bottomTrailing).combined(with: .opacity))
    }
}
