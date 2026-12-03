import Shared
import SwiftUI

/// Money paid back on a loan, in the loan's currency, never more than is left.
struct RecordLoanPaymentSheet: View {
    let loan: SharedLoanItem
    @ObservedObject var viewModel: LoansViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var draft: LoanPaymentDraft
    @State private var error: String?
    /// Made once per sheet, so a second tap on Save records nothing more.
    @State private var uid = UUID().uuidString

    init(loan: SharedLoanItem, viewModel: LoansViewModel) {
        self.loan = loan
        self.viewModel = viewModel
        _draft = State(initialValue: LoanPaymentDraft(currency: loan.currency, remainingMinor: loan.remainingMinor))
    }

    /// From the day the loan was made to today: money can't be paid back before it changed hands.
    private var dateRange: ClosedRange<Date> {
        let now = Date()
        return min(Calendar.current.startOfDay(for: Date(epochMillis: loan.occurredAtEpochMillis)), now)...now
    }

    var body: some View {
        Form {
            Section {
                HStack {
                    Text(loan.currency)
                        .foregroundStyle(.secondary)
                    TextField("0.00", text: $draft.amountText)
                        .keyboardType(.decimalPad)
                        .font(.title2.bold())
                }
                Button {
                    draft.fillRemaining()
                } label: {
                    MoneyText(minorUnits: loan.remainingMinor, currency: loan.currency, prefix: "Everything Left: ")
                }
            } header: {
                Text("Amount Paid Back")
            } footer: {
                if let problem = draft.problem {
                    Text(problem).foregroundStyle(.red)
                } else if draft.settles {
                    Text("This settles the loan.")
                } else {
                    Text("This updates the loan only. It doesn't add a transaction or change an account balance.")
                }
            }

            Section {
                DatePicker("Date", selection: $draft.date, in: dateRange, displayedComponents: .date)
                TextField("Note", text: $draft.note)
            }
        }
        .navigationTitle("Record Payment")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { save() }
                    .disabled(!draft.canSave)
            }
        }
        .alert("Couldn't Save", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func save() {
        if let problem = viewModel.recordPayment(draft, loanId: loan.id, uid: uid) {
            error = problem
            return
        }
        dismiss()
    }
}
