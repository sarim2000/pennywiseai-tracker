import Shared
import SwiftUI

/// A new loan, or a loan's own fields. Its currency is fixed once a payment was recorded.
struct AddEditLoanScreen: View {
    @ObservedObject var viewModel: LoansViewModel
    var editing: SharedLoanItem?
    /// The first payment's date, so the loan can't be dated after money was paid back on it.
    var firstPayment: Date?
    var onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var draft: LoanDraft
    @State private var currencies: [String] = []
    @State private var error: String?
    /// Made once per form, so saving twice can't add the loan twice.
    @State private var uid = UUID().uuidString

    init(viewModel: LoansViewModel, editing: SharedLoanItem? = nil, firstPayment: Date? = nil, onSave: @escaping () -> Void) {
        self.viewModel = viewModel
        self.editing = editing
        self.firstPayment = firstPayment
        self.onSave = onSave
        _draft = State(initialValue: editing.map { LoanDraft(loan: $0) } ?? LoanDraft(currency: CurrencyManager.shared.displayCurrency))
    }

    /// Payments are in the loan's currency, so it can't change once there are some.
    private var currencyLocked: Bool { (editing?.paymentCount ?? 0) > 0 }

    /// Up to today, or up to the end of the first payment's day when there is one.
    private var latestDate: Date {
        let now = Date()
        guard let firstPayment else { return now }
        let calendar = Calendar.current
        let endOfDay = calendar.date(byAdding: DateComponents(day: 1, second: -1), to: calendar.startOfDay(for: firstPayment)) ?? firstPayment
        return min(endOfDay, now)
    }

    var body: some View {
        Form {
            Section {
                Picker("Direction", selection: $draft.isLent) {
                    Text("I Lent").tag(true)
                    Text("I Borrowed").tag(false)
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets())
            }

            Section {
                TextField(draft.isLent ? "Who owes you?" : "Who do you owe?", text: $draft.personName)
                    .textInputAutocapitalization(.words)
                    .textContentType(.name)
            } header: {
                Text("Person")
            }

            Section {
                HStack {
                    Picker("Currency", selection: $draft.currency) {
                        ForEach(currencies, id: \.self) { Text($0).tag($0) }
                    }
                    .labelsHidden()
                    .fixedSize()
                    .disabled(currencyLocked)
                    TextField("Amount", text: $draft.amountText)
                        .keyboardType(.decimalPad)
                }
            } header: {
                Text("Amount")
            } footer: {
                if let problem = draft.amountProblem {
                    Text(problem).foregroundStyle(.red)
                } else if currencyLocked {
                    Text("This loan has payments in \(draft.currency), so its currency stays.")
                }
            }

            Section {
                DatePicker("Date", selection: $draft.date, in: ...latestDate, displayedComponents: .date)
                TextField("Note", text: $draft.note)
            } footer: {
                Text("Loans track money between you and someone else. They don't add transactions or change account balances.")
            }
        }
        .navigationTitle(editing == nil ? "New Loan" : "Edit Loan")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(editing == nil ? "Add" : "Save") { save() }
                    .disabled(!draft.canSave)
            }
        }
        .onAppear {
            // The same currency menu as a savings goal.
            currencies = GoalDraft.currencyOptions(
                display: CurrencyManager.shared.displayCurrency,
                accounts: viewModel.accountCurrencies(),
                current: draft.currency
            )
        }
        .alert("Couldn't Save Loan", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func save() {
        if let problem = viewModel.save(draft, editing: editing, uid: uid) {
            error = problem
            return
        }
        onSave()
        dismiss()
    }
}
