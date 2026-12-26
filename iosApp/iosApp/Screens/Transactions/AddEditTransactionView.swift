import Shared
import SwiftUI

/// "Between my accounts": the two accounts a transfer moves money between, and why it can't be
/// saved yet. Saved as two linked rows, each moving only its own account.
struct TransferDraft {
    var from: SharedAccountItem?
    var to: SharedAccountItem?

    /// The accounts a transfer can use: the user's own, not cards (a card's balance is what's owed).
    static func eligible(_ accounts: [SharedAccountItem]) -> [SharedAccountItem] {
        accounts.filter { !$0.isCreditCard }
    }

    /// Why Save is off, or nil. Money only moves within one currency.
    var problem: String? {
        guard let from, let to else { return String(localized: "Pick the account the money leaves and the one it goes to.") }
        if from.bankName == to.bankName && from.accountLast4 == to.accountLast4 { return String(localized: "Pick two different accounts.") }
        if from.currency.caseInsensitiveCompare(to.currency) != .orderedSame {
            return String(localized: "Both accounts need to be in the same currency. This one goes from \(from.currency) to \(to.currency).")
        }
        return nil
    }
}

struct AddEditTransactionView: View {
    let facade: PennyWiseSharedFacade
    var editingTransactionId: Int64? = nil
    var onSave: (() -> Void)?
    /// Set by callers that present this in a sheet (a pushed form has Back).
    var showsCancel = false
    /// A bank text no parser read: the add starts from it, and saving removes it in the same write.
    var reviewing: SharedUnrecognizedSmsItem? = nil
    var sharedDraft: SharedImportDraft? = nil

    @Environment(\.dismiss) private var dismiss

    @State private var merchantName = ""
    @State private var amountText = ""
    @State private var showingCalculator = false
    @State private var originalAmount: AmountFormatter.ExistingEntry?
    @State private var selectedType = "EXPENSE"
    @State private var selectedCategory = "Others"
    @State private var selectedCurrency = CurrencyManager.shared.displayCurrency
    @State private var selectedDate = Date()
    @State private var bankName = ""
    @State private var accountLast4 = ""
    @State private var noteText = ""
    @State private var categories: [String] = []
    @State private var categoryTree = CategoryTree()
    @State private var accounts: [SharedAccountItem] = []
    @State private var accountChoice: AccountChoice = .none
    @State private var errorMessage: String?
    /// One save per form: a second tap while it closes must not try again.
    @State private var saved = false
    @State private var appliedSharedDraft = false
    /// The amount came from a bank text in this currency: picking an account doesn't retag it.
    @State private var readCurrency: String?
    /// The row is split across categories: its parts fix the amount, currency and categories.
    @State private var isSplit = false
    /// A transfer added as "Between my accounts" (on by default when the user has two accounts).
    @State private var betweenAccounts = true
    @State private var transfer = TransferDraft()
    /// The row being edited is one side of a transfer: both sides are edited together.
    @State private var editingTransfer = false
    /// Made once per form, so a second save of the same transfer adds nothing.
    @State private var transferPairId = UUID().uuidString

    private let transactionTypes = ["INCOME", "EXPENSE", "CREDIT", "TRANSFER", "INVESTMENT"]
    private let currencies = CurrencyPickerScreen.currencies.map(\.code)

    /// The settings list plus any code an account or this row is in (JOD isn't in that list), so
    /// the menu always shows the selection and the currency an account asks for.
    private var currencyOptions: [String] {
        var codes = currencies
        for code in [selectedCurrency] + accounts.map(\.currency) where !codes.contains(code) {
            codes.append(code)
        }
        return codes
    }

    private var isEditing: Bool { editingTransactionId != nil }

    /// Which account the row is on: one the app already knows, none, or typed in (an SMS row's
    /// bank and last four that no balance names yet stay editable as text).
    enum AccountChoice: Hashable {
        case none
        case account(bankName: String, last4: String)
        case other
    }

    /// Bank and last four to save, from whichever control is showing.
    private var savedAccount: (bankName: String?, last4: String?) {
        switch accountChoice {
        case .none where !accounts.isEmpty:
            return (nil, nil)
        case let .account(bank, last4):
            return (bank, last4.isEmpty ? nil : last4)
        default:
            return (bankName.isEmpty ? nil : bankName, accountLast4.isEmpty ? nil : accountLast4)
        }
    }

