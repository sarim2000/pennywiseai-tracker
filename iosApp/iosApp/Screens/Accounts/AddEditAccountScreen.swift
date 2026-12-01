import Shared
import SwiftUI

struct AddEditAccountScreen: View {
    @ObservedObject var viewModel: AccountsViewModel
    var editBankName: String?
    var editAccountLast4: String?
    var editAccount: SharedAccountItem?
    var onSave: () -> Void
    @Environment(\.dismiss) private var dismiss

    @State private var bankName = ""
    @State private var originalBankName = ""
    @State private var accountLast4 = ""
    @State private var accountType = "SAVINGS"
    @State private var balanceText = ""
    @State private var originalBalanceText = ""
    @State private var currency = CurrencyManager.shared.displayCurrency

    private let accountTypes = ["SAVINGS", "CURRENT", "CREDIT"]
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
                        let filtered = String(newValue.filter(\.isNumber).prefix(4))
                        if filtered != newValue { accountLast4 = filtered }
                    }

                Picker("Account Type", selection: $accountType) {
                    ForEach(accountTypes, id: \.self) { type in
                        Text(type.capitalized).tag(type)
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
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") {
                    saveAccount()
                }
                .disabled(!isFormValid)
            }
        }
        .onAppear {
            if let account = editAccount {
                bankName = account.bankName
                originalBankName = account.bankName
                accountLast4 = account.accountLast4
                accountType = account.accountType ?? "SAVINGS"
                currency = account.currency
                balanceText = AmountFormatter.editText(minorUnits: account.balanceMinor, currency: account.currency)
                originalBalanceText = balanceText
            }
        }
    }

    private var isFormValid: Bool {
        !bankName.trimmingCharacters(in: .whitespaces).isEmpty &&
        accountLast4.count == 4 &&
        balanceMinor != nil
    }

    /// Nil when the balance can't be stored: Save stays off, nothing is renamed or written.
    /// A balance left as it opened saves as stored, even one finer than its currency is typed in
    /// now (a fractional yen saved before), so it can't block an unrelated edit.
    private var balanceMinor: Int64? {
        if let account = editAccount, balanceText == originalBalanceText, currency == account.currency {
            return account.balanceMinor
        }
        return AmountFormatter.minorUnits(field: balanceText, currency: currency)
    }

    private func saveAccount() {
        let trimmedName = bankName.trimmingCharacters(in: .whitespaces)
        guard let balanceMinor else { return }
        if isEditing && trimmedName != originalBankName {
            _ = viewModel.renameAccount(
                oldBankName: originalBankName,
                newBankName: trimmedName,
                accountLast4: accountLast4
            )
        }
        _ = viewModel.createAccount(
            bankName: trimmedName,
            accountLast4: accountLast4,
            accountType: accountType,
            balanceMinor: balanceMinor,
            currency: currency
        )
        onSave()
        dismiss()
    }
}
