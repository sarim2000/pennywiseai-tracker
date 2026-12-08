import Shared
import XCTest
@testable import iosApp

/// Where a reimbursable expense stands, and which rows offer the choice. Every value is made up.
final class ReimbursementStateTests: XCTestCase {
    private func row(_ type: String, status: String? = nil, pairId: String? = nil) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: 1, merchantName: "Test Hotel", category: "Travel", amountMinor: 10_005,
            currency: "JOD", transactionType: type, occurredAtEpochMillis: 1_781_481_600_000, note: nil,
            bankName: nil, accountLast4: nil, isRefund: false, excludedFromAnalytics: false, splits: [],
            transferPairId: pairId, isTransferIn: false, reimbursementStatus: status, billShareMinor: 0, billRepaymentMinor: 0
        )
    }

    func testEachStateStoresTheSharedNameAndReadsBack() {
        XCTAssertNil(ReimbursementState.none.stored)
        XCTAssertEqual(ReimbursementState.pending.stored, "PENDING")
        XCTAssertEqual(ReimbursementState.reimbursed.stored, "REIMBURSED")
        for state in ReimbursementState.allCases {
            XCTAssertEqual(ReimbursementState(stored: state.stored), state)
        }
        // A status this build doesn't know reads as none, not as a guess.
        XCTAssertEqual(ReimbursementState(stored: "PAID"), ReimbursementState.none)
    }

    func testOnlyMoneyOutOffersTheChoiceUnlessItAlreadyHasAStatus() {
        XCTAssertTrue(ReimbursementState.isOffered(for: row("EXPENSE")))
        XCTAssertTrue(ReimbursementState.isOffered(for: row("CREDIT")))
        XCTAssertFalse(ReimbursementState.isOffered(for: row("INCOME")))
        XCTAssertFalse(ReimbursementState.isOffered(for: row("TRANSFER", pairId: "pair-1")))
        // Marked before it was edited into something else: it can still be cleared.
        XCTAssertTrue(ReimbursementState.isOffered(for: row("INCOME", status: "PENDING")))
    }

    func testAListTagsOnlyRowsThatAreReimbursable() {
        XCTAssertNil(ReimbursementState(row("EXPENSE")).rowTag)
        XCTAssertEqual(ReimbursementState(row("EXPENSE", status: "PENDING")).rowTag, "Reimbursable")
        XCTAssertEqual(ReimbursementState(row("EXPENSE", status: "REIMBURSED")).rowTag, "Reimbursed")
    }

    func testMarkAllCountsOnlyMoneyOutNotYetMarked() {
        let rows = [
            row("EXPENSE"), row("CREDIT"), row("INCOME"),
            row("EXPENSE", status: "REIMBURSED"), row("TRANSFER", pairId: "pair-1"),
        ]
        let count = Reimbursements.shared.markable(rows: rows).count
        XCTAssertEqual(count, 2)
        XCTAssertEqual(ReimbursementState.markAllTitle(count), "Mark 2 expenses as reimbursable?")
        XCTAssertEqual(ReimbursementState.markAllTitle(1), "Mark 1 expense as reimbursable?")
    }
}
