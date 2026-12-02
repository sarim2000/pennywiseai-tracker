import Shared
import SwiftUI

struct AddEditTransactionView: View {
    let facade: PennyWiseSharedFacade
    var editingTransactionId: Int64? = nil
    var onSave: (() -> Void)?
    /// Set by callers that present this in a sheet (a pushed form has Back).
    var showsCancel = false
    /// A bank text no parser read: the add starts from it, and saving removes it in the same write.
    var reviewing: SharedUnrecognizedSmsItem? = nil

    @Environment(\.dismiss) private var dismiss

    @State private var merchantName = ""
    @State private var amountText = ""
    @State private var originalAmount: AmountFormatter.ExistingEntry?
    @State private var selectedType = "EXPENSE"
    @State private var selectedCategory = "Others"
    @State private var selectedCurrency = CurrencyManager.shared.displayCurrency
    @State private var selectedDate = Date()
    @State private var bankName = ""
    @State private var accountLast4 = ""
    @State private var noteText = ""
    @State private var categories: [String] = []
    @State private var accounts: [SharedAccountItem] = []
    @State private var accountChoice: AccountChoice = .none
    @State private var errorMessage: String?
    /// One save per form: a second tap while it closes must not try again.
    @State private var saved = false
    /// The amount came from a bank text in this currency: picking an account doesn't retag it.
    @State private var readCurrency: String?
    /// The row is split across categories: its parts fix the amount, currency and categories.
    @State private var isSplit = false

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

    private var isValid: Bool {
        !merchantName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            (amountMinor ?? 0) > 0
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

                    TextField("0.00", text: $amountText)
                        .keyboardType(.decimalPad)
                        .font(.title2.bold())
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

            Section("Details") {
                TextField("Merchant name", text: $merchantName)

                Picker("Type", selection: $selectedType) {
                    ForEach(transactionTypes, id: \.self) { type in
                        Text(type.capitalized).tag(type)
                    }
                }

                if isSplit {
                    LabeledContent("Category", value: "Split")
                } else {
                    Picker("Category", selection: $selectedCategory) {
                        ForEach(categories, id: \.self) { category in
                            Text(category).tag(category)
                        }
                    }
                }

                DatePicker("Date", selection: $selectedDate, displayedComponents: [.date, .hourAndMinute])
            }

            Section("Optional") {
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
                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    Text("Note")
                    TextField("Optional", text: $noteText, axis: .vertical)
                        .lineLimit(3 ... 6)
                        .foregroundStyle(.secondary)
                }
            }

        }
        .navigationTitle(isEditing ? "Edit Transaction" : "Add Transaction")
        .navigationBarTitleDisplayMode(.inline)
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
        .onAppear {
            loadCategories()
            accounts = facade.getAllAccounts()
            if let editId = editingTransactionId {
                loadExistingTransaction(editId)
            } else if let reviewing {
                startFrom(reviewing)
            }
        }
    }

    private func loadCategories() {
        let snapshot = facade.initializeAndLoadHome()
        let snapshotCategories = snapshot.categories
        categories = snapshotCategories.isEmpty ? ["Others"] : snapshotCategories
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

        if let editId = editingTransactionId {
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