    /// Picking an account for a new row brings its currency along while no amount is typed. A
    /// typed amount and a saved row keep their currency (a card's foreign-currency purchase stays
    /// one); a manual account in another currency is refused on save and says why.
    private var accountChoiceBinding: Binding<AccountChoice> {
        Binding(
            get: { accountChoice },
            set: { choice in
                accountChoice = choice
                if !isEditing, readCurrency == nil, amountText.trimmingCharacters(in: .whitespaces).isEmpty,
                   case let .account(bank, last4) = choice,
                   let account = accounts.first(where: { $0.bankName == bank && $0.accountLast4 == last4 }) {
                    selectedCurrency = account.currency
                }
            }
        )
    }

    private func accountLabel(_ account: SharedAccountItem) -> String {
        let name = account.accountLast4.isEmpty ? account.bankName : "\(account.bankName) ••\(account.accountLast4)"
        return "\(name) · \(account.currency)"
    }

    private var transferAccounts: [SharedAccountItem] { TransferDraft.eligible(accounts) }

    /// A new transfer can be between two accounts once there are two to pick from.
    private var offersBetweenAccounts: Bool {
        !isEditing && reviewing == nil && selectedType == "TRANSFER" && transferAccounts.count >= 2
    }

    /// The form moves money between two of the user's accounts instead of saving one row.
    private var isTransferForm: Bool {
        editingTransfer || (offersBetweenAccounts && betweenAccounts)
    }

