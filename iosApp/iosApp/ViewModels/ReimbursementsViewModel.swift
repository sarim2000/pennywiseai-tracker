import Foundation
import Shared

/// Reimbursable expenses: what is still waiting to be paid back, and what was. Nothing here adds
/// income, changes how a row counts, or moves a balance.
@MainActor
final class ReimbursementsViewModel: ObservableObject {
    private let facade = PennyWiseSharedFacade.companion.shared

    /// Newest first.
    @Published var waiting: [SharedRecentTransactionItem] = []
    @Published var paidBack: [SharedRecentTransactionItem] = []
    /// What is still owed, one line per currency, never added across them.
    @Published var owed: [CurrencyTotal] = []
    @Published var loaded = false

    func load() {
        let rows = facade.getReimbursements()
        waiting = rows.filter { ReimbursementState($0) == .pending }
        paidBack = rows.filter { ReimbursementState($0) == .reimbursed }
        owed = Reimbursements.shared.pending(rows: rows)
        loaded = true
    }

    /// Nil when saved, else why not.
    func set(_ row: SharedRecentTransactionItem, to state: ReimbursementState) -> String? {
        let saved = facade.setReimbursementStatus(transactionId: row.transactionId, status: state.stored)
        // Read back either way: a row deleted elsewhere drops off the list.
        load()
        return saved ? nil : "This transaction couldn't be updated. It may have been deleted."
    }
}
