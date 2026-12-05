import Shared
import SwiftUI

enum TaughtBankSmsPreferences {
    static let storageKey = "taughtSmsTemplatesV1"

    static func raw(profileId: String, defaults: UserDefaults = .standard) -> String {
        defaults.string(forKey: LocalProfilePreferences.key(storageKey, profileId: profileId)) ?? ""
    }

    static func write(_ value: String, profileId: String, defaults: UserDefaults = .standard) {
        defaults.set(value, forKey: LocalProfilePreferences.key(storageKey, profileId: profileId))
    }
}

struct TaughtBankSmsScreen: View {
    private let profileId: String
    @State private var raw: String
    @State private var adding = false

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        profileId = facade.profileId
        _raw = State(initialValue: TaughtBankSmsPreferences.raw(profileId: facade.profileId))
    }

    var body: some View {
        List {
            let templates = TaughtBankSms.shared.catalog(raw: raw)
            Section {
                if templates.isEmpty {
                    Text("No message templates yet.").foregroundStyle(.secondary)
                }
                ForEach(templates, id: \.id) { template in
                    VStack(alignment: .leading, spacing: AppSpacing.xs) {
                        Text(template.bankName)
                        Text("\(template.sender) · \(template.currency)")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    .swipeActions {
                        Button("Remove", role: .destructive) {
                            let value = TaughtBankSmsPreferences.raw(profileId: profileId)
                            update(TaughtBankSms.shared.delete(raw: value, id: template.id))
                        }
                    }
                }
            } footer: {
                Text("A matching message becomes a draft for you to review. The app keeps the template, while the example stays in the editor.")
            }
        }
        .navigationTitle("Bank Message Templates")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("Add Template", systemImage: "plus") { adding = true }
            }
        }
        .sheet(isPresented: $adding) {
            TeachBankMessageEditor(profileId: profileId, onSave: update)
        }
    }

    private func update(_ value: String) {
        TaughtBankSmsPreferences.write(value, profileId: profileId)
        raw = value
    }
}

private struct TeachBankMessageEditor: View {
    let profileId: String
    let onSave: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var bank = ""
    @State private var sender = ""
    @State private var example = ""
    @State private var type = "EXPENSE"
    @State private var currency = CurrencyManager.shared.displayCurrency
    @State private var decimal = "infer"
    @State private var merchant = ""
    @State private var account = ""
    @State private var amountStart: Int32?
    @State private var error = false

    private var numbers: [TaughtSmsSelection] { TaughtBankSms.shared.amountOptions(body: example) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Bank name", text: $bank)
                    TextField("Sender ID", text: $sender)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                    TextEditor(text: $example).frame(minHeight: 110).accessibilityLabel("Example message")
                } header: {
                    Text("Bank Message")
                } footer: {
                    Text("Use an example of an approved transaction and replace any private names or references before teaching it.")
                }
                if !numbers.isEmpty {
                    Section("Transaction Details") {
                        Picker("Amount in example", selection: $amountStart) {
                            Text("Choose amount").tag(nil as Int32?)
                            ForEach(numbers, id: \.start) { number in
                                let position = Int(number.start) + 1
                                Text("\(number.text) at character \(position)").tag(Optional(number.start))
                            }
                        }
                        Picker("Type", selection: $type) {
                            Text("Expense").tag("EXPENSE")
                            Text("Income").tag("INCOME")
                            Text("Card Purchase").tag("CREDIT")
                        }
                        Picker("Currency", selection: $currency) {
                            ForEach(CurrencyPickerScreen.currencies, id: \.code) { Text($0.code).tag($0.code) }
                        }
                        Picker("Decimal Separator", selection: $decimal) {
                            Text("Automatic").tag("infer")
                            Text("Period").tag("DOT_DECIMAL")
                            Text("Comma").tag("COMMA_DECIMAL")
                        }
                        TextField("Merchant as written (optional)", text: $merchant)
                        TextField("Account digits as written (optional)", text: $account)
                    }
                }
                if error {
                    Text("This example did not match the selected fields. Check the sender, amount and decimal separator.")
                        .foregroundStyle(.red)
                }
            }
            .navigationTitle("Teach Bank Message")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: example) { _ in amountStart = nil; error = false }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        .disabled(bank.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || sender.isEmpty || amountStart == nil)
                }
            }
        }
    }

    private func save() {
        guard let selection = numbers.first(where: { $0.start == amountStart }),
              let value = TaughtBankSms.shared.save(
                raw: TaughtBankSmsPreferences.raw(profileId: profileId), id: UUID().uuidString,
                sender: sender, body: example, amount: selection, merchant: merchant, account: account,
                type: type, currency: currency, bank: bank, amountFormat: decimal == "infer" ? nil : decimal
              ) else {
            error = true
            return
        }
        onSave(value)
        dismiss()
    }
}
