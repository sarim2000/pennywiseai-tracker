import Shared
import SwiftUI

struct AccountListScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @StateObject private var viewModel = AccountsViewModel()
    @State private var showAddAccount = false
    @State private var showAddCard = false
    @State private var showMergeAccounts = false
    @State private var editingCard: SharedCardItem?
    @State private var appeared = false
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpacing.lg) {
                totalBalanceCard
                    .opacity(appeared ? 1 : 0)
                    .offset(y: appeared ? 0 : 12)

                accountsSection
                    .opacity(appeared ? 1 : 0)
                    .offset(y: appeared ? 0 : 16)

                cardsSection
                    .opacity(appeared ? 1 : 0)
                    .offset(y: appeared ? 0 : 20)
            }
            .padding(.horizontal, AppSpacing.md)
            .padding(.top, AppSpacing.sm)
            .padding(.bottom, AppSpacing.xl)
        }
        .navigationTitle("Accounts")
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                NavigationLink {
                    NetWorthScreen()
                } label: {
                    Image(systemName: "scalemass")
                }
                .accessibilityLabel("Net Worth")
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button {
                        showAddAccount = true
                    } label: {
                        Label("Add Account", systemImage: "building.columns")
                    }
                    Button {
                        showAddCard = true
                    } label: {
                        Label("Add Card", systemImage: "creditcard")
                    }
                    Button("Merge Accounts", systemImage: "arrow.triangle.merge") { showMergeAccounts = true }
                        .disabled(viewModel.accounts.filter { !$0.isCreditCard }.count < 2)
                } label: {
                    Image(systemName: "plus")
                }
            }
        }
        .onAppear {
            viewModel.loadAccounts()
            withAnimation(.easeOut(duration: 0.5).delay(0.1)) {
                appeared = true
            }
        }
        .refreshable {
            viewModel.loadAccounts()
        }
        .sheet(isPresented: $showAddAccount) {
            NavigationStack {
                AddEditAccountScreen(viewModel: viewModel, onSave: { _ in
                    viewModel.loadAccounts()
                })
            }
        }
        .sheet(isPresented: $showAddCard) {
            NavigationStack {
                AddCardSheet(viewModel: viewModel, onSave: {
                    viewModel.loadAccounts()
                })
            }
        }
        .sheet(isPresented: $showMergeAccounts) {
            MergeAccountsSheet(viewModel: viewModel)
        }
        .sheet(item: $editingCard) { card in
            NavigationStack {
                AddCardSheet(viewModel: viewModel, editingCard: card, onSave: viewModel.loadAccounts)
            }
        }
    }

    // MARK: - Total Balance Card

    @ViewBuilder
    private var totalBalanceCard: some View {
        VStack(spacing: AppSpacing.sm) {
            Text("Net Balance")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
            // One line per currency: ₹ and $ never add up to one figure.
            ForEach(viewModel.totals, id: \.currency) { total in
                MoneyText(minorUnits: total.amountMinor, currency: total.currency)
                    .font(AppTypography.amountLarge)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
            }

            Text("Number of accounts: \(viewModel.accounts.count)")
                .font(AppTypography.caption2)
                .foregroundStyle(.tertiary)
        }
        .frame(maxWidth: .infinity)
        .padding(AppSpacing.lg)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.large))
    }

    // MARK: - Accounts Section

    @ViewBuilder
    private var accountsSection: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            Text("Accounts")
                .font(AppTypography.headline)

            if viewModel.accounts.isEmpty {
                emptyAccountsView
            } else {
                ForEach(viewModel.accounts, id: \.accountKey) { account in
                    let identity = HomeAccountPreferences.Identity(account)
                    let isHidden = viewModel.homePreferences.hidden.contains(identity)
                    let isMain = viewModel.homePreferences.main == identity
                    NavigationLink(destination: AccountDetailScreen(
                        bankName: account.bankName,
                        accountLast4: account.accountLast4,
                        viewModel: viewModel
                    )) {
                        AccountRow(account: account, isMain: isMain, isHidden: isHidden)
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        if !account.isCreditCard {
                            Button(isMain ? "Unpin Main Account" : "Set as Main Account", systemImage: isMain ? "pin.slash" : "pin") {
                                viewModel.toggleMainAccount(account)
                            }
                        }
                        Button(isHidden ? "Show on Home" : "Hide from Home", systemImage: isHidden ? "eye" : "eye.slash") {
                            viewModel.toggleHomeVisibility(account)
                        }
                        if let card = viewModel.cards.first(where: {
                            account.isCreditCard && $0.bankName == account.bankName && $0.cardLast4 == account.accountLast4
                        }) {
                            Button("Edit Card", systemImage: "creditcard") { editingCard = card }
                        }
                        Button(role: .destructive) {
                            viewModel.deleteAccount(
                                bankName: account.bankName,
                                accountLast4: account.accountLast4
                            )
                        } label: {
                            Label("Delete", systemImage: "trash")
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private var emptyAccountsView: some View {
        VStack(spacing: AppSpacing.md) {
            Image(systemName: "building.columns")
                .font(.largeTitle)
                .foregroundStyle(.quaternary)
            Text("No accounts yet")
                .font(AppTypography.body)
                .foregroundStyle(.secondary)
            Text("Tap + to add your first account")
                .font(AppTypography.caption)
                .foregroundStyle(.tertiary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, AppSpacing.xl)
    }

    // MARK: - Cards Section

    /// Cards not already listed as a credit-card account above: same bank and
    /// last 4 (the card's stored identity) is the same card, shown once.
    private var unlistedCards: [SharedCardItem] {
        let cardAccounts = viewModel.accounts.filter(\.isCreditCard)
        return viewModel.cards.filter { card in
            !cardAccounts.contains { account in
                account.bankName == card.bankName && account.accountLast4 == card.cardLast4
            }
        }
    }

    @ViewBuilder
    private var cardsSection: some View {
        if viewModel.cards.isEmpty || !unlistedCards.isEmpty {
            cardsList
        }
    }

    private var cardsList: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            Text("Cards")
                .font(AppTypography.headline)

            if viewModel.cards.isEmpty {
                VStack(spacing: AppSpacing.sm) {
                    Image(systemName: "creditcard")
                        .font(.title2)
                        .foregroundStyle(.quaternary)
                    Text("No cards added")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, AppSpacing.lg)
            } else {
                ForEach(unlistedCards, id: \.id) { card in
                    Button { editingCard = card } label: { CardRow(card: card) }
                        .buttonStyle(.plain)
                        .contextMenu {
                            Button(role: .destructive) {
                                viewModel.deleteCard(cardId: card.id)
                            } label: {
                                Label("Delete", systemImage: "trash")
                            }
                        }
                }
            }
        }
    }
}

extension SharedCardItem: @retroactive Identifiable {}

private struct MergeAccountsSheet: View {
    @ObservedObject var viewModel: AccountsViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var sourceKey = ""
    @State private var targetKey = ""
    @State private var routeFutureMessages = false
    @State private var confirming = false
    @State private var saving = false
    @State private var error: String?

    private var accounts: [SharedAccountItem] { viewModel.accounts.filter { !$0.isCreditCard } }
    private var source: SharedAccountItem? { accounts.first(where: { $0.accountKey == sourceKey }) }
    private var targets: [SharedAccountItem] {
        guard let source else { return [] }
        return accounts.filter { $0.accountKey != source.accountKey && $0.currency == source.currency }
    }
    private var target: SharedAccountItem? { targets.first(where: { $0.accountKey == targetKey }) }
    private var canRouteMessages: Bool {
        guard let source, let target else { return false }
        return viewModel.facade.canRouteCaptureAfterMerge(source: source, target: target)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Move from", selection: $sourceKey) {
                        Text("Choose account").tag("")
                        ForEach(accounts, id: \.accountKey) { account in
                            Text(label(account)).tag(account.accountKey)
                        }
                    }
                    Picker("Move into", selection: $targetKey) {
                        Text("Choose destination").tag("")
                        ForEach(targets, id: \.accountKey) { account in
                            Text(label(account)).tag(account.accountKey)
                        }
                    }
                    .disabled(source == nil)
                } footer: {
                    Text("Transactions move to the destination. Its balance and balance history stay as recorded. The source account and its balance history are removed.")
                }
                if canRouteMessages {
                    Section {
                        Toggle("Route future bank messages to the destination", isOn: $routeFutureMessages)
                    } footer: {
                        Text("PennyWise uses the source bank, account suffix and currency to match new bank messages.")
                    }
                }
                if let error { Text(error).foregroundStyle(.red) }
            }
            .navigationTitle("Merge Accounts")
            .navigationBarTitleDisplayMode(.inline)
            .onChange(of: sourceKey) { _ in targetKey = "" }
            .onChange(of: targetKey) { _ in routeFutureMessages = false }
            .interactiveDismissDisabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Merge") { confirming = true }.disabled(source == nil || target == nil || saving)
                }
            }
            .confirmationDialog("Merge these accounts?", isPresented: $confirming, titleVisibility: .visible) {
                Button("Merge Accounts", role: .destructive) { Task { await merge() } }
            }
        }
    }

    private func label(_ account: SharedAccountItem) -> String {
        "\(account.bankName) ••\(account.accountLast4) (\(account.currency))"
    }

    private func merge() async {
        guard !saving, let source, let target else { return }
        let profileID = viewModel.facade.profileId
        guard BankMessagePreferences.ignores(bank: source.bankName, last4: source.accountLast4, profileID: profileID) ==
                BankMessagePreferences.ignores(bank: target.bankName, last4: target.accountLast4, profileID: profileID) else {
            error = String(localized: "Choose the same bank message setting for both accounts before merging.")
            return
        }
        saving = true
        defer { saving = false }
        do {
            try await viewModel.facade.mergeAccountsWithCaptureRouting(
                source: source, target: target, routeFutureMessages: canRouteMessages && routeFutureMessages
            )
            viewModel.moveHomePreferences(
                from: source, to: target.bankName, last4: target.accountLast4, currency: target.currency, carryHidden: false
            )
            viewModel.loadAccounts()
            dismiss()
        } catch {
            self.error = error.localizedDescription
        }
    }
}

