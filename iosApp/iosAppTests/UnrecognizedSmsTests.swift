import Shared
import XCTest
@testable import iosApp

/// Bank texts no parser reads: held by the Shortcut path, then added or dismissed by the user.
/// Every bank wording, name and number here is made up.
final class UnrecognizedSmsTests: XCTestCase {
    private let facade = PennyWiseSharedFacade.companion.shared
    /// A known bank's text that reads like a spend, in a wording its parser doesn't know. A fresh
    /// reference each test: a text once added stays a duplicate (its fingerprint outlives the delete).
    private let unread = "HDFC Bank: Rs 320.00 sent towards TESTSHOP. Ref \(Int.random(in: 100_000...999_999))"
    private let otp = "Your OTP for a payment of Rs 500.00 at TESTSHOP is 000000. Do not share it. HDFC Bank"

    override func setUp() {
        super.setUp()
        // The on-device model would otherwise get the text first wherever it can run.
        UserDefaults.standard.set("unsupported", forKey: "PennyAIForceStatus")
        removeWaiting()
    }

    override func tearDown() {
        removeWaiting()
        UserDefaults.standard.removeObject(forKey: "PennyAIForceStatus")
        super.tearDown()
    }

    private func removeWaiting() {
        for message in facade.getUnrecognizedSms() where [unread, otp].contains(message.body) {
            _ = facade.deleteUnrecognizedSms(id: message.id)
        }
    }

    private func waiting(_ body: String) -> [SharedUnrecognizedSmsItem] {
        facade.getUnrecognizedSms().filter { $0.body == body }
    }

    func testTheShortcutHoldsAnUnreadBankTextOnceAndItCanBeAddedOnce() async throws {
        let first = await BankSmsImport.run(sender: "AX-HDFCBK-S", body: unread)
        XCTAssertTrue(first.message.contains("Unrecognized bank messages"), first.message)
        XCTAssertNotNil(first.alert)
        XCTAssertFalse(first.keepForRetry)

        // The same text again (a second automation, no sender this time) waits once and doesn't alert.
        let again = await BankSmsImport.run(sender: nil, body: unread)
        XCTAssertNil(again.alert)

        let held = try XCTUnwrap(waiting(unread).first)
        XCTAssertEqual(waiting(unread).count, 1)
        XCTAssertEqual(held.bankName, "HDFC Bank")
        XCTAssertEqual(held.amountMinor?.int64Value, 32_000)
        XCTAssertEqual(held.currency, "INR")

        let before = Set(facade.getAllTransactions().map(\.transactionId))
        func add() -> SharedHomeSnapshot {
            facade.addTransactionFromUnrecognizedSms(
                unrecognizedSmsId: held.id, merchantName: "Testshop", category: "Others", amountMinor: 32_000,
                note: nil, currency: "INR", transactionType: "EXPENSE", occurredAtEpochMillis: held.receivedAtEpochMillis,
                bankName: nil, accountLast4: nil
            )
        }
        XCTAssertNil(add().lastError)
        // A second tap finds the text gone: nothing more is saved.
        XCTAssertNotNil(add().lastError)

        let added = facade.getAllTransactions().filter { !before.contains($0.transactionId) }
        XCTAssertEqual(added.count, 1)
        XCTAssertTrue(waiting(unread).isEmpty)
        defer { added.forEach { _ = facade.deleteTransaction(transactionId: $0.transactionId) } }

        // The same text arriving again is the one just added: not held, not saved twice.
        let replay = await BankSmsImport.run(sender: nil, body: unread)
        XCTAssertEqual(replay.message, "Already saved")
        XCTAssertNil(replay.alert)
        XCTAssertTrue(waiting(unread).isEmpty)
    }

    func testOnlyATransactionLikeTextIsHeldAndNeverTheSetupSample() async {
        let otpOutcome = await BankSmsImport.run(sender: "AX-HDFCBK-S", body: otp)
        XCTAssertNil(otpOutcome.alert)
        XCTAssertTrue(waiting(otp).isEmpty)

        let sample = await BankSmsImport.run(sender: "AX-HDFCBK-S", body: unread, holdUnread: false)
        XCTAssertNil(sample.alert)
        XCTAssertTrue(waiting(unread).isEmpty)
    }

