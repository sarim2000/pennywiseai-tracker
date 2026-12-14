import Shared
import SwiftUI

struct TransactionDetailView: View {
    let transactionId: Int64
    let facade: PennyWiseSharedFacade
    var onUpdate: (() -> Void)?

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared
    @State private var transaction: SharedRecentTransactionItem?
    @State private var showDeleteConfirmation = false
    @State private var deleting = false
    @State private var errorMessage: String?
    @State private var showSplitSheet = false
    @State private var showTagSheet = false
    @State private var tags: [String] = []
    @State private var showTripSheet = false
    @State private var showMerchantAliasEditor = false
    @State private var showCardCreditReview = false
    /// The trip the row is in, if any.
    @State private var trip: SharedTripRef?
    /// Set when this row is one side of a transfer between the user's accounts.
    @State private var transfer: SharedTransferItem?

    /// Deleting one side deletes the whole pair, even when the pair can't be read whole.
    private var isTransferLeg: Bool { transaction?.transferPairId != nil }

    var body: some View {
        Group {
            if let txn = transaction {
                detailContent(txn)
            } else {
                VStack(spacing: 12) {
                    Image(systemName: "exclamationmark.triangle")
                        .font(.system(size: 48))
                        .foregroundStyle(.secondary)
                    Text("Transaction Not Found")
                        .font(.title2.bold())
                    Text("This transaction may have been deleted.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .navigationTitle("Details")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if transaction != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink(destination: editDestination) {
                        Text("Edit")
                    }
                }
            }
        }
        .alert(isTransferLeg ? "Delete Transfer" : "Delete Transaction", isPresented: $showDeleteConfirmation) {
            Button("Delete", role: .destructive) {
                deleteTransaction()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(isTransferLeg
                ? "Both sides of this transfer will be removed. This action cannot be undone."
                : "This transaction will be removed. This action cannot be undone.")
        }
        .alert("Can't Save", isPresented: Binding(
            get: { errorMessage != nil },
            set: { if !$0 { errorMessage = nil } }
        )) {
            Button("OK") { errorMessage = nil }
        } message: {
            if let errorMessage {
                Text(errorMessage)
            }
        }
        .sheet(isPresented: $showSplitSheet) {
            if let txn = transaction {
                SplitTransactionSheet(transaction: txn, facade: facade) {
                    loadTransaction()
                    onUpdate?()
                }
            }
        }
        .sheet(isPresented: $showTagSheet) {
            TagPickerSheet(transactionId: transactionId, facade: facade) {
                loadTransaction()
                onUpdate?()
            }
        }
        .sheet(isPresented: $showTripSheet) {
            TripPickerSheet(transactionId: transactionId, currentTripId: trip?.id, facade: facade) {
                loadTransaction()
                onUpdate?()
            }
        }
        .sheet(isPresented: $showMerchantAliasEditor) {
            if let txn = transaction {
                MerchantAliasEditor(merchant: txn.merchantName)
            }
        }
        .sheet(isPresented: $showCardCreditReview) {
            if let txn = transaction, let bank = txn.bankName, let last4 = txn.accountLast4 {
                CardCreditCorrectionSheet(facade: facade, bankName: bank, last4: last4, transactionId: txn.transactionId) { _ in
                    loadTransaction()
                    onUpdate?()
                }
            }
        }
        .onAppear { loadTransaction() }
    }

    @ViewBuilder
    private func detailContent(_ txn: SharedRecentTransactionItem) -> some View {
        List {
            Section {
                HStack {
                    Spacer()
                    VStack(spacing: AppSpacing.xs) {
                        AmountText(
                            amountMinor: txn.amountMinor,
                            currency: txn.currency,
                            transactionType: txn.transactionType,
                            font: AppTypography.amountLarge
                        )
                        HStack(spacing: AppSpacing.xs) {
                            Image(systemName: AppColors.transactionIcon(for: txn.transactionType))
                                .font(.caption)
                            Text(LocalizedStringKey(txn.transactionType.capitalized))
                        }
                        .font(AppTypography.caption)
                        .padding(.horizontal, 10)
                        .padding(.vertical, AppSpacing.xs)
                        .background(AppColors.transactionColor(for: txn.transactionType).opacity(0.15))
                        .foregroundStyle(AppColors.transactionColor(for: txn.transactionType))
                        .clipShape(Capsule())
                    }
                    Spacer()
                }
                .listRowBackground(Color.clear)
            }

            Section("Details") {
                detailRow("Merchant", merchantAliases.displayName(for: txn), icon: "storefront", masksAmounts: true)
                if txn.transactionType != "TRANSFER", !txn.merchantName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    if merchantAliases.alias(for: txn.merchantName) != nil {
                        detailRow("Original Merchant", txn.merchantName, icon: "text.quote", masksAmounts: true)
                    }
                    Button {
                        showMerchantAliasEditor = true
                    } label: {
                        Label("Edit Merchant Display Name", systemImage: "pencil")
                    }
                }
                // A split row's categories are its parts, listed below.
                if txn.splits.isEmpty {
                    detailRow("Category", txn.category, icon: "tag")
                }
                detailRow("Date", Date(epochMillis: txn.occurredAtEpochMillis).formatted(as: "dd MMM yyyy, hh:mm a"), icon: "calendar")
                if let transfer {
                    detailRow("From", Self.label(transfer.fromBankName, transfer.fromAccountLast4), icon: "arrow.up.right")
                    detailRow("To", Self.label(transfer.toBankName, transfer.toAccountLast4), icon: "arrow.down.left")
                } else {
                    if let bank = txn.bankName, !bank.isEmpty {
                        detailRow("Bank", bank, icon: "building.columns", logoBank: bank)
                    }
                    if let account = txn.accountLast4, !account.isEmpty {
                        detailRow("Account", "••\(account)", icon: "creditcard")
                    }
                }
                if let bank = txn.bankName, let last4 = txn.accountLast4, last4.utf8.count == 4,
                   ["Emirates Islamic", "First Abu Dhabi Bank", "Nations Trust Bank", "Standard Chartered Bank", "State Bank of India"].contains(bank),
                   txn.transactionType == "EXPENSE" || txn.transactionType == "CREDIT" {
                    Button {
                        showCardCreditReview = true
                    } label: {
                        Label("Review Card Credit", systemImage: "text.magnifyingglass")
                    }
                }
                if let note = txn.note, !note.isEmpty {
                    // A typed note can carry an amount: masked while amounts are hidden.
                    detailRow("Notes", note, icon: "note.text", masksAmounts: true)
                }
            }

            TransactionReceiptSection(transactionID: txn.transactionId, facade: facade)

            tagSection

            // A transfer isn't spending, so it can't be in a trip.
            if transfer == nil, Trips.shared.canJoin(transactionType: txn.transactionType) {
                tripSection
            }

            if txn.billShareMinor == 0 {
                splitSection(txn)
            }
            if txn.transactionType == "EXPENSE", txn.amountMinor > 0, txn.splits.isEmpty {
                BillShareSection(context: .transaction(txn), facade: facade) {
                    loadTransaction()
                    onUpdate?()
                }
            }

            // Money out someone pays back. A transfer is neither.
            if transfer == nil, ReimbursementState.isOffered(for: txn) {
                reimbursementSection(txn)
            }

            // A transfer counts in no figure, so there is nothing to switch.
            if transfer == nil {
                countingSection(txn)
            }

            Section {
                Button(role: .destructive) {
                    showDeleteConfirmation = true
                } label: {
                    HStack {
                        Spacer()
                        Label(isTransferLeg ? "Delete Transfer" : "Delete Transaction", systemImage: "trash")
                        Spacer()
                    }
                }
                .disabled(deleting)
            }
        }
    }

