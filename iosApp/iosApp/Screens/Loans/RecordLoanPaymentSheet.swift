import Shared
import SwiftUI

/// Money paid back on a loan, in the loan's currency, never more than is left.
struct RecordLoanPaymentSheet: View {
    let loan: SharedLoanItem
    @ObservedObject var viewModel: LoansViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var draft: LoanPaymentDraft
    @State private var error: String?
    @State private var source: PlanningLinkCandidate?
    @State private var saving = false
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
                NavigationLink {
                    PlanningTransactionPicker(
                        load: { try await viewModel.planning.loanCandidates(loanId: loan.id) },
                        onSelect: selectSource
                    )
                } label: {
                    PlanningSourceLabel(source: source)
                }
                if source != nil {
                    Button("Clear Selection") { source = nil }
                }
            }

            Section {
                HStack {
                    Text(loan.currency)
                        .foregroundStyle(.secondary)
                    TextField("0.00", text: $draft.amountText)
                        .keyboardType(.decimalPad)
                        .font(.title2.bold())
                }
                Button {
                    fillMaximum()
                } label: {
                    MoneyText(
                        minorUnits: maximumMinor, currency: loan.currency,
                        prefix: source == nil ? String(localized: "Everything Left: ") : String(localized: "Available Share: ")
                    )
                }
            } header: {
                Text("Amount Paid Back")
            } footer: {
                if let problem = amountProblem {
                    Text(problem).foregroundStyle(.red)
                } else if draft.settles {
                    Text("This settles the loan.")
                } else if source != nil {
                    Text("Choose how much of the transaction went toward this repayment.")
                } else {
                    Text("This updates the loan only. It doesn't add a transaction or change an account balance.")
                }
            }

            Section {
                if let source {
                    LabeledContent("Date", value: Date(epochMillis: source.transaction.occurredAtEpochMillis)
                        .formatted(date: .abbreviated, time: .omitted))
                } else {
                    DatePicker("Date", selection: $draft.date, in: dateRange, displayedComponents: .date)
                }
                TextField("Note", text: $draft.note)
            }
        }
        .navigationTitle("Record Payment")
        .navigationBarTitleDisplayMode(.inline)
        .interactiveDismissDisabled(saving)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(saving)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { save() }
                    .disabled(!draft.canSave || amountProblem != nil || saving)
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

    private var maximumMinor: Int64 { min(loan.remainingMinor, source?.availableMinor ?? loan.remainingMinor) }

    private var amountProblem: String? {
        if let source, let amount = draft.amountMinor, amount > source.availableMinor {
            return String(localized: "That exceeds this transaction’s available share.")
        }
        return draft.problem
    }

    private func selectSource(_ candidate: PlanningLinkCandidate) {
        source = candidate
        fillMaximum()
    }

    private func fillMaximum() {
        draft.amountText = AmountFormatter.editText(minorUnits: maximumMinor, currency: loan.currency)
    }

    private func save() {
        if let source, let amount = draft.amountMinor {
            saving = true
            Task {
                defer { saving = false }
                do {
                    if let problem = try await viewModel.planning.addLoanRepayment(
                        uid: uid, loanId: loan.id, transactionId: source.transaction.transactionId,
                        amountMinor: amount, note: draft.note
                    ) {
                        error = problem
                    } else {
                        viewModel.loadLoan(id: loan.id)
                        dismiss()
                    }
                } catch {
                    self.error = String(localized: "Couldn’t save the repayment.")
                }
            }
            return
        }
        if let problem = viewModel.recordPayment(draft, loanId: loan.id, uid: uid) {
            error = problem
            return
        }
        dismiss()
    }
}
