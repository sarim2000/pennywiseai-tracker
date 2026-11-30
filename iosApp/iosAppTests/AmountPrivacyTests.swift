import Shared
import XCTest
@testable import iosApp

/// Hide amounts: what the screen shows versus what leaves the app. Every number is made up.
final class AmountPrivacyTests: XCTestCase {
    private var savedHidden: Any?

    override func setUp() {
        super.setUp()
        savedHidden = UserDefaults.standard.object(forKey: AmountPrivacy.storageKey)
    }

    override func tearDown() {
        UserDefaults.standard.set(savedHidden, forKey: AmountPrivacy.storageKey)
        super.tearDown()
    }

    func testTheDisplayHelperMasksOnlyWhileHidden() {
        XCTAssertEqual(AmountPrivacy.display(minorUnits: 10005, currency: "JOD", hidden: true), AmountPrivacy.mask)
        XCTAssertEqual(
            AmountPrivacy.display(minorUnits: 10005, currency: "JOD", hidden: false),
            AmountFormatter.format(minorUnits: 10005, currency: "JOD")
        )
    }

    func testHiddenUnconvertedLinesLoseTheirSignAndFigure() {
        let total = ConvertedTotal(
            currency: "JOD",
            amountMinor: 10005,
            unconverted: [CurrencyTotal(currency: "USD", amountMinor: 1250), CurrencyTotal(currency: "EUR", amountMinor: -300)]
        )
        XCTAssertEqual(total.unconvertedLines(hidden: true), ["••••", "••••"])
        XCTAssertEqual(total.unconvertedLines(negated: true, hidden: true), ["••••", "••••"])
        let shown = total.unconvertedLines(hidden: false)
        XCTAssertEqual(shown.count, 2)
        XCTAssertTrue(shown[0].hasPrefix("+ "), shown[0])
        XCTAssertTrue(shown[0].contains("12.50"), shown[0])
    }

    func testFreeTextLosesEveryFigureWhileHidden() {
        let text = "This month: ₹1,200.50 spent, 45 JOD received on Nov 3."
        XCTAssertEqual(AmountPrivacy.maskAmounts(in: text, hidden: false), text)
        XCTAssertEqual(
            AmountPrivacy.maskAmounts(in: text, hidden: true),
            "This month: •••• spent, •••• received on Nov ••••."
        )
        XCTAssertEqual(AmountPrivacy.maskAmounts(in: "coffee 120 at Corner Cafe", hidden: true), "coffee •••• at Corner Cafe")
        XCTAssertEqual(AmountPrivacy.maskAmounts(in: "Added JD 10.005 at Corner Cafe.", hidden: true), "Added •••• at Corner Cafe.")
        XCTAssertEqual(AmountPrivacy.maskAmounts(in: "Deleted $8 at Corner Cafe.", hidden: true), "Deleted •••• at Corner Cafe.")
        XCTAssertEqual(AmountPrivacy.maskAmounts(in: "Paid UGX 1500 at Corner Cafe.", hidden: true), "Paid •••• at Corner Cafe.")
    }

    func testVoiceOverSaysHiddenRatherThanBullets() {
        XCTAssertEqual(AmountPrivacy.spoken("of ••••"), "of hidden amount")
    }

    func testTheShortcutResultKeepsTheFigureButTheNotificationDoesNot() {
        let hidden = BankSmsImport.savedOutcome(
            amount: "JD 10.005", merchant: "Corner Cafe", isIncome: false, readByAI: false, id: 1, hidden: true
        )
        XCTAssertEqual(hidden.message, "Saved JD 10.005 at Corner Cafe")
        XCTAssertEqual(hidden.alert, "New expense at Corner Cafe")
        XCTAssertEqual(hidden.dialog, "Saved an expense at Corner Cafe")

        let shown = BankSmsImport.savedOutcome(
            amount: "JD 10.005", merchant: "Corner Cafe", isIncome: false, readByAI: false, id: 1, hidden: false
        )
        XCTAssertEqual(shown.alert, "Spent JD 10.005 at Corner Cafe")
        XCTAssertEqual(shown.dialog, shown.message)

        let ai = BankSmsImport.savedOutcome(
            amount: "$40", merchant: "Payroll", isIncome: true, readByAI: true, id: 2, hidden: true
        )
        XCTAssertEqual(ai.message, "Read by AI: $40 from Payroll – check it")
        XCTAssertFalse(ai.alert?.contains("40") ?? true, ai.alert ?? "")
        XCTAssertFalse(ai.dialog.contains("40"), ai.dialog)
    }

    func testSiriLeavesTheFigureOutWhileHidden() {
        let hidden = LogExpenseIntent.loggedWording(amount: "$4.50", merchant: "Corner Cafe", hidden: true)
        XCTAssertEqual(hidden.message, "Logged $4.50 at Corner Cafe")
        XCTAssertEqual(hidden.dialog, "Logged an expense at Corner Cafe")
        let shown = LogExpenseIntent.loggedWording(amount: "$4.50", merchant: "Corner Cafe", hidden: false)
        XCTAssertEqual(shown.dialog, shown.message)
    }

    func testCsvExportKeepsRealAmountsWhileHidden() throws {
        UserDefaults.standard.set(true, forKey: AmountPrivacy.storageKey)
        XCTAssertTrue(AmountPrivacy.isHidden)
        let item = SharedRecentTransactionItem(
            transactionId: 1, merchantName: "Corner Cafe", category: "Food & Dining", amountMinor: 10005,
            currency: "JOD", transactionType: "EXPENSE", occurredAtEpochMillis: 1_700_000_000_000,
            note: nil, bankName: nil, accountLast4: nil, isRefund: false, excludedFromAnalytics: false, splits: [],
            transferPairId: nil, isTransferIn: false, reimbursementStatus: nil
        )
        let url = try XCTUnwrap(CsvExporter.generateCSV(from: [item]))
        defer { try? FileManager.default.removeItem(at: url) }
        let csv = try String(contentsOf: url, encoding: .utf8)
        XCTAssertTrue(csv.contains("10.005"), csv)
        XCTAssertFalse(csv.contains(AmountPrivacy.mask), csv)
        // The plain formatter stays pure: exports and model tools call it directly.
        XCTAssertNotEqual(AmountFormatter.format(minorUnits: 10005, currency: "JOD"), AmountPrivacy.mask)
    }
}