    /// The parts of a split row, or the way to split a purchase. Splits are for spending
    /// (Android's rule), but a split row keeps its parts on screen whatever its type now is.
    @ViewBuilder
    private func splitSection(_ txn: SharedRecentTransactionItem) -> some View {
        if !txn.splits.isEmpty {
            Section("Split") {
                ForEach(txn.splits, id: \.category) { part in
                    HStack(spacing: AppSpacing.sm) {
                        CategoryGlyph(category: part.category, fallback: AppColors.categoryIcon(for: part.category))
                            .frame(width: 24)
                        Text(part.category)
                        Spacer()
                        MoneyText(minorUnits: part.amountMinor, currency: txn.currency)
                            .font(AppTypography.amountSmall)
                    }
                }
                Button {
                    showSplitSheet = true
                } label: {
                    Label("Edit Split", systemImage: "arrow.triangle.branch")
                }
            }
        } else if Self.splittableTypes.contains(txn.transactionType),
                  SplitDraft.canSplit(totalMinor: txn.amountMinor, currency: txn.currency) {
            Section {
                Button {
                    showSplitSheet = true
                } label: {
                    Label("Split Across Categories", systemImage: "arrow.triangle.branch")
                }
            } footer: {
                Text("Count parts of one purchase in different categories, like groceries and household items on one receipt.")
            }
        }
    }

