import Foundation
import Shared

/// Where a reimbursable expense stands: money paid out that someone, often an employer, pays
/// back. A label only: the row counts as spending whatever its state, and "paid back" adds no
/// income ([Reimbursements] in shared). Stored as the shared names; `.none` is no status.
enum ReimbursementState: String, CaseIterable, Identifiable {
    case none
    case pending
    case reimbursed

    var id: Self { self }

    init(stored: String?) {
        switch stored {
        case Reimbursements.shared.PENDING: self = .pending
        case Reimbursements.shared.REIMBURSED: self = .reimbursed
        default: self = .none
        }
    }

    init(_ row: SharedRecentTransactionItem) {
        self.init(stored: row.reimbursementStatus)
    }

    /// What the shared store keeps: nil when it isn't a reimbursable expense.
    var stored: String? {
        switch self {
        case .none: return nil
        case .pending: return Reimbursements.shared.PENDING
        case .reimbursed: return Reimbursements.shared.REIMBURSED
        }
    }

    /// The choice on a transaction's details, after "Reimbursable".
    var title: String {
        switch self {
        case .none: return String(localized: "No")
        case .pending: return String(localized: "Waiting")
        case .reimbursed: return String(localized: "Paid Back")
        }
    }

    /// The tag beside a row's category in a list; nil for a row that isn't one.
    var rowTag: String? {
        switch self {
        case .none: return nil
        case .pending: return String(localized: "Reimbursable")
        case .reimbursed: return String(localized: "Reimbursed")
        }
    }

    /// Whether the row's details offer the choice: money out that isn't a transfer, or a row that
    /// already has a status (so it can always be cleared).
    static func isOffered(for row: SharedRecentTransactionItem) -> Bool {
        row.transferPairId == nil && (Reimbursements.shared.canCarry(transactionType: row.transactionType) || ReimbursementState(row) != .none)
    }

    /// "Mark 3 expenses as reimbursable?" for a trip's confirm.
    static func markAllTitle(_ count: Int) -> String {
        count == 1
            ? String(localized: "Mark 1 expense as reimbursable?")
            : String(localized: "Mark \(count) expenses as reimbursable?")
    }
}
