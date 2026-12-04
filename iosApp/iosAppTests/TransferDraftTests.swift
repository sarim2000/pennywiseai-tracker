import Shared
import XCTest
@testable import iosApp

/// "Between my accounts" in Add: which accounts it offers and when Save is on. Synthetic accounts.
final class TransferDraftTests: XCTestCase {
    private func account(_ bank: String, _ last4: String = "", currency: String = "JOD", card: Bool = false) -> SharedAccountItem {
        SharedAccountItem(
            bankName: bank, accountLast4: last4, balanceMinor: 100_000, currency: currency,
            accountType: card ? "CREDIT" : "SAVINGS", isCreditCard: card, lastUpdatedEpochMillis: 0, lowBalanceThresholdMinor: nil
        )
    }

    func testOnlyAccountsThatHoldMoneyCanTakePart() {
        let wallet = account("Test Wallet"), savings = account("Test Savings", "0002"), card = account("Test Card", "0003", card: true)
        XCTAssertEqual(TransferDraft.eligible([wallet, card, savings]), [wallet, savings])
    }

    func testSaveWaitsForTwoDifferentAccountsInOneCurrency() {
        let wallet = account("Test Wallet"), savings = account("Test Savings", "0002")

        XCTAssertNil(TransferDraft(from: wallet, to: savings).problem)
        XCTAssertEqual(TransferDraft(from: wallet, to: nil).problem, "Pick the account the money leaves and the one it goes to.")
        XCTAssertEqual(TransferDraft(from: wallet, to: account("Test Wallet")).problem, "Pick two different accounts.")
        // Same bank, another last four, is another account.
        XCTAssertNil(TransferDraft(from: wallet, to: account("Test Wallet", "0009")).problem)
        XCTAssertEqual(
            TransferDraft(from: wallet, to: account("Test Dollars", currency: "USD")).problem,
            "Both accounts need to be in the same currency. This one goes from JOD to USD."
        )
        // A restored account's code can differ only in case: still one currency.
        XCTAssertNil(TransferDraft(from: wallet, to: account("Test Savings", "0002", currency: "jod")).problem)
    }
}