// MARK: - Account Row

private struct AccountRow: View {
    let account: SharedAccountItem
    let isMain: Bool
    let isHidden: Bool
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        HStack(spacing: AppSpacing.md) {
            BankLogo(bankName: account.bankName, fallback: account.isCreditCard ? "creditcard.fill" : "building.columns.fill")
                .font(.title3)
                .foregroundStyle(.blue)
                .frame(width: 28)

            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(account.bankName)
                    .font(AppTypography.body)
                    .lineLimit(1)
                HStack(spacing: AppSpacing.xs) {
                    Text("••\(account.accountLast4)")
                        .font(AppTypography.caption2)
                        .foregroundStyle(.secondary)
                    AccountTypeBadge(type: account.accountType ?? "SAVINGS")
                }
            }

            if isMain {
                Image(systemName: "pin.fill").accessibilityLabel("Main account")
            } else if isHidden {
                Image(systemName: "eye.slash").accessibilityLabel("Hidden from Home")
            }

            Spacer()

            MoneyText(minorUnits: account.balanceMinor, currency: account.currency)
                .font(AppTypography.amountSmall)
                .foregroundStyle(.primary)

            Image(systemName: "chevron.right")
                .font(.caption)
                .foregroundStyle(.tertiary)
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }
}

// MARK: - Card Row

