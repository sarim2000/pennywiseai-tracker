import Shared
import SwiftUI

struct AddEditAccountScreen: View {
    @ObservedObject var viewModel: AccountsViewModel
    var editAccount: SharedAccountItem?
    var onSave: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    @State private var bankName = ""
    @State private var originalBankName = ""
    @State private var accountLast4 = ""
    @State private var accountType = "SAVINGS"
    @State private var balanceText = ""
    @State private var originalBalance: AmountFormatter.ExistingEntry?
    @State private var currency = CurrencyManager.shared.displayCurrency
    @State private var saveError: String?
    @State private var saving = false

    private let accountTypes = ["SAVINGS", "CURRENT", "CASH", "CREDIT"]
    private let currencies = CurrencyPickerScreen.currencies.map(\.code)

    private var isEditing: Bool { editAccount != nil }

    var body: some View {
        Form {
            Section("Account Details") {
                TextField("Bank Name", text: $bankName)
                    .autocorrectionDisabled()

                TextField("Last 4 Digits", text: $accountLast4)
                    .keyboardType(.numberPad)
                    .disabled(isEditing)
                    .onChange(of: accountLast4) { newValue in
                        guard !isEditing else { return }
                        let digits = AccountSuffixInput.canonical(newValue)
                        if digits != newValue { accountLast4 = digits }
                    }

                Picker("Account Type", selection: $accountType) {
                    ForEach(accountTypes, id: \.self) { type in
                        Text(AccountDisplayLabels.type(type)).tag(type)
                    }
                }
            }

            Section {
                TextField(isEditing ? "Current Balance" : "Initial Balance", text: $balanceText)
                    .keyboardType(.decimalPad)
                if balanceMinor == nil, let problem = AmountFormatter.entryProblem(field: balanceText, currency: currency) {
                    Text(problem)
                        .font(.footnote)
                        .foregroundStyle(.red)
                }

                Picker("Currency", selection: $currency) {
                    ForEach(currencies, id: \.self) { curr in
                        Text(curr).tag(curr)
                    }
                }
            } header: {
                Text("Balance")
            } footer: {
                // A card's balance is what's owed, so it isn't moved by what you add.
                if !isEditing && accountType != "CREDIT" {
                    Text("Income and expenses you add to this account move its balance.")
                }
            }
        }
        .navigationTitle(isEditing ? "Edit Account" : "Add Account")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(saving)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") {
                    Task { await saveAccount() }
                }
                .disabled(!isFormValid || saving)
            }
        }
        .interactiveDismissDisabled(saving)
        .alert("Couldn’t save account", isPresented: Binding(
            get: { saveError != nil }, set: { if !$0 { saveError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            if let saveError { Text(saveError) }
        }
        .onAppear {
            if let account = editAccount {
                bankName = account.bankName
                originalBankName = account.bankName
                accountLast4 = account.accountLast4
                accountType = account.accountType ?? "SAVINGS"
                currency = account.currency
                let balance = AmountFormatter.ExistingEntry(minorUnits: account.balanceMinor, currency: account.currency)
                originalBalance = balance
                balanceText = balance.text
            }
        }
    }

    private var isFormValid: Bool {
        !bankName.trimmingCharacters(in: .whitespaces).isEmpty &&
        (isEditing ? accountLast4 : AccountSuffixInput.canonical(accountLast4)).count == 4 &&
        balanceMinor != nil
    }

    /// Nil when the balance can't be stored: Save stays off, nothing is renamed or written.
    /// A balance left as it opened saves as stored, even one finer than its currency is typed in
    /// now (a fractional yen saved before), so it can't block an unrelated edit.
    private var balanceMinor: Int64? {
        originalBalance?.unchangedMinorUnits(field: balanceText, currency: currency)
            ?? AmountFormatter.minorUnits(field: balanceText, currency: currency)
    }

    private func saveAccount() async {
        let trimmedName = bankName.trimmingCharacters(in: .whitespaces)
        let last4 = isEditing ? accountLast4 : AccountSuffixInput.canonical(accountLast4)
        guard !saving, last4.count == 4, let balanceMinor else { return }
        saving = true
        defer { saving = false }
        do {
            if isEditing {
                try await viewModel.facade.editAccount(
                    oldBankName: originalBankName, newBankName: trimmedName, accountLast4: accountLast4,
                    accountType: accountType, balanceMinor: balanceMinor, currency: currency
                )
                BankMessagePreferences.preserveIgnoreAfterRename(
                    from: originalBankName, to: trimmedName, last4: accountLast4, profileID: viewModel.facade.profileId
                )
                if let editAccount {
                    viewModel.moveHomePreferences(
                        from: editAccount, to: trimmedName, last4: accountLast4, currency: currency, carryHidden: true
                    )
                }
            } else if viewModel.accounts.contains(where: { $0.bankName == trimmedName && $0.accountLast4 == last4 }) {
                saveError = String(localized: "An account with those details already exists.")
                return
            } else if !viewModel.createAccount(
                bankName: trimmedName, accountLast4: last4, accountType: accountType,
                balanceMinor: balanceMinor, currency: currency
            ) {
                saveError = String(localized: "Check the account details and try again.")
                return
            }
            onSave(trimmedName)
            dismiss()
        } catch {
            saveError = error.localizedDescription
        }
    }
}

/// Account and card identifiers use ASCII digits so they match bank message suffixes.
enum AccountSuffixInput {
    static func canonical(_ input: String) -> String {
        let digits = input.compactMap { character -> Int? in
            guard character.unicodeScalars.count == 1, let scalar = character.unicodeScalars.first,
                  scalar.properties.numericType == .decimal, let value = scalar.properties.numericValue else { return nil }
            return Int(value)
        }
        return digits.prefix(4).map(String.init).joined()
    }
}
