import Shared
import XCTest
@testable import iosApp

/// The loan form and the Record Payment sheet: what they read from the fields and when Save is on.
/// Synthetic loans only.
final class LoanDraftTests: XCTestCase {
    private let english = Locale(identifier: "en_US")
    private let german = Locale(identifier: "de_DE")

    private func loan(amount: Int64 = 50_000, paid: Int64 = 0, currency: String = "JOD", isLent: Bool = true) -> SharedLoanItem {
        SharedLoanItem(
            id: 1, uid: "loan-1", personName: "Test Person", isLent: isLent, amountMinor: amount, currency: currency,
            paidMinor: paid, remainingMinor: amount - paid, isSettled: amount == paid, note: nil,
            occurredAtEpochMillis: 1_781_481_600_000, paymentCount: paid > 0 ? 1 : 0, lastPaymentEpochMillis: nil,
            isArchived: false
        )
    }

    func testThreeDecimalAmountIsReadInFils() {
        var draft = LoanDraft(currency: "JOD", locale: english)
        draft.personName = "Test Person"
        draft.amountText = "10.005"
        XCTAssertEqual(draft.amountMinor, 10_005)
        XCTAssertTrue(draft.canSave)
        XCTAssertTrue(draft.isLent, "a new loan starts as money lent")
    }

    func testCommaKeyboardReadsTheSameAmount() {
        var draft = LoanDraft(currency: "EUR", locale: german)
        draft.amountText = "12,75"
        XCTAssertEqual(draft.amountMinor, 1275)
    }

    func testSaveWaitsForAPersonAndAnAmountAboveZero() {
        var draft = LoanDraft(currency: "USD", locale: english)
        draft.amountText = "50"
        XCTAssertFalse(draft.canSave, "nobody named")
        draft.personName = "  "
        XCTAssertFalse(draft.canSave, "a blank name")
        draft.personName = "Test Person"
        XCTAssertTrue(draft.canSave)
        draft.amountText = "0"
        XCTAssertEqual(draft.amountProblem, "The amount must be above zero.")
        XCTAssertFalse(draft.canSave)
        draft.amountText = ""
        XCTAssertNil(draft.amountProblem, "an empty field isn't scolded")
        XCTAssertFalse(draft.canSave)
    }

    func testEditingCantLowerTheAmountBelowWhatWasPaidBack() {
        var draft = LoanDraft(loan: loan(amount: 50_000, paid: 20_000), locale: english)
        XCTAssertEqual(draft.amountText, "50.000")
        XCTAssertEqual(draft.personName, "Test Person")
        XCTAssertTrue(draft.canSave)
        draft.amountText = "19.999"
        XCTAssertEqual(draft.amountProblem, "It can't be less than what was already paid back.")
        XCTAssertFalse(draft.canSave)
        draft.amountText = "20"
        XCTAssertTrue(draft.canSave, "paid down to exactly zero left is a settled loan")
    }

    func testLendFiftyGetTwentyBack() {
        var payment = LoanPaymentDraft(currency: "JOD", remainingMinor: 50_000, locale: english)
        payment.amountText = "20"
        XCTAssertEqual(payment.amountMinor, 20_000)
        XCTAssertTrue(payment.canSave)
        XCTAssertFalse(payment.settles)
    }

    func testAPaymentCantBeMoreThanIsLeft() {
        var payment = LoanPaymentDraft(currency: "JOD", remainingMinor: 30_000, locale: english)
        payment.amountText = "30.001"
        XCTAssertEqual(payment.problem, "That's more than is left on this loan.")
        XCTAssertFalse(payment.canSave)
        payment.amountText = "-5"
        XCTAssertFalse(payment.canSave)
        payment.amountText = "0"
        XCTAssertEqual(payment.problem, "Enter an amount above zero.")
    }

    func testEverythingLeftFillsTheExactRemainderAndSettles() {
        var payment = LoanPaymentDraft(currency: "JOD", remainingMinor: 10_005, locale: english)
        payment.fillRemaining()
        XCTAssertEqual(payment.amountText, "10.005")
        XCTAssertEqual(payment.amountMinor, 10_005)
        XCTAssertTrue(payment.settles)
        XCTAssertTrue(payment.canSave)
    }

    func testUPIRequestUsesTheOutstandingINRAmountAndEncodesUserInput() throws {
        let debt = loan(amount: 12_345, paid: 340, currency: "INR")
        XCTAssertTrue(BillSharePaymentRequest.eligible(debt, shares: [share(12_345)]))
        let url = try XCTUnwrap(BillSharePaymentRequest.link(payee: "  sample.payee@fixture  ", name: "Sample & Example + Co",
                                                            amountMinor: debt.remainingMinor, currency: debt.currency))
        let components = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        XCTAssertEqual(components.scheme, "upi")
        XCTAssertEqual(components.host, "pay")
        let items = Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).compactMap { item in item.value.map { (item.name, $0) } })
        XCTAssertEqual(items, ["pa": "sample.payee@fixture", "pn": "Sample & Example + Co", "am": "120.05", "cu": "INR"])
        XCTAssertTrue(url.absoluteString.contains("Sample%20%26%20Example%20%2B%20Co"))
    }

    func testUPIRequestRejectsSettledBorrowedForeignCurrencyAndMixedLoans() {
        XCTAssertFalse(BillSharePaymentRequest.eligible(loan(amount: 1, paid: 1, currency: "INR"), shares: [share(1)]))
        XCTAssertFalse(BillSharePaymentRequest.eligible(loan(currency: "INR", isLent: false), shares: [share(50_000)]))
        XCTAssertFalse(BillSharePaymentRequest.eligible(loan(currency: "USD"), shares: [share(50_000)]))
        XCTAssertFalse(BillSharePaymentRequest.eligible(loan(currency: "INR"), shares: [share(10_000)]))
        XCTAssertNil(BillSharePaymentRequest.link(payee: "test@fixture&cu=USD", name: "", amountMinor: 1, currency: "INR"))
        XCTAssertNil(BillSharePaymentRequest.link(payee: "test@fixture", name: "", amountMinor: 0, currency: "INR"))
        XCTAssertNil(BillSharePaymentRequest.link(payee: "test@fixture", name: "", amountMinor: 1, currency: "JOD"))
    }

    private func share(_ amount: Int64) -> SharedBillShareItem {
        SharedBillShareItem(uid: "fixture-share", transactionId: nil, loanId: 1, personName: "Sample Person",
                            amountMinor: amount, currency: "INR", occurredAtEpochMillis: 1_781_481_600_000)
    }
}
