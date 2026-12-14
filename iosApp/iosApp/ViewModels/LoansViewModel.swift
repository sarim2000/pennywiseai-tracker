import Foundation
import Shared

extension SharedLoanItem: @retroactive Identifiable {}
extension SharedLoanPaymentItem: @retroactive Identifiable {}

/// Money lent or borrowed. Loan tracking only: nothing here adds a transaction or moves an account
/// balance. Every write returns nil when saved, or the reason it wasn't.
@MainActor
final class LoansViewModel: ObservableObject {
    let facade: PennyWiseSharedFacade
    var planning: PlanningLinks { facade.planningLinks() }

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.facade = facade
    }

    @Published var loans: [SharedLoanItem] = []
    /// The loan a detail screen shows, and what was paid back on it, newest first.
    @Published var loan: SharedLoanItem?
    @Published var payments: [SharedLoanPaymentItem] = []

    var owedToMe: [SharedLoanItem] { loans.filter { $0.isLent && !$0.isSettled && !$0.isArchived } }
    var iOwe: [SharedLoanItem] { loans.filter { !$0.isLent && !$0.isSettled && !$0.isArchived } }
    var settled: [SharedLoanItem] { loans.filter { $0.isSettled && !$0.isArchived } }
    var archived: [SharedLoanItem] { loans.filter(\.isArchived) }

    func loadLoans() {
        loans = facade.getLoans()
    }

    func loadLoan(id: Int64) {
        loan = facade.getLoan(id: id)
        payments = facade.getLoanPayments(loanId: id)
    }

    /// The currencies a person uses on their accounts, for the loan's currency menu.
    func accountCurrencies() -> [String] {
        facade.getAllAccounts().map(\.currency)
    }

    func save(_ draft: LoanDraft, editing: SharedLoanItem?, uid: String) -> String? {
        guard let amount = draft.amountMinor else { return AmountFormatter.invalidAmountMessage }
        let person = draft.personName.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = draft.note.trimmingCharacters(in: .whitespacesAndNewlines)
        if let editing {
            return facade.updateLoan(
                id: editing.id, personName: person, isLent: draft.isLent, amountMinor: amount,
                currency: draft.currency, note: note.isEmpty ? nil : note, occurredAtEpochMillis: draft.date.epochMillis
            )
        }
        return facade.createLoan(
            uid: uid, personName: person, isLent: draft.isLent, amountMinor: amount,
            currency: draft.currency, note: note.isEmpty ? nil : note, occurredAtEpochMillis: draft.date.epochMillis
        )
    }

    func recordPayment(_ draft: LoanPaymentDraft, loanId: Int64, uid: String) -> String? {
        guard let amount = draft.amountMinor else { return AmountFormatter.invalidAmountMessage }
        let note = draft.note.trimmingCharacters(in: .whitespacesAndNewlines)
        let result = facade.addLoanPayment(
            uid: uid, loanId: loanId, amountMinor: amount, currency: draft.currency,
            occurredAtEpochMillis: draft.date.epochMillis, note: note.isEmpty ? nil : note
        )
        loadLoan(id: loanId)
        return result
    }

    func deletePayment(_ payment: SharedLoanPaymentItem) -> String? {
        let result = facade.deleteLoanPayment(id: payment.id)
        loadLoan(id: payment.loanId)
        return result
    }

    func delete(_ loan: SharedLoanItem) -> String? {
        facade.deleteLoan(id: loan.id) ? nil : String(localized: "This loan couldn't be deleted. Try again.")
    }
}