private struct CardRow: View {
    let card: SharedCardItem
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        HStack(spacing: AppSpacing.md) {
            BankLogo(bankName: card.bankName, fallback: "creditcard.fill")
                .font(.title3)
                .foregroundStyle(card.cardType == "CREDIT" ? .orange : .blue)
                .frame(width: 28)

            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(card.bankName)
                    .font(AppTypography.body)
                    .lineLimit(1)
                Text("••\(card.cardLast4) \u{00B7} \(AccountDisplayLabels.type(card.cardType))")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.secondary)
                if let linked = card.accountLast4 {
                    Text("Linked account ••\(linked)").font(AppTypography.caption2).foregroundStyle(.secondary)
                }
                if !card.isActive {
                    Text("Inactive").font(AppTypography.caption2).foregroundStyle(.secondary)
                }
            }

            Spacer()

            if let balance = card.lastBalanceMinor {
                MoneyText(minorUnits: balance.int64Value, currency: card.currency)
                    .font(AppTypography.amountSmall)
                    .foregroundStyle(.primary)
            }
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }
}

// MARK: - Account Type Badge

struct AccountTypeBadge: View {
    let type: String

    var body: some View {
        Text(AccountDisplayLabels.type(type))
            .font(.system(size: 10, weight: .medium))
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(badgeColor.opacity(0.15))
            .foregroundStyle(badgeColor)
            .clipShape(Capsule())
    }

    private var badgeColor: Color {
        switch type.uppercased() {
        case "SAVINGS": return .green
        case "CURRENT": return .blue
        case "CREDIT": return .orange
        default: return .secondary
        }
    }
}

enum AccountDisplayLabels {
    static func type(_ type: String) -> String {
        switch type.uppercased() {
        case "SAVINGS": return String(localized: "Savings")
        case "CURRENT": return String(localized: "Current")
        case "CASH": return String(localized: "Cash")
        case "CREDIT": return String(localized: "Credit")
        case "DEBIT": return String(localized: "Debit")
        case "LOAN": return String(localized: "Loan")
        default: return String(localized: "Account")
        }
    }
}

// MARK: - Identifiable conformance

extension SharedAccountItem {
    var accountKey: String {
        "\(bankName)-\(accountLast4)"
    }
}

// MARK: - Add Card Sheet

struct AddCardSheet: View {
    @ObservedObject var viewModel: AccountsViewModel
    var editingCard: SharedCardItem?
    var onSave: () -> Void
    @Environment(\.dismiss) private var dismiss