    /// The row's tags, and the way to change them. Tags don't change how it counts.
    @ViewBuilder
    private var tagSection: some View {
        Section {
            ForEach(tags, id: \.self) { name in
                // A tag can carry an amount ("Hotel 120"): masked while amounts are hidden, like a note.
                Label {
                    MaskedText(name)
                } icon: {
                    Image(systemName: "number")
                }
            }
            Button {
                showTagSheet = true
            } label: {
                Label(tags.isEmpty ? "Add Tags" : "Edit Tags", systemImage: tags.isEmpty ? "plus" : "pencil")
            }
        } header: {
            if !tags.isEmpty { Text("Tags") }
        }
    }

    /// The trip the row is in, and the way to put it in one or move it.
    @ViewBuilder
    private var tripSection: some View {
        Section {
            Button {
                showTripSheet = true
            } label: {
                if let trip {
                    // The name reads as text, not a link; the symbol keeps the tint.
                    Label {
                        HStack {
                            MaskedText(trip.name).foregroundStyle(Color.primary)
                            Spacer()
                            Text("Change").foregroundStyle(Color.secondary)
                        }
                    } icon: {
                        Image(systemName: "airplane")
                    }
                } else {
                    Label("Add to Trip", systemImage: "airplane")
                }
            }
        } header: {
            if trip != nil { Text("Trip") }
        }
    }

    private static let splittableTypes: Set<String> = ["EXPENSE", "CREDIT"]

    /// Whether someone pays this back: no, waiting, or paid back. Saves at once; it's a label, so
    /// the row counts as spending either way and no income is added.
    @ViewBuilder
    private func reimbursementSection(_ txn: SharedRecentTransactionItem) -> some View {
        Section {
            Picker(selection: Binding(
                get: { ReimbursementState(txn) },
                set: { setReimbursement(txn, $0) }
            )) {
                ForEach(ReimbursementState.allCases) { state in
                    Text(state.title).tag(state)
                }
            } label: {
                Label("Reimbursable", systemImage: "clock.arrow.circlepath")
            }
        } footer: {
            Text("For money someone pays you back, like a work expense. Marking it doesn't change how it counts; "
                + "see what you're owed in Settings › Reimbursements.")
        }
    }

    private func setReimbursement(_ txn: SharedRecentTransactionItem, _ state: ReimbursementState) {
        guard state != ReimbursementState(txn) else { return }
        let saved = facade.setReimbursementStatus(transactionId: txn.transactionId, status: state.stored)
        // Read back either way: a row deleted elsewhere shows as gone instead of a choice that lies.
        loadTransaction()
        if saved { onUpdate?() }
    }

