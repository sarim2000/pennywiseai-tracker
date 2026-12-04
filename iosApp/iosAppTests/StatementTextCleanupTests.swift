import PDFKit
import Shared
import UIKit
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

    func testPennyWiseCSVReadsQuotedNotesAndKeepsExactCurrencyAmounts() throws {
        let csv = """
        Date,Time,Merchant,Category,Type,Amount,Currency,Bank,Account,Description
        2026-09-18,12:00:00,"Test ""Coffee"", Shop",Food,Expense,1.235,JOD,,,"Line one
        Line two"
        2026-09-18,12:00:00,Sample Shop,Shopping,Expense,1.235,USD,,,
        """
        let table = try StatementSpreadsheet.readCSV(Data(csv.utf8))
        let result = StatementSpreadsheetRows.exported(table, defaultCurrency: "INR")
        XCTAssertTrue(table.isPennyWiseExport)
        XCTAssertEqual(result.invalidRows, [3])
        let row = try XCTUnwrap(result.rows.first)
        XCTAssertEqual(row.amountMinor, 1235)
        XCTAssertEqual(row.currency, "JOD")
        XCTAssertEqual(row.merchant, #"Test "Coffee", Shop"#)
        XCTAssertEqual(row.note, "Line one\nLine two")
        XCTAssertEqual(row.ruleLocalTimestamp, "2026-09-18T12:00")
    }

    func testExportedAccountsRequireADigitOnlyNumberOrKnownMask() throws {
        let csv = """
        Date,Time,Merchant,Category,Type,Amount,Currency,Bank,Account
        2026-09-18,12:00:00,Fixture one,Food,Expense,1.235,JOD,Fixture Bank,XX1234
        2026-09-18,12:00:00,Fixture two,Food,Expense,1.235,JOD,Fixture Bank,00005678
        2026-09-18,12:00:00,Fixture three,Food,Expense,1.235,JOD,Fixture Bank,Unknown1234
        """
        let table = try StatementSpreadsheet.readCSV(Data(csv.utf8))
        let rows = StatementSpreadsheetRows.exported(table, defaultCurrency: "JOD").rows
        XCTAssertEqual(rows.map(\.accountLast4), ["1234", "5678", nil])
        XCTAssertTrue(rows.allSatisfy { $0.bankName == "Fixture Bank" })
    }

    func testMappedCSVReadsSplitAmountsAndRejectsTwoSidedRow() throws {
        let csv = """
        Statement for Sample Account
        Date;Description;Debit;Credit;Balance
        18/09/2026;Test Market;1,235;;40,005
        19/09/2026;Sample Store;;4,000;44,005
        20/09/2026;Invalid;1,00;6,00;20,00
        """
        // Header occupies the first record for most exports. The reader also
        // detects delimiters when a first line contains only statement metadata.
        let table = try StatementSpreadsheet.readCSV(Data(csv.utf8))
        var mapping = StatementColumnMapping(rows: table.rows, currency: "JOD")
        mapping.dateStyle = .dayFirst
        mapping.decimalComma = true
        let result = StatementSpreadsheetRows.mapped(table, mapping: mapping, account: nil)
        XCTAssertEqual(result.invalidRows, [5])
        XCTAssertEqual(result.rows.map(\.amountMinor), [1235, 4000])
        XCTAssertEqual(result.rows.map(\.transactionType), [.expense, .income])
        XCTAssertEqual(result.rows.map(\.ruleLocalTimestamp), ["2026-09-18", "2026-09-19"])
    }

    func testStatementCalendarProvenanceKeepsCivilTimeOnDSTDays() throws {
        let zone = try XCTUnwrap(TimeZone(identifier: "America/New_York"))
        let csv = """
        Date,Time,Merchant,Category,Type,Amount,Currency
        2026-11-01,01:30:00,Fixture shop,Others,Expense,1.000,JOD
        2026-11-01,,Date-only shop,Others,Expense,1.000,JOD
        """
        let table = try StatementSpreadsheet.readCSV(Data(csv.utf8))
        let result = StatementSpreadsheetRows.exported(table, defaultCurrency: "JOD", timeZone: zone)
        XCTAssertEqual(result.rows.map(\.ruleLocalTimestamp), ["2026-11-01T01:30", "2026-11-01"])

        // Excel's 46089 is 2026-03-08, the spring-forward day in New York.
        let excel = StatementSpreadsheet(rows: [["Date", "Description", "Amount"], ["46089.5", "Fixture shop", "1.000"]], isExcel: true)
        let mapping = StatementColumnMapping(rows: excel.rows, currency: "JOD")
        let mapped = StatementSpreadsheetRows.mapped(excel, mapping: mapping, account: nil, timeZone: zone)
        XCTAssertEqual(mapped.rows.first?.ruleLocalTimestamp, "2026-03-08T12:00")
    }

    func testPasswordPDFRequiresCorrectPassword() throws {
        let bounds = CGRect(x: 0, y: 0, width: 300, height: 300)
        let pdf = UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
            context.beginPage()
            ("Synthetic statement" as NSString).draw(at: CGPoint(x: 20, y: 20), withAttributes: [.font: UIFont.systemFont(ofSize: 14)])
        }
        let document = try XCTUnwrap(PDFDocument(data: pdf))
        let encrypted = try XCTUnwrap(document.dataRepresentation(options: [
            PDFDocumentWriteOption.userPasswordOption: "test-password",
            PDFDocumentWriteOption.ownerPasswordOption: "test-owner"
        ]))
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension("pdf")
        try encrypted.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        if case .passwordRequired = try StatementImportService.read(url, password: nil) {} else {
            XCTFail("The protected PDF opened without a password")
        }
        if case .passwordRequired = try StatementImportService.read(url, password: "test-wrong") {} else {
            XCTFail("The protected PDF opened with the wrong password")
        }
        if case let .text(text) = try StatementImportService.read(url, password: "test-password") {
            XCTAssertTrue(text.contains("Synthetic statement"))
        } else {
            XCTFail("The correct password did not open the statement")
        }
    }
}