    @State private var cardLast4 = ""
    @State private var cardType = "CREDIT"
    @State private var bankName = ""
    @State private var linkedLast4: String?
    @State private var active = true
    @State private var cardCurrency = CurrencyManager.shared.displayCurrency
    @State private var saving = false
    @State private var error: String?

    private let cardTypes = ["CREDIT", "DEBIT"]
    private var bank: String { bankName.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var linkedAccounts: [SharedAccountItem] {
        viewModel.accounts.filter { !$0.isCreditCard && $0.bankName == bank }
    }
    private var accountCurrency: String? {
        linkedAccounts.first(where: { $0.accountLast4 == linkedLast4 })?.currency ??
            viewModel.accounts.first(where: {
                cardType == "CREDIT" && $0.isCreditCard && $0.bankName == bank && $0.accountLast4 == cardLast4
            })?.currency
    }

    var body: some View {
        Form {
            Section("Card Details") {
                TextField("Bank Name", text: $bankName)
                    .autocorrectionDisabled()

                TextField("Card Last 4 Digits", text: $cardLast4)
                    .keyboardType(.numberPad)
                    .onChange(of: cardLast4) { newValue in
                        guard newValue != editingCard?.cardLast4 else { return }
                        let digits = AccountSuffixInput.canonical(newValue)
                        if digits != newValue { cardLast4 = digits }
                    }

                Picker("Card Type", selection: $cardType) {
                    ForEach(cardTypes, id: \.self) { type in
                        Text(AccountDisplayLabels.type(type)).tag(type)
                    }
                }
                Picker("Linked Account", selection: $linkedLast4) {
                    Text("None").tag(nil as String?)
                    ForEach(linkedAccounts, id: \.accountKey) { account in
                        Text("••\(account.accountLast4) (\(account.currency))").tag(Optional(account.accountLast4))
                    }
                    if let linkedLast4, !linkedAccounts.contains(where: { $0.accountLast4 == linkedLast4 }) {
                        Text("Unavailable account ••\(linkedLast4)").tag(Optional(linkedLast4))
                    }
                }
                if let accountCurrency {
                    LabeledContent("Currency", value: accountCurrency)
                } else {
                    Picker("Currency", selection: $cardCurrency) {
                        ForEach(Set(CurrencyPickerScreen.currencies.map(\.code) + [cardCurrency]).sorted(), id: \.self) { code in
                            Text(code).tag(code)
                        }
                    }
                }
                Toggle("Active", isOn: $active)
            }
            if let editingCard, editingCard.cardType == "CREDIT" {
                Section {
                    let savedCard = viewModel.cards.first { $0.id == editingCard.id } ?? editingCard
                    CardStatementSummary(
                        settings: savedCard.statementSettings, currency: savedCard.currency, reportedCredit: savedCard.reportedCredit
                    )
                    NavigationLink("Card Schedule & Limit") {
                        CardStatementScreen(
                            facade: viewModel.facade, bankName: editingCard.bankName, last4: editingCard.cardLast4,
                            currency: editingCard.currency, onSave: viewModel.loadAccounts
                        )
                    }
                    .disabled(bank != editingCard.bankName || cardLast4 != editingCard.cardLast4 || cardType != editingCard.cardType)
                }
            }
            if let error { Text(error).foregroundStyle(.red) }
        }
        .navigationTitle(editingCard == nil ? "Add Card" : "Edit Card")
        .navigationBarTitleDisplayMode(.inline)
        .interactiveDismissDisabled(saving)
        .onAppear {
            if let editingCard {
                bankName = editingCard.bankName
                cardLast4 = editingCard.cardLast4
                cardType = editingCard.cardType
                linkedLast4 = editingCard.accountLast4
                active = editingCard.isActive
                cardCurrency = editingCard.currency
            }
        }
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(saving)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") {
                    Task { await save() }
                }
                .disabled(bank.isEmpty || cardLast4.count != 4 || saving)
            }
        }
    }

    private func save() async {
        let last4 = cardLast4 == editingCard?.cardLast4 ? cardLast4 : AccountSuffixInput.canonical(cardLast4)
        guard !saving, last4.count == 4 else { return }
        saving = true
        defer { saving = false }
        do {
            try await viewModel.facade.saveManagedCardWithCurrency(
                id: editingCard.map { KotlinLong(value: $0.id) }, cardLast4: last4, cardType: cardType,
                bankName: bank, link: linkedLast4, isActive: active, currency: accountCurrency ?? cardCurrency
            )
            onSave()
            dismiss()
        } catch {
            self.error = error.localizedDescription
        }
    }
}