    private var isValid: Bool {
        guard (amountMinor ?? 0) > 0 else { return false }
        if isTransferForm { return transfer.problem == nil }
        return !merchantName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func transferBinding(_ keyPath: WritableKeyPath<TransferDraft, SharedAccountItem?>) -> Binding<SharedAccountItem?> {
        Binding(
            get: { transfer[keyPath: keyPath] },
            set: { account in
                transfer[keyPath: keyPath] = account
                // The money is in the account it leaves.
                if keyPath == \TransferDraft.from, let account { selectedCurrency = account.currency }
            }
        )
    }

    /// Nil when the typed amount can't be stored (Save stays off and says so).
    private var amountMinor: Int64? {
        originalAmount?.unchangedMinorUnits(field: amountText, currency: selectedCurrency)
            ?? AmountFormatter.minorUnits(field: amountText, currency: selectedCurrency)
    }

    var body: some View {
        Form {
            if let reviewing {
                Section {
                    // Its figures are masked with every other amount while amounts are hidden.
                    MaskedText(reviewing.body)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                } header: {
                    Text(UnrecognizedSmsDraft.title(of: reviewing))
                }
            }

            Section {
                HStack {
                    Picker("Currency", selection: $selectedCurrency) {
                        ForEach(currencyOptions, id: \.self) { Text($0).tag($0) }
                    }
                    .labelsHidden()
                    .fixedSize()
                    // A transfer is in its accounts' currency.
                    .disabled(isTransferForm)

                    TextField("0.00", text: $amountText)
                        .keyboardType(.decimalPad)
                        .font(.title2.bold())
                    Button {
                        showingCalculator = true
                    } label: {
                        Image(systemName: "calculator")
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Amount Calculator")
                }
                .disabled(isSplit)
            } header: {
                Text("Amount")
            } footer: {
                // Right under the field, so it shows while typing.
                if amountMinor == nil, let problem = AmountFormatter.entryProblem(field: amountText, currency: selectedCurrency) {
                    Text(problem)
                        .foregroundStyle(.red)
                } else if isSplit {
                    Text("This transaction is split across categories. To change its amount or currency, remove the split from its details first.")
                }
            }

            if isTransferForm {
                transferSection
            } else {
                detailsSection
            }

            Section("Optional") {
                if !isTransferForm {
                    accountRows
                }
                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    Text("Note")
                    TextField("Optional", text: $noteText, axis: .vertical)
                        .lineLimit(3 ... 6)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle(navigationTitle)
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showingCalculator) {
            TransactionAmountCalculator(expression: amountText, currency: selectedCurrency) { amount in
                amountText = AmountFormatter.editText(minorUnits: amount, currency: selectedCurrency)
            }
        }
        .toolbar {
            if showsCancel {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button("Save") { saveTransaction() }
                    .bold()
                    .disabled(!isValid)
            }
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
        // Turning "Between my accounts" back on: the amount is read in the From account's currency.
        .onChange(of: isTransferForm) { isTransfer in
            if isTransfer, let from = transfer.from { selectedCurrency = from.currency }
        }
        .onAppear {
            loadCategories()
            accounts = facade.getAllAccounts()
            if let editId = editingTransactionId {
                loadExistingTransaction(editId)
            } else if let reviewing {
                startFrom(reviewing)
            } else if let sharedDraft, !appliedSharedDraft {
                appliedSharedDraft = true
                merchantName = sharedDraft.merchant ?? ""
                selectedCurrency = sharedDraft.currency
                if let amount = sharedDraft.amountMinor {
                    amountText = AmountFormatter.editText(minorUnits: amount, currency: sharedDraft.currency)
                }
            }
        }
    }

    private var navigationTitle: LocalizedStringKey {
        if editingTransfer { return "Edit Transfer" }
        return isEditing ? "Edit Transaction" : "Add Transaction"
    }

    private var typePicker: some View {
        Picker("Type", selection: $selectedType) {
            ForEach(transactionTypes, id: \.self) { type in
                Text(LocalizedStringKey(type.capitalized)).tag(type)
            }
        }
    }

    /// From, To and the date. Merchant and category are the transfer's own ("Transfer to …").
    private var transferSection: some View {
        Section {
            if editingTransfer {
                LabeledContent("Type", value: String(localized: "Transfer"))
            } else {
                typePicker
                Toggle("Between my accounts", isOn: $betweenAccounts)
            }
            Picker("From", selection: transferBinding(\.from)) {
                Text("Choose").tag(SharedAccountItem?.none)
                ForEach(transferAccounts, id: \.self) { account in
                    Text(accountLabel(account)).tag(Optional(account))
                }
            }
            Picker("To", selection: transferBinding(\.to)) {
                Text("Choose").tag(SharedAccountItem?.none)
                ForEach(transferAccounts, id: \.self) { account in
                    Text(accountLabel(account)).tag(Optional(account))
                }
            }
            DatePicker("Date", selection: $selectedDate, displayedComponents: [.date, .hourAndMinute])
        } header: {
            Text("Details")
        } footer: {
            // Says what's wrong once both are picked; until then, what a transfer does.
            if transfer.from != nil, transfer.to != nil, let problem = transfer.problem {
                Text(problem)
                    .foregroundStyle(.red)
            } else {
                Text("Takes the amount out of one account and adds it to the other. An account updated from bank texts keeps the balance its bank reports. It doesn't count as spending or income.")
            }
        }
    }

    private var detailsSection: some View {
        Section("Details") {
            TextField("Merchant name", text: $merchantName)

            typePicker

            if offersBetweenAccounts {
                Toggle("Between my accounts", isOn: $betweenAccounts)
            }

            if isSplit {
                LabeledContent("Category", value: String(localized: "Split"))
            } else {
                Picker("Category", selection: $selectedCategory) {
                    ForEach(categories, id: \.self) { category in
                        CategoryOptionLabel(category: category, title: categoryTree.title(for: category)).tag(category)
                    }
                }
            }

            DatePicker("Date", selection: $selectedDate, displayedComponents: [.date, .hourAndMinute])
        }
    }

    @ViewBuilder
    private var accountRows: some View {
        if !accounts.isEmpty {
            Picker("Account", selection: accountChoiceBinding) {
                Text("None").tag(AccountChoice.none)
                ForEach(accounts, id: \.self) { account in
                    Text(accountLabel(account))
                        .tag(AccountChoice.account(bankName: account.bankName, last4: account.accountLast4))
                }
                Text("Other…").tag(AccountChoice.other)
            }
        }
        if accounts.isEmpty || accountChoice == .other {
            // Labelled, so a filled value still says what it is.
            LabeledContent("Bank") {
                TextField("Bank name", text: $bankName)
                    .multilineTextAlignment(.trailing)
            }
            LabeledContent("Last 4") {
                TextField("Last 4 digits", text: $accountLast4)
                    .keyboardType(.numberPad)
                    .multilineTextAlignment(.trailing)
            }
        }
    }

    private func loadCategories() {
        _ = facade.initializeAndLoadHome()
        categoryTree = CategoryTree(facade.getAllCategories())
        categories = categoryTree.ordered.map(\.name)
        if categories.isEmpty { categories = ["Others"] }
        if !categories.contains(selectedCategory) {
            selectedCategory = categories.first ?? "Others"
        }
    }

    private func loadExistingTransaction(_ id: Int64) {
        guard let txn = facade.getTransactionById(transactionId: id) else { return }
        merchantName = txn.merchantName
        let amount = AmountFormatter.ExistingEntry(minorUnits: txn.amountMinor, currency: txn.currency)
        originalAmount = amount
        amountText = amount.text
        selectedType = txn.transactionType
        selectedCategory = txn.category
        selectedCurrency = txn.currency
        selectedDate = Date(timeIntervalSince1970: TimeInterval(txn.occurredAtEpochMillis) / 1000.0)
        bankName = txn.bankName ?? ""
        accountLast4 = txn.accountLast4 ?? ""
        noteText = txn.note ?? ""
        isSplit = !txn.splits.isEmpty
        // A known account opens selected; anything else on the row (an SMS card no balance names
        // yet, or a last four with no bank) opens as typed text, so saving keeps it.
        if txn.bankName != nil || txn.accountLast4 != nil {
            let bank = txn.bankName ?? "", last4 = txn.accountLast4 ?? ""
            let known = accounts.contains { $0.bankName == bank && $0.accountLast4 == last4 }
            accountChoice = known ? .account(bankName: bank, last4: last4) : .other
        }
        // One side of a transfer opens as the whole transfer (an incomplete one edits as a plain row).
        if txn.transferPairId != nil, let pair = facade.getTransfer(transactionId: id) {
            editingTransfer = true
            amountText = AmountFormatter.editText(minorUnits: pair.amountMinor, currency: pair.currency)
            selectedCurrency = pair.currency
            noteText = pair.note ?? ""
            transfer.from = transferAccounts.first { $0.bankName == pair.fromBankName && $0.accountLast4 == pair.fromAccountLast4 }
            transfer.to = transferAccounts.first { $0.bankName == pair.toBankName && $0.accountLast4 == pair.toAccountLast4 }
        }
    }

    /// Fills in whatever reading the text again found; the rest stays as a new add starts.
    private func startFrom(_ message: SharedUnrecognizedSmsItem) {
        let draft = UnrecognizedSmsDraft(message, types: transactionTypes, categories: categories, accounts: accounts)
        merchantName = draft.merchantName
        if let type = draft.transactionType { selectedType = type }
        if let category = draft.category { selectedCategory = category }
        if let currency = draft.currency { selectedCurrency = currency }
        if let amount = draft.amountMinor, let currency = draft.currency {
            amountText = AmountFormatter.editText(minorUnits: amount, currency: currency)
            readCurrency = currency
        }
        selectedDate = draft.date
        if let account = draft.account {
            accountChoice = .account(bankName: account.bankName, last4: account.accountLast4)
        } else if let bank = message.bankName {
            // Keep the bank the text names even if the account has no last four.
            bankName = bank
            accountLast4 = message.accountLast4 ?? ""
            accountChoice = .other
        }
    }

    private func saveTransaction() {
        guard isValid, !saved, let amountMinor else { return }
        let (bankName, accountLast4) = savedAccount
        let epochMillis = Int64((selectedDate.timeIntervalSince1970 * 1000.0).rounded())

        if isTransferForm, let from = transfer.from, let to = transfer.to {
            // Its minor units are the From account's, whatever the picker last showed.
            guard selectedCurrency == from.currency else {
                selectedCurrency = from.currency
                return
            }
            let note = noteText.isEmpty ? nil : noteText
            if let editId = editingTransactionId {
                errorMessage = facade.updateTransfer(
                    transactionId: editId, amountMinor: amountMinor, currency: from.currency,
                    occurredAtEpochMillis: epochMillis, note: note,
                    fromBankName: from.bankName, fromAccountLast4: from.accountLast4,
                    toBankName: to.bankName, toAccountLast4: to.accountLast4
                )
            } else {
                errorMessage = facade.addTransfer(
                    pairId: transferPairId, amountMinor: amountMinor, currency: from.currency,
                    occurredAtEpochMillis: epochMillis, note: note,
                    fromBankName: from.bankName, fromAccountLast4: from.accountLast4,
                    toBankName: to.bankName, toAccountLast4: to.accountLast4
                )
            }
        } else if let editId = editingTransactionId {
            let snapshot = facade.updateTransactionAndLoadHome(
                transactionId: editId,
                merchantName: merchantName.trimmingCharacters(in: .whitespacesAndNewlines),
                category: selectedCategory,
                amountMinor: amountMinor,
                note: noteText.isEmpty ? nil : noteText,
                currency: selectedCurrency,
                transactionType: selectedType,
                occurredAtEpochMillis: epochMillis,
                bankName: bankName,
                accountLast4: accountLast4
            )
            errorMessage = snapshot.lastError
        } else if let reviewing {
            let snapshot = facade.addTransactionFromUnrecognizedSms(
                unrecognizedSmsId: reviewing.id,
                merchantName: merchantName.trimmingCharacters(in: .whitespacesAndNewlines),
                category: selectedCategory,
                amountMinor: amountMinor,
                note: noteText.isEmpty ? nil : noteText,
                currency: selectedCurrency,
                transactionType: selectedType,
                occurredAtEpochMillis: epochMillis,
                bankName: bankName,
                accountLast4: accountLast4
            )
            errorMessage = snapshot.lastError
        } else {
            let snapshot = facade.addTransactionAndLoadHome(
                merchantName: merchantName.trimmingCharacters(in: .whitespacesAndNewlines),
                category: selectedCategory,
                amountMinor: amountMinor,
                note: noteText.isEmpty ? nil : noteText,
                currency: selectedCurrency,
                transactionType: selectedType,
                occurredAtEpochMillis: epochMillis,
                bankName: bankName,
                accountLast4: accountLast4
            )
            errorMessage = snapshot.lastError
        }

        if errorMessage == nil {
            saved = true
            onSave?()
            dismiss()
        }
    }
}

private struct TransactionAmountCalculator: View {
    @State var expression: String
    let currency: String
    let onApply: (Int64) -> Void

    @Environment(\.dismiss) private var dismiss
    private let operators: [(symbol: Character, label: LocalizedStringKey)] = [
        ("+", "Add"), ("−", "Subtract"), ("×", "Multiply"), ("÷", "Divide"), ("(", "Open Parenthesis"), (")", "Close Parenthesis"),
    ]

    var body: some View {
        let calculation = AmountCalculation.evaluate(expression, currency: currency)
        NavigationStack {
            Form {
                Section {
                    TextField("Expression", text: $expression)
                        .keyboardType(.decimalPad)
                        .font(.title2.monospacedDigit())
                    HStack(spacing: 0) {
                        ForEach(operators.indices, id: \.self) { index in
                            Button {
                                if expression.count < AmountCalculation.lengthLimit { expression.append(operators[index].symbol) }
                            } label: {
                                Text(String(operators[index].symbol))
                                    .font(.title3)
                                    .frame(maxWidth: .infinity, minHeight: 44)
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel(Text(operators[index].label))
                        }
                    }
                } header: {
                    Text(currency)
                }
                if case .success(let amount) = calculation {
                    Section("Result") { MoneyText(minorUnits: amount, currency: currency) }
                } else if case .failure(let problem) = calculation, !expression.isEmpty {
                    Section { Text(problem.message).foregroundStyle(.secondary) }
                }
            }
            .navigationTitle("Amount Calculator")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Use Amount") {
                        guard let amount = try? calculation.get() else { return }
                        onApply(amount)
                        dismiss()
                    }
                    .disabled((try? calculation.get()) == nil)
                }
            }
        }
    }
}
