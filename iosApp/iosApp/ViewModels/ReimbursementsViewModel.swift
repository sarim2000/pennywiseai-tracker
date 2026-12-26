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
    /// The last read failed. What was shown before stays, so a failure never reads as "none".
    @Published var loadFailed = false

    func load() {
        guard let rows = facade.getReimbursements() else {
            loadFailed = true
            return
        }
        waiting = rows.filter { ReimbursementState($0) == .pending }
        paidBack = rows.filter { ReimbursementState($0) == .reimbursed }
        owed = Reimbursements.shared.pending(rows: rows)
        loaded = true
        loadFailed = false
    }

    /// Nil when saved, else why not.
    func set(_ row: SharedRecentTransactionItem, to state: ReimbursementState) -> String? {
        let saved = facade.setReimbursementStatus(transactionId: row.transactionId, status: state.stored)
        // Read back either way: a row deleted elsewhere drops off the list.
        load()
        return saved ? nil : String(localized: "This transaction couldn't be updated. It may have been deleted.")
    }
}
