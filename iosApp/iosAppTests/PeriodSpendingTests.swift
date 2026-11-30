import Shared
import XCTest
@testable import iosApp

/// One spending rule behind Home, Analytics, budgets and the chat. Every merchant and amount
/// here is made up, and the rows sit in January 2001 so they never touch a real month.
final class PeriodSpendingTests: XCTestCase {
    private let facade = PennyWiseSharedFacade.companion.shared
    private let merchantPrefix = "P7 Test "

    private func calendar(_ zone: String) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zone)!
        return calendar
    }

    override func tearDown() {
        for row in facade.getAllTransactions() where row.merchantName.hasPrefix(merchantPrefix) {
            _ = facade.deleteTransaction(transactionId: row.transactionId)
        }
        for budget in facade.getAllBudgets() where budget.name.hasPrefix(merchantPrefix) {
            _ = facade.deleteBudget(id: budget.id)
        }
        super.tearDown()
    }

    func testMonthIsHalfOpenInTheGivenCalendar() {
        let cal = calendar("Asia/Amman")
        let lateOnTheFourteenth = cal.date(from: DateComponents(year: 2026, month: 2, day: 14, hour: 23))!
        let february = SpendingPeriod.month(containing: lateOnTheFourteenth, calendar: cal)
        XCTAssertEqual(february.start, cal.date(from: DateComponents(year: 2026, month: 2, day: 1)))
        XCTAssertEqual(february.end, cal.date(from: DateComponents(year: 2026, month: 3, day: 1)))
        // The end is March's first instant, which belongs to March only.
        XCTAssertFalse(february.contains(epochMillis: february.endEpochMillis))
        XCTAssertEqual(SpendingPeriod.month(containing: february.end, calendar: cal).startEpochMillis, february.endEpochMillis)
    }

    func testMonthsMeetWhenAClockChangeSkipsMidnightOnTheFirst() {
        // October 2023 in Asuncion began at 01:00 (clocks jumped at midnight); November at 00:00.
        let cal = calendar("America/Asuncion")
        let october = SpendingPeriod.month(containing: cal.date(from: DateComponents(year: 2023, month: 10, day: 15))!, calendar: cal)
        let november = SpendingPeriod.month(containing: cal.date(from: DateComponents(year: 2023, month: 11, day: 15))!, calendar: cal)
        XCTAssertEqual(october.endEpochMillis, november.startEpochMillis)
    }

    func testAnalyticsMonthsAreHomesMonth() {
        let home = SpendingPeriod.month()
        XCTAssertEqual(AnalyticsPeriod.thisMonth.period, home)
        XCTAssertEqual(AnalyticsPeriod.lastMonth.period.endEpochMillis, home.startEpochMillis)
    }

    func testExpenseChipIsTheSharedSpend_spendingAddsCardSpend() {
        XCTAssertEqual(AnalyticsTypeFilter.allCases.first, .expense)
        XCTAssertTrue(AnalyticsTypeFilter.expense.includes("EXPENSE"))
        XCTAssertFalse(AnalyticsTypeFilter.expense.includes("CREDIT"))
        XCTAssertTrue(AnalyticsTypeFilter.spending.includes("CREDIT"))
        XCTAssertFalse(AnalyticsTypeFilter.spending.includes("TRANSFER"))
        XCTAssertTrue(AnalyticsTypeFilter.income.includes("INCOME"))
        XCTAssertFalse(AnalyticsTypeFilter.income.includes("TRANSFER"))
    }

    func testHomeAnalyticsBudgetAndChatAgreeOnTheMonth() throws {
        let cal = calendar("UTC")
        let month = SpendingPeriod.month(containing: cal.date(from: DateComponents(year: 2001, month: 1, day: 10))!, calendar: cal)
        func add(_ name: String, _ minor: Int64, _ type: String, at: Date) {
            _ = facade.addTransactionAndLoadHome(
                merchantName: merchantPrefix + name, category: "Others", amountMinor: minor, note: nil,
                currency: "JOD", transactionType: type, occurredAtEpochMillis: at.epochMillis,
                bankName: nil, accountLast4: nil
            )
        }
        let mid = month.start.addingTimeInterval(9 * 86_400)
        add("Cafe", 10_005, "EXPENSE", at: mid) // JOD 10.005
        add("Market", 2_000, "EXPENSE", at: month.start)
        add("Card Shop", 5_000, "CREDIT", at: mid)
        add("Own Account", 7_000, "TRANSFER", at: mid)
        add("Salary", 50_000, "INCOME", at: mid)
        add("Next Month", 1_000, "EXPENSE", at: month.end)

        let totals = facade.getPeriodTotals(period: month)
        XCTAssertEqual(totals.spent, [CurrencyTotal(currency: "JOD", amountMinor: 12_005)])
        XCTAssertEqual(totals.income, [CurrencyTotal(currency: "JOD", amountMinor: 50_000)])

        // Home and Analytics convert the same rows into the display currency.
        let converted = facade.currencyConverter(baseCurrency: "JOD").totalsOf(period: totals)
        XCTAssertEqual(converted.spent.amountMinor, 12_005)
        XCTAssertEqual(converted.net.amountMinor, 37_995)

        let budgetId = facade.createBudget(
            name: merchantPrefix + "Budget", limitMinor: 100_000, periodType: "MONTHLY",
            startEpochMillis: month.startEpochMillis, endEpochMillis: month.endEpochMillis,
            groupType: "LIMIT", currency: "JOD", categoryLimits: []
        )
        XCTAssertEqual(facade.getBudgetDetail(budgetId: budgetId)?.spentMinor, 12_005)

        let answer = try facade.chatMonthSummary(month: month)
        XCTAssertTrue(answer.contains("JOD 12.005 spent"), answer)
        XCTAssertTrue(answer.contains("JOD 50.000 received"), answer)
    }
}