    /// How the row counts in spending and income. Each switch saves at once; neither moves a balance.
    @ViewBuilder
    private func countingSection(_ txn: SharedRecentTransactionItem) -> some View {
        let isIncome = PeriodSpending.shared.isIncome(transactionType: txn.transactionType)
        Section {
            // Only money coming in can give back an earlier expense.
            if isIncome {
                Toggle(isOn: Binding(
                    get: { txn.isRefund },
                    set: { setCounting(txn, isRefund: $0, excluded: txn.excludedFromAnalytics) }
                )) {
                    Label("Refund", systemImage: "arrow.uturn.backward")
                }
            }
            Toggle(isOn: Binding(
                get: { txn.excludedFromAnalytics },
                set: { setCounting(txn, isRefund: txn.isRefund, excluded: $0) }
            )) {
                Label("Exclude from Analytics", systemImage: "chart.bar.xaxis")
            }
        } footer: {
            Text(isIncome
                ? "A refund lowers your spending in its category instead of counting as income. "
                    + "An excluded transaction stays in your history and account balance, but no total, budget or chart counts it."
                : "An excluded transaction stays in your history and account balance, but no total, budget or chart counts it.")
        }
    }

    private func setCounting(_ txn: SharedRecentTransactionItem, isRefund: Bool, excluded: Bool) {
        let saved = facade.setTransactionCounting(
            transactionId: txn.transactionId, isRefund: isRefund, excludedFromAnalytics: excluded
        )
        // Read back either way: a row deleted elsewhere shows as gone instead of a switch that lies.
        loadTransaction()
        if saved {
            onUpdate?()
        } else if transaction != nil {
            errorMessage = String(localized: "The change couldn't be saved. Try again.")
        }
    }

    @ViewBuilder
    private func detailRow(
        _ label: LocalizedStringKey, _ value: String, icon: String, masksAmounts: Bool = false, logoBank: String? = nil
    ) -> some View {
        HStack {
            Label {
                Text(label)
            } icon: {
                if let logoBank {
                    BankLogo(bankName: logoBank, fallback: icon, size: 18)
                } else {
                    Image(systemName: icon)
                }
            }
            .foregroundStyle(.secondary)
            .frame(width: 120, alignment: .leading)
            Spacer()
            Group {
                if masksAmounts { MaskedText(value) } else { Text(value) }
            }
            .multilineTextAlignment(.trailing)
        }
    }

    private var editDestination: some View {
        AddEditTransactionView(
            facade: facade,
            editingTransactionId: transactionId,
            onSave: {
                loadTransaction()
                onUpdate?()
            }
        )
    }

    private func loadTransaction() {
        transaction = facade.getTransactionById(transactionId: transactionId)
        transfer = transaction?.transferPairId == nil ? nil : facade.getTransfer(transactionId: transactionId)
        tags = transaction == nil ? [] : facade.getTransactionTags(transactionId: transactionId) ?? []
        trip = transaction == nil ? nil : facade.getTransactionTrip(transactionId: transactionId)
    }

    /// "Bank ••1234", or the bank alone for an account with no last four.
    private static func label(_ bank: String, _ last4: String) -> String {
        last4.isEmpty ? bank : "\(bank) ••\(last4)"
    }

    private func deleteTransaction() {
        guard !deleting else { return }
        deleting = true
        Task {
            defer { deleting = false }
            do {
                let result = try await facade.bulkEditTransactions(
                    transactionIds: [KotlinLong(value: transactionId)], action: .delete_, category: nil
                )
                await TransactionReceiptStore.forLedger(facade).removeDeleted(result.deletedTransactionIds.map(\.int64Value))
                onUpdate?()
                dismiss()
            } catch {
                errorMessage = String(localized: "Couldn't delete this transaction. Please try again.")
            }
        }
    }

}
