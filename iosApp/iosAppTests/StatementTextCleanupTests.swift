import Shared
import XCTest
@testable import iosApp

/// PDFKit glues table columns together; the cleanup splits glued amounts
/// without cutting a three-decimal amount short. Every statement line here is made up.
final class StatementTextCleanupTests: XCTestCase {
    private func clean(_ text: String) -> String {
        StatementImportService.separatingGluedAmounts(text)
    }

    func testThreeDecimalAmountStaysWhole() {
        XCTAssertEqual(clean("Paid JOD 10.005 to TEST SHOP"), "Paid JOD 10.005 to TEST SHOP")
        XCTAssertEqual(clean("Amount\n1.235\nBalance"), "Amount\n1.235\nBalance")
        XCTAssertEqual(clean("Total 10.005"), "Total 10.005")
        XCTAssertEqual(clean("Paid 10.005."), "Paid 10.005.")
        XCTAssertEqual(clean("Paid 10.005, then 2.000"), "Paid 10.005, then 2.000")
    }

    func testGluedColumnsSplitIntoTwoAmounts() {
        XCTAssertEqual(clean("395.0012,345.00"), "395.00\n12,345.00")
        XCTAssertEqual(clean("395.00100.00"), "395.00\n100.00")
        XCTAssertEqual(clean("395.005.00"), "395.00\n5.00")
        XCTAssertEqual(clean("1.001.002.00"), "1.00\n1.00\n2.00")
    }

    func testGluedThreeDecimalColumnsKeepTheirThirdDecimal() {
        XCTAssertEqual(clean("10.005123.456"), "10.005\n123.456")
        XCTAssertEqual(clean("10.0051,000.000"), "10.005\n1,000.000")
        XCTAssertEqual(clean("1.0002,000.0003.500"), "1.000\n2,000.000\n3.500")
        XCTAssertEqual(clean("1.0001.000"), "1.000\n1.000")
        XCTAssertEqual(clean("10.0051,00,000.000"), "10.005\n1,00,000.000")
    }

    func testTwoDecimalColumnsWinWhenBothReadingsCouldWork() {
        XCTAssertEqual(clean("395.00123.456.00"), "395.00\n123.45\n6.00")
        XCTAssertEqual(clean("395.000.50"), "395.00\n0.50")
    }

    func testRunsThatAreNotAmountListsKeepTheOldHandling() {
        XCTAssertEqual(clean("Version 2.0.1"), "Version 2.0.1")
        XCTAssertEqual(clean("395.0001/01/2026"), "395.00\n01/01/2026")
    }

    /// Rupee amounts have two decimals, so a digit after them is the next column.
    func testRupeeAmountSplitsBeforeAnyGluedDigit() {
        XCTAssertEqual(clean("₹10.125"), "₹10.12\n5")
        XCTAssertEqual(clean("₹0.125 Jan 2026"), "₹0.12\n5 Jan 2026")
        XCTAssertEqual(clean("Rs. 1,250.501 Jan"), "Rs. 1,250.50\n1 Jan")
        XCTAssertEqual(clean("Rs.  0.125"), "Rs.  0.12\n5")
        XCTAssertEqual(clean("-₹500.00₹9,501.23"), "-₹500.00\n₹9,501.23")
    }

    func testCurrencySymbolJunctionSplits() {
        XCTAssertEqual(clean("395.00₹12,345.00"), "395.00\n₹12,345.00")
        XCTAssertEqual(clean("10.005₹1.00"), "10.005\n₹1.00")
        XCTAssertEqual(clean("395.00Rs 12.00"), "395.00\nRs 12.00")
    }

    /// A statement whose amount and balance columns arrived glued still reads
    /// each row's amount, not its balance.
    func testGluedStatementRowsParseAfterCleanup() throws {
        let statement = """
        slice small finance bank
        DATE DETAILS REF NO. AMOUNT BALANCE
        01 Jan '26 Interest Cr. for 31-Dec-2025 111122223333 ₹1.23₹10,001.23
        02 Jan '26 UPI-Debit-999900001111-TEST SHOP-ABCD0EFGH11-test@bank-Paid Via app
        2026010212345678 -₹500.00₹9,501.23
        """
        let cleaned = clean(statement)
        let parser = try XCTUnwrap(SharedStatementParserFactory.shared.getParser(text: cleaned))
        let amounts = parser.parse(text: cleaned).map(\.amountMinor)
        XCTAssertEqual(amounts, [123, 50_000])
    }
}