    func testADismissedTextIsGoneForGood() async throws {
        _ = await BankSmsImport.run(sender: "AX-HDFCBK-S", body: unread)
        let held = try XCTUnwrap(waiting(unread).first)

        XCTAssertTrue(facade.deleteUnrecognizedSms(id: held.id))
        XCTAssertTrue(facade.deleteUnrecognizedSms(id: held.id)) // twice is harmless
        XCTAssertTrue(waiting(unread).isEmpty)
    }

    func testTheHeldWordingHasNoFigureAndAlertsOnlyWhenNew() {
        let new = BankSmsImport.heldOutcome(bankName: "Test Bank", isNew: true)
        XCTAssertEqual(new.alert, new.message)
        XCTAssertNil(new.message.rangeOfCharacter(from: .decimalDigits))
        XCTAssertNil(BankSmsImport.heldOutcome(bankName: "Test Bank", isNew: false).alert)
    }

    // MARK: - Starting the Add

    private func item(
        bankName: String? = "Test Bank", amountMinor: Int64? = nil, currency: String? = nil, type: String? = nil,
        merchant: String? = nil, category: String? = nil, last4: String? = nil, sender: String = ""
    ) -> SharedUnrecognizedSmsItem {
        SharedUnrecognizedSmsItem(
            id: 1, sender: sender, body: "Test Bank: a message", receivedAtEpochMillis: 1_790_000_000_000,
            bankName: bankName, amountMinor: amountMinor.map { KotlinLong(value: $0) }, currency: currency,
            transactionType: type, merchantName: merchant, category: category, accountLast4: last4
        )
    }

    private let account = SharedAccountItem(
        bankName: "Test Bank", accountLast4: "0001", balanceMinor: 100_000, currency: "JOD",
        accountType: "SAVINGS", isCreditCard: false, lastUpdatedEpochMillis: 0, lowBalanceThresholdMinor: nil
    )

    func testTheAddStartsFromWhateverWasRead() {
        let draft = UnrecognizedSmsDraft(
            item(amountMinor: 10_005, currency: "JOD", type: "EXPENSE", merchant: "Test Shop", category: "Food", last4: "0001"),
            types: ["EXPENSE", "INCOME"], categories: ["Food", "Others"], accounts: [account]
        )
        XCTAssertEqual(draft.amountMinor, 10_005)
        XCTAssertEqual(draft.currency, "JOD")
        XCTAssertEqual(draft.transactionType, "EXPENSE")
        XCTAssertEqual(draft.category, "Food")
        XCTAssertEqual(draft.merchantName, "Test Shop")
        XCTAssertEqual(draft.account, account)
        XCTAssertEqual(draft.date, Date(timeIntervalSince1970: 1_790_000_000))
    }

    func testAnUnreadTextStartsWithOnlyItsDate() {
        let draft = UnrecognizedSmsDraft(item(category: "Gone"), types: ["EXPENSE"], categories: ["Others"], accounts: [account])
        XCTAssertNil(draft.amountMinor)
        XCTAssertNil(draft.currency)
        XCTAssertNil(draft.category) // not one of the user's categories
        XCTAssertNil(draft.account) // no last four to match
        XCTAssertEqual(draft.merchantName, "")
    }

    func testATextWithoutALastFourMatchesTheBanksOwnAccount() {
        let bankOnly = SharedAccountItem(
            bankName: "Test Bank", accountLast4: "", balanceMinor: 0, currency: "JOD",
            accountType: "SAVINGS", isCreditCard: false, lastUpdatedEpochMillis: 0, lowBalanceThresholdMinor: nil
        )
        let draft = UnrecognizedSmsDraft(item(), types: ["EXPENSE"], categories: ["Others"], accounts: [account, bankOnly])
        XCTAssertEqual(draft.account, bankOnly)
        XCTAssertEqual(draft.currency, "JOD")
    }

    func testATitleNamesTheBankOrTheSender() {
        XCTAssertEqual(UnrecognizedSmsDraft.title(of: item()), "Test Bank")
        XCTAssertEqual(UnrecognizedSmsDraft.title(of: item(bankName: nil, sender: "TESTBK")), "TESTBK")
        XCTAssertEqual(UnrecognizedSmsDraft.title(of: item(bankName: nil)), "Bank message")
    }
}
