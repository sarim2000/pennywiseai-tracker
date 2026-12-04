import Shared
import SwiftUI
import XCTest
@testable import iosApp

/// One spending rule behind Home, Analytics, budgets and the chat. Every merchant and amount
/// here is made up, and the rows sit in January 2001 so they never touch a real month.
final class PeriodSpendingTests: XCTestCase {
    @MainActor
    func testDonutGroupsOnlyTheRemainingPositiveCategoriesWithoutOverflow() {
        let first = ["Others", "Food", "Fuel", "Transport", "Travel", "Bills", "Health"]
        let remaining = ["Subscriptions", "Books"]
        let amounts = (first + remaining).map {
            CategoryBreakdownItem(name: $0, totalMinor: Int64.max, count: 1, percentage: 10, color: .gray)
        }
        let refund = CategoryBreakdownItem(name: "Refunds", totalMinor: -100, count: 1, percentage: 0, color: .gray)
        let slices = CategoryPieChart.slices(for: amounts + [refund])
        XCTAssertEqual(slices.prefix(7).flatMap(\.names), first)
        XCTAssertEqual(slices.last?.names, remaining)
        XCTAssertEqual(slices.last?.amount, Decimal(Int64.max) * 2)
    }

    @MainActor
    func testTagDonutUsesSignedDisplayCurrencyRowsAndScopedDrillDown() {
        let rows = [
            row("EXPENSE", 1_000, id: 1, billShare: 300),
            row("INCOME", 200, refund: true, id: 2),
            row("EXPENSE", 400, id: 3, currency: "USD"),
            row("EXPENSE", 200, id: 4, currency: "EUR"),
            row("CREDIT", 500, id: 5),
            row("INCOME", 600, id: 6, billRepayment: 100),
            row("EXPENSE", excluded: true, id: 7),
            row("TRANSFER", id: 8)
        ]
        let tags = [Int64(1): ["Trip", "Trip"], 2: ["Trip"], 3: ["Trip"], 4: ["Trip", "Other"], 5: ["Trip"], 6: ["Pay"]]

        func chart(_ filter: AnalyticsTypeFilter) -> AnalyticsTagBreakdown {
            let matching = rows.filter(filter.includes)
            let converted = AnalyticsViewModel.chartRows(matching, filter: filter) { amount, currency in
                switch currency {
                case "JOD": return amount
                case "USD": return amount / 2
                default: return nil
                }
            }
            return AnalyticsTagBreakdown(
                rows: converted,
                tagsByTransaction: tags.filter { id, _ in matching.contains { $0.transactionId == id } },
                currency: "JOD",
                hasUnconvertedRows: converted.count < matching.count
            )
        }

        let expense = chart(.expense)
        XCTAssertTrue(expense.listHasOverlap)
        XCTAssertFalse(expense.chartHasOverlap)
        XCTAssertTrue(expense.hasUnconvertedRows)
        XCTAssertEqual(TagPieChart.slices(for: expense).map(\.displayMinor), [700])
        XCTAssertEqual(expense.transactions(in: [.named("Trip")]).map(\.transactionId), [1, 2, 3])
        XCTAssertEqual(TagPieChart.slices(for: chart(.spending)).map(\.displayMinor), [1_200])
        let income = chart(.income)
        XCTAssertEqual(TagPieChart.slices(for: income).map(\.displayMinor), [500])
        XCTAssertEqual(income.transactions(in: [.named("Pay")]).map(\.transactionId), [6])
    }

    @MainActor
    func testTagDonutFallsBackToSignedRowsWhenTagsOverlapOrRefundsMakeANegativeGroup() {
        let expense = row("EXPENSE", id: 1)
        let refund = row("INCOME", 500, refund: true, id: 2)
        let overlapping = AnalyticsTagBreakdown(
            rows: [(expense, 1_000), (expense, 1_000)],
            tagsByTransaction: [1: ["Work", "Personal", "Work"]],
            currency: "JOD",
            hasUnconvertedRows: false
        )
        XCTAssertTrue(overlapping.chartHasOverlap)
        XCTAssertEqual(overlapping.groups.map(\.amount), [1_000, 1_000])
        XCTAssertEqual(overlapping.transactions(in: [.named("Work"), .named("Personal")]).map(\.transactionId), [1])
        XCTAssertTrue(TagPieChart.slices(for: overlapping).isEmpty)

        let negative = AnalyticsTagBreakdown(
            rows: [(expense, 1_000), (refund, -500)],
            tagsByTransaction: [1: ["Work"], 2: ["Personal"]],
            currency: "JOD",
            hasUnconvertedRows: false
        )
        XCTAssertFalse(negative.chartHasOverlap)
        XCTAssertTrue(negative.hasNegativeGroup)
        XCTAssertEqual(negative.groups.map(\.amount), [1_000, -500])
        XCTAssertTrue(TagPieChart.slices(for: negative).isEmpty)
    }

    @MainActor
    func testTagDonutKeepsTheUntaggedBucketDistinctAndGroupsOverflowByIdentity() throws {
        let buckets = (1...7).map { AnalyticsTagBucket.named("Tag \($0)") }
        let literalUntagged = String(localized: "Untagged")
        let rows = (1...9).map { row("EXPENSE", Int64.max, id: Int64($0)) }
        let tags = Dictionary(uniqueKeysWithValues: (buckets.map(\.title) + [literalUntagged]).enumerated().map {
            (Int64($0.offset + 1), [$0.element])
        })
        let breakdown = AnalyticsTagBreakdown(
            rows: rows.map { ($0, Int64.max) },
            tagsByTransaction: tags,
            currency: "JOD",
            hasUnconvertedRows: false
        )
        let slices = TagPieChart.slices(for: breakdown)
        let other = try XCTUnwrap(slices.last)
        XCTAssertEqual(slices.count, 8)
        XCTAssertEqual(other.names.count, 2)
        XCTAssertEqual(other.amount, Decimal(Int64.max) * 2)
        XCTAssertNil(other.displayMinor)
        XCTAssertEqual(breakdown.transactions(in: Set(other.names)).count, 2)
        XCTAssertEqual(breakdown.transactions(in: [.named(literalUntagged)]).map(\.transactionId), [8])
        XCTAssertEqual(breakdown.transactions(in: [.untagged]).map(\.transactionId), [9])
    }

    func testMonthEndOutlookSubtractsBillsThenAppliesTightestSameCurrencyCap() {
        let outlook = CashOutlook.estimate(
            balances: [CurrencyTotal(currency: "JOD", amountMinor: 20_000), CurrencyTotal(currency: "USD", amountMinor: 5_000)],
            commitments: [CurrencyTotal(currency: "JOD", amountMinor: 7_000), CurrencyTotal(currency: "USD", amountMinor: 8_001)],
            caps: [CurrencyTotal(currency: "JOD", amountMinor: 14_000), CurrencyTotal(currency: "JOD", amountMinor: 10_000)],
            spending: [CurrencyTotal(currency: "JOD", amountMinor: 2_505)],
            monthDays: 30, elapsedDays: 10
        )
        XCTAssertEqual(outlook.rows.map(\.currency), ["JOD", "USD"])
        XCTAssertEqual(outlook.rows.map(\.available), [10_000, -3_001])
        XCTAssertEqual(outlook.rows.first?.projected, 7_515)
        XCTAssertNil(outlook.rows.last?.budgetCap)
        XCTAssertNil(outlook.rows.last?.projected)
    }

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

    func testADayRunsToTheNextDaysStartEvenWhenAClockChangeLengthensIt() {
        // 29 October 2023 in Berlin had 25 hours: clocks went back at 03:00.
        let cal = calendar("Europe/Berlin")
        let noon = cal.date(from: DateComponents(year: 2023, month: 10, day: 29, hour: 12))!
        let day = SpendingPeriod.day(containing: noon, calendar: cal)
        XCTAssertEqual(day.start, cal.date(from: DateComponents(year: 2023, month: 10, day: 29)))
        XCTAssertEqual(day.end, cal.date(from: DateComponents(year: 2023, month: 10, day: 30)))
        XCTAssertEqual(day.end.timeIntervalSince(day.start), 25 * 3_600)
        // Half an hour before midnight is past start + 86,399 s, and still that day.
        XCTAssertTrue(day.contains(epochMillis: day.end.addingTimeInterval(-1_800).epochMillis))
        XCTAssertFalse(day.contains(epochMillis: day.endEpochMillis))
    }

    func testDaysFromThroughCoverEveryDayInBetween() {
        let cal = calendar("Asia/Amman")
        let first = cal.date(from: DateComponents(year: 2026, month: 3, day: 10, hour: 18))!
        let last = cal.date(from: DateComponents(year: 2026, month: 3, day: 12, hour: 7))!
        let days = SpendingPeriod.days(from: first, through: last, calendar: cal)
        XCTAssertEqual(days.start, cal.date(from: DateComponents(year: 2026, month: 3, day: 10)))
        XCTAssertEqual(days.end, cal.date(from: DateComponents(year: 2026, month: 3, day: 13)))
    }

    func testAnalyticsMonthsAreHomesMonth() {
        let home = SpendingPeriod.month()
        XCTAssertEqual(AnalyticsPeriod.thisMonth.period, home)
        XCTAssertEqual(AnalyticsPeriod.lastMonth.period.endEpochMillis, home.startEpochMillis)
    }

    func testLatestReviewCoversACompletedCalendarPeriod() throws {
        let cal = calendar("Asia/Amman")
        let today = try XCTUnwrap(cal.date(from: DateComponents(year: 2026, month: 3, day: 12)))
        for cycle in AnalyticsReviewCycle.allCases {
            let completed = cycle.latestCompleted(on: today, calendar: cal)
            let current = cycle.interval(containing: today, calendar: cal)
            XCTAssertEqual(completed.end, current.start)
            XCTAssertGreaterThan(completed.duration, 0)
        }
    }

    func testTrackingThresholdsAndAnInterruptedStreak() throws {
        let cal = calendar("UTC")
        func day(_ month: Int) throws -> Date {
            try XCTUnwrap(cal.date(from: DateComponents(year: 2026, month: month, day: 1)))
        }
        let recurring = try [day(1), day(2), day(3)]
        let achievements = TrackingAchievement.calculate(
            recorded: recurring + Array(repeating: try day(1), count: 97),
            goalDates: try [day(1), day(2), day(3)],
            today: try day(6),
            calendar: cal
        )
        XCTAssertEqual(achievements.map(\.tier), [1, 1, 2])
        XCTAssertEqual(achievements.map(\.progress), [100, 0, 3])
        XCTAssertEqual(achievements.map(\.nextThreshold), [500, 6, 5])
    }

    func testReviewShowsCurrenciesThatOnlyHadSpendingInThePriorPeriod() {
        let usd = SharedRecentTransactionItem(
            transactionId: 2, merchantName: "Review fixture", category: "Others", amountMinor: 2_000,
            currency: "USD", transactionType: "EXPENSE", occurredAtEpochMillis: 0,
            note: nil, bankName: nil, accountLast4: nil, isRefund: false, excludedFromAnalytics: false,
            splits: [], transferPairId: nil, isTransferIn: false, reimbursementStatus: nil, billShareMinor: 0, billRepaymentMinor: 0
        )
        let current = PeriodSpending.shared.totals(rows: [row("EXPENSE", 800)])
        let previous = PeriodSpending.shared.totals(rows: [row("EXPENSE", 1_000), usd])
        let review = AnalyticsReviewCurrency.compare(current: current, previous: previous)
        XCTAssertEqual(review.map(\.currency), ["JOD", "USD"])
        XCTAssertEqual(review.compactMap(\.spendChangeMinor), [-200, -2_000])
        XCTAssertEqual(review.map { $0.transactions.count }, [1, 0])
    }

    func testTagBreakdownsKeepOriginalCurrencyAndRefundsSeparate() {
        func entry(_ id: Int64, _ amount: Int64, _ currency: String, refund: Bool = false) -> SharedRecentTransactionItem {
            SharedRecentTransactionItem(
                transactionId: id, merchantName: merchantPrefix + "Group", category: "Others", amountMinor: amount,
                currency: currency, transactionType: refund ? "INCOME" : "EXPENSE", occurredAtEpochMillis: 0,
                note: nil, bankName: nil, accountLast4: nil, isRefund: refund, excludedFromAnalytics: false,
                splits: [], transferPairId: nil, isTransferIn: false, reimbursementStatus: nil, billShareMinor: 0, billRepaymentMinor: 0
            )
        }
        let groups = AnalyticsGrouping.tag.breakdown(
            rows: [entry(1, 1_125, "JOD"), entry(2, 300, "USD"), entry(3, 120, "JOD", refund: true)],
            filter: .expense,
            tagsByTransaction: [1: ["Home", "Pet"], 2: ["Home"], 3: ["Home"]]
        )
        let home = groups.first { $0.title == "Home" }
        XCTAssertEqual(home?.totals.map(\.currency), ["JOD", "USD"])
        XCTAssertEqual(home?.totals.map(\.amountMinor), [1_005, 300])
        XCTAssertEqual(groups.first { $0.title == "Pet" }?.transactions.map(\.transactionId), [1])
    }

    func testBudgetPaceUsesItsWindowAndCalendarDays() throws {
        let cal = calendar("America/Asuncion")
        let today = try XCTUnwrap(cal.date(from: DateComponents(year: 2023, month: 10, day: 1, hour: 18)))
        let period = SpendingPeriod.month(containing: today, calendar: cal)
        let budget = BudgetItem(
            id: 1, name: "Pace fixture", limitMinor: 31_000, spentMinor: 3_000,
            periodType: "monthly", groupType: "LIMIT", currency: "JOD", isActive: true,
            categoryBreakdowns: [], startEpochMillis: period.startEpochMillis, endEpochMillis: period.endEpochMillis
        )
        let pace = try XCTUnwrap(BudgetSpendPace(budget: budget, spentToDate: 1_000, today: today, calendar: cal))
        // October 1 starts after midnight due to the clock change, but still counts as a day.
        XCTAssertEqual(pace.remainingDays, 31)
        XCTAssertEqual(pace.allowanceMinor, 967)
        XCTAssertEqual(pace.projectedMinor, 31_000)
        XCTAssertNil(BudgetSpendPace(budget: budget, spentToDate: 1_000, today: period.end, calendar: cal))
    }

    private func row(
        _ type: String, _ minor: Int64 = 1_000, refund: Bool = false, excluded: Bool = false,
        splits: [SharedTransactionSplit] = [], id: Int64 = 0, currency: String = "JOD",
        billShare: Int64 = 0, billRepayment: Int64 = 0
    ) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: id, merchantName: merchantPrefix + "Row", category: "Others", amountMinor: minor,
            currency: currency, transactionType: type, occurredAtEpochMillis: 0, note: nil, bankName: nil,
            accountLast4: nil, isRefund: refund, excludedFromAnalytics: excluded, splits: splits,
            transferPairId: nil, isTransferIn: false, reimbursementStatus: nil,
            billShareMinor: billShare, billRepaymentMinor: billRepayment
        )
    }

    func testASplitRowCountsEachPartInItsOwnCategoryUnderTheChip() {
        let split = row("EXPENSE", 10_005, splits: [
            SharedTransactionSplit(category: "Groceries", amountMinor: 3_001),
            SharedTransactionSplit(category: "Household", amountMinor: 7_004),
        ])
        let parts = PeriodSpending.shared.categoryRows(rows: [split])
        XCTAssertEqual(parts.map(\.category), ["Groceries", "Household"])
        XCTAssertEqual(parts.compactMap { AnalyticsTypeFilter.expense.signedMinor($0) }, [3_001, 7_004])
        // The row itself is counted once wherever totals are taken.
        XCTAssertEqual(AnalyticsTypeFilter.expense.signedMinor(split), 10_005)
    }

    func testCategoryGroupingRollsBothSplitChildrenIntoOneParent() throws {
        let split = row("EXPENSE", 10_005, splits: [
            SharedTransactionSplit(category: "Test Groceries", amountMinor: 3_001),
            SharedTransactionSplit(category: "Test Cafe", amountMinor: 7_004)
        ])
        let groups = AnalyticsGrouping.category.breakdown(
            rows: [split],
            filter: .expense,
            categoryParents: ["Test Groceries": "Test Food", "Test Cafe": "Test Food"]
        )
        XCTAssertEqual(groups.count, 1)
        let parent = try XCTUnwrap(groups.first)
        XCTAssertEqual(parent.title, "Test Food")
        XCTAssertEqual(parent.totals, [CurrencyTotal(currency: "JOD", amountMinor: 10_005)])
        XCTAssertEqual(Set(parent.transactions.map(\.category)), ["Test Groceries", "Test Cafe"])
    }

    func testASplitRowsConvertedAmountIsSharedOutSoTheSlicesAddUpToIt() {
        let parts = [
            SharedTransactionSplit(category: "Groceries", amountMinor: 3),
            SharedTransactionSplit(category: "Household", amountMinor: 3),
        ]
        // 0.006 JOD converts to 1 minor unit: converting each 0.003 part would give 0 + 0.
        let shares = AnalyticsViewModel.categoryShares(of: row("EXPENSE", 6, splits: parts), convertedMinor: 1)
        XCTAssertEqual(shares.map(\.0), ["Groceries", "Household"])
        XCTAssertEqual(shares.map(\.1).reduce(0, +), 1)

        // Unconverted, each part keeps its exact amount; a refund gives each part back.
        let exact = [
            SharedTransactionSplit(category: "Groceries", amountMinor: 3_001),
            SharedTransactionSplit(category: "Household", amountMinor: 7_004),
        ]
        XCTAssertEqual(AnalyticsViewModel.categoryShares(of: row("EXPENSE", 10_005, splits: exact), convertedMinor: 10_005).map(\.1), [3_001, 7_004])
        XCTAssertEqual(AnalyticsViewModel.categoryShares(of: row("INCOME", 10_005, refund: true, splits: exact), convertedMinor: -10_005).map(\.1), [-3_001, -7_004])

        // An unsplit row is one slice in its own category.
        XCTAssertEqual(AnalyticsViewModel.categoryShares(of: row("EXPENSE", 500), convertedMinor: 400).map(\.1), [400])
    }

    func testExpenseChipIsTheSharedSpend_spendingAddsCardSpend() {
        XCTAssertEqual(AnalyticsTypeFilter.allCases.first, .expense)
        XCTAssertTrue(AnalyticsTypeFilter.expense.includes(row("EXPENSE")))
        XCTAssertFalse(AnalyticsTypeFilter.expense.includes(row("CREDIT")))
        XCTAssertTrue(AnalyticsTypeFilter.spending.includes(row("CREDIT")))
        XCTAssertFalse(AnalyticsTypeFilter.spending.includes(row("TRANSFER")))
        XCTAssertTrue(AnalyticsTypeFilter.income.includes(row("INCOME")))
        XCTAssertFalse(AnalyticsTypeFilter.income.includes(row("TRANSFER")))
    }

    func testARefundIsNegativeSpendUnderBothSpendChipsAndNotIncome() {
        let refund = row("INCOME", 2_000, refund: true)
        XCTAssertEqual(AnalyticsTypeFilter.expense.signedMinor(refund), -2_000)
        XCTAssertEqual(AnalyticsTypeFilter.spending.signedMinor(refund), -2_000)
        XCTAssertNil(AnalyticsTypeFilter.income.signedMinor(refund))
        for chip in AnalyticsTypeFilter.allCases {
            XCTAssertFalse(chip.includes(row("EXPENSE", excluded: true)), "\(chip)")
            XCTAssertFalse(chip.includes(row("INCOME", excluded: true)), "\(chip)")
        }
    }

    func testARefundedJodExpenseReadsTheSameEverywhere() throws {
        let cal = calendar("UTC")
        let month = SpendingPeriod.month(containing: cal.date(from: DateComponents(year: 2001, month: 2, day: 10))!, calendar: cal)
        let mid = month.start.addingTimeInterval(9 * 86_400)
        func add(_ name: String, _ minor: Int64, _ type: String, category: String) -> Int64? {
            _ = facade.addTransactionAndLoadHome(
                merchantName: merchantPrefix + name, category: category, amountMinor: minor, note: nil,
                currency: "JOD", transactionType: type, occurredAtEpochMillis: mid.epochMillis,
                bankName: nil, accountLast4: nil
            )
            return facade.getAllTransactions().first { $0.merchantName == merchantPrefix + name }?.transactionId
        }
        _ = add("Shoes", 50_005, "EXPENSE", category: "Shopping") // JOD 50.005
        _ = add("Salary", 100_000, "INCOME", category: "Salary")
        let refundId = try XCTUnwrap(add("Shoes Refund", 20_000, "INCOME", category: "Shopping"))
        let excludedId = try XCTUnwrap(add("Reimbursed Taxi", 9_000, "EXPENSE", category: "Shopping"))

        XCTAssertTrue(facade.setTransactionCounting(transactionId: refundId, isRefund: true, excludedFromAnalytics: false))
        XCTAssertTrue(facade.setTransactionCounting(transactionId: excludedId, isRefund: false, excludedFromAnalytics: true))
        // An expense can't be a refund.
        XCTAssertTrue(facade.setTransactionCounting(transactionId: excludedId, isRefund: true, excludedFromAnalytics: true))
        XCTAssertEqual(facade.getTransactionById(transactionId: excludedId)?.isRefund, false)

        // Home and Analytics: the refund is off spending once and out of income; net isn't doubled.
        let totals = facade.getPeriodTotals(period: month)
        XCTAssertEqual(totals.spent, [CurrencyTotal(currency: "JOD", amountMinor: 30_005)])
        XCTAssertEqual(totals.income, [CurrencyTotal(currency: "JOD", amountMinor: 100_000)])
        XCTAssertEqual(totals.net, [CurrencyTotal(currency: "JOD", amountMinor: 69_995)])
        let converted = facade.currencyConverter(baseCurrency: "JOD").totalsOf(period: totals)
        XCTAssertEqual(converted.spent.amountMinor, 30_005)
        XCTAssertEqual(converted.net.amountMinor, 69_995)

        // The Shopping category's figure under the Expense chip.
        let shopping = totals.rows
            .filter { $0.category == "Shopping" }
            .compactMap { AnalyticsTypeFilter.expense.signedMinor($0) }
            .reduce(0, +)
        XCTAssertEqual(shopping, 30_005)

        // The Transactions list totals all of the month's rows, the excluded one included.
        let listed = facade.getAllTransactions().filter { month.contains(epochMillis: $0.occurredAtEpochMillis) }
        XCTAssertEqual(listed.count, 4)
        XCTAssertEqual(PeriodSpending.shared.totals(rows: listed).spent, totals.spent)

        // A Shopping budget gets the refund back.
        let budgetId = facade.createBudget(
            name: merchantPrefix + "Budget", limitMinor: 100_000, periodType: "MONTHLY",
            startEpochMillis: month.startEpochMillis, endEpochMillis: month.endEpochMillis,
            groupType: "LIMIT", currency: "JOD", categoryLimits: [SharedBudgetCategoryBreakdown(categoryName: "Shopping", limitMinor: 60_000, spentMinor: 0, matchType: nil)],
            repeatAnchor: nil, rolloverEnabled: false, weekendRegion: ""
        )
        XCTAssertEqual(facade.getBudgetDetail(budgetId: budgetId)?.spentMinor, 30_005)

        let answer = try facade.chatMonthSummary(month: month)
        XCTAssertTrue(answer.contains("JOD 30.005 spent"), answer)
        XCTAssertTrue(answer.contains("JOD 100.000 received"), answer)

        // Turning the refund off makes it income again.
        XCTAssertTrue(facade.setTransactionCounting(transactionId: refundId, isRefund: false, excludedFromAnalytics: false))
        XCTAssertEqual(facade.getPeriodTotals(period: month).income, [CurrencyTotal(currency: "JOD", amountMinor: 120_000)])
    }

    func testABudgetsTotalIsItsCategoryLinesAddedUp() throws {
        let cal = calendar("UTC")
        let month = SpendingPeriod.month(containing: cal.date(from: DateComponents(year: 2001, month: 3, day: 10))!, calendar: cal)
        let mid = month.start.addingTimeInterval(9 * 86_400)
        func add(_ name: String, _ minor: Int64, _ type: String, category: String) {
            _ = facade.addTransactionAndLoadHome(
                merchantName: merchantPrefix + name, category: category, amountMinor: minor, note: nil,
                currency: "JOD", transactionType: type, occurredAtEpochMillis: mid.epochMillis,
                bankName: nil, accountLast4: nil
            )
        }
        add("Groceries", 100_000, "EXPENSE", category: "Food & Dining")
        add("Flight", 30_000, "EXPENSE", category: "Travel")
        add("Flight Refund", 80_000, "INCOME", category: "Travel")
        let refund = try XCTUnwrap(facade.getAllTransactions().first { $0.merchantName == merchantPrefix + "Flight Refund" })
        XCTAssertTrue(facade.setTransactionCounting(transactionId: refund.transactionId, isRefund: true, excludedFromAnalytics: false))

        let budgetId = facade.createBudget(
            name: merchantPrefix + "Budget", limitMinor: 200_000, periodType: "MONTHLY",
            startEpochMillis: month.startEpochMillis, endEpochMillis: month.endEpochMillis,
            groupType: "LIMIT", currency: "JOD",
            categoryLimits: ["Food & Dining", "Travel"].map {
                SharedBudgetCategoryBreakdown(categoryName: $0, limitMinor: 100_000, spentMinor: 0, matchType: nil)
            },
            repeatAnchor: nil, rolloverEnabled: false, weekendRegion: ""
        )
        let budget = try XCTUnwrap(facade.getBudgetDetail(budgetId: budgetId))
        // Travel's refund beats its spend, so Travel used 0; it doesn't reach into Food.
        XCTAssertEqual(budget.categoryBreakdowns.sorted { $0.categoryName < $1.categoryName }.map(\.spentMinor), [100_000, 0])
        XCTAssertEqual(budget.spentMinor, 100_000)

        // A budget over every category counts each category on its own the same way.
        let everyCategoryId = facade.createBudget(
            name: merchantPrefix + "Every Category", limitMinor: 200_000, periodType: "MONTHLY",
            startEpochMillis: month.startEpochMillis, endEpochMillis: month.endEpochMillis,
            groupType: "LIMIT", currency: "JOD", categoryLimits: [],
            repeatAnchor: nil, rolloverEnabled: false, weekendRegion: ""
        )
        XCTAssertEqual(facade.getBudgetDetail(budgetId: everyCategoryId)?.spentMinor, 100_000)
    }

    func testInvestmentBucketIdentitySurvivesAnImportedLabelAndANameCollision() {
        let literal = BudgetBucket(categoryName: "Investments")
        let imported = BudgetBucket(categoryName: "استثمارات", matchType: "INVESTMENT")
        XCTAssertNotEqual(literal.id, BudgetBucket.investments.id)
        XCTAssertEqual(imported.id, BudgetBucket.investments.id)
        XCTAssertEqual(imported.sharedLimit(12_345).categoryName, "استثمارات")
        XCTAssertEqual(imported.sharedLimit(12_345).matchType, "INVESTMENT")
        XCTAssertNil(literal.sharedLimit(10_005).matchType)
    }

    func testInvestmentBucketAndSameNamedCategoryUseDistinctSharedTotalsInDetailPaceAndHistory() throws {
        let calendar = calendar(TimeZone.current.identifier)
        let current = SpendingPeriod.month(containing: Date(), calendar: calendar)
        let dayBefore = current.start.addingTimeInterval(-1)
        let previous = SpendingPeriod.month(containing: dayBefore, calendar: calendar)
        let firstDay = current.start.addingTimeInterval(3_600)
        let laterDay = try XCTUnwrap(calendar.date(byAdding: .day, value: 1, to: firstDay))
        let previousDay = previous.start.addingTimeInterval(3_600)

        func add(_ name: String, _ minor: Int64, type: String, category: String, at date: Date, currency: String = "KWD") {
            _ = facade.addTransactionAndLoadHome(
                merchantName: merchantPrefix + name, category: category, amountMinor: minor, note: nil,
                currency: currency, transactionType: type, occurredAtEpochMillis: date.epochMillis,
                bankName: nil, accountLast4: nil
            )
        }
        add("Virtual Investment", 12_345, type: "INVESTMENT", category: "Other", at: firstDay)
        add("Investment With Same Category", 1_001, type: "INVESTMENT", category: "Investments", at: firstDay)
        add("Literal Investment Expense", 5_005, type: "EXPENSE", category: "Investments", at: firstDay)
        add("Expense Outside Scope", 99_000, type: "EXPENSE", category: "Other", at: firstDay)
        add("Investment Currency Outside Scope", 25_500, type: "INVESTMENT", category: "Other", at: firstDay, currency: "USD")
        add("Subsequent Investment", 2_000, type: "INVESTMENT", category: "Other", at: laterDay)
        add("Completed Period Investment", 4_005, type: "INVESTMENT", category: "Other", at: previousDay)
        add("Completed Period Literal", 3_001, type: "EXPENSE", category: "Investments", at: previousDay)

        let budgetId = facade.createBudget(
            name: merchantPrefix + "Investment Scope", limitMinor: 100_000, periodType: "monthly",
            startEpochMillis: current.startEpochMillis, endEpochMillis: current.endEpochMillis,
            groupType: "LIMIT", currency: "KWD",
            categoryLimits: [BudgetBucket(categoryName: "Investments").sharedLimit(35_000),
                             BudgetBucket.investments.sharedLimit(65_000)],
            repeatAnchor: KotlinInt(value: 1), rolloverEnabled: false, weekendRegion: ""
        )
        XCTAssertGreaterThan(budgetId, 0)
        let budget = try XCTUnwrap(facade.getBudgetDetail(budgetId: budgetId))
        XCTAssertEqual(budget.categoryBreakdowns.count, 2)
        XCTAssertEqual(budget.categoryBreakdowns.first { $0.matchType == nil }?.spentMinor, 5_005)
        XCTAssertEqual(budget.categoryBreakdowns.first { $0.matchType == "INVESTMENT" }?.spentMinor, 15_346)
        XCTAssertEqual(budget.spentMinor, 20_351)
        let day = SpendingPeriod.day(containing: firstDay, calendar: calendar)
        XCTAssertEqual(facade.getBudgetSpending(budgetId: budgetId, period: day)?.int64Value, 18_351)
        let completed = try XCTUnwrap(facade.getBudgetHistory(budgetId: budgetId).first {
            $0.startEpochMillis == previous.startEpochMillis
        })
        XCTAssertEqual(completed.spentMinor, 7_006)
        XCTAssertEqual(completed.categoryBreakdowns.first { $0.matchType == "INVESTMENT" }?.spentMinor, 4_005)
    }

    func testTheListFiltersARefundUnderExpenseNotIncome() {
        let refund = row("INCOME", 2_000, refund: true)
        XCTAssertTrue(TransactionTypeFilter.expense.matches(refund))
        XCTAssertFalse(TransactionTypeFilter.income.matches(refund))
        XCTAssertTrue(TransactionTypeFilter.all.matches(refund))
        XCTAssertTrue(TransactionTypeFilter.income.matches(row("INCOME")))
        XCTAssertFalse(TransactionTypeFilter.expense.matches(row("INCOME")))
        // The Expense filter's totals then match Home: the refund comes off the expense.
        let listed = [row("EXPENSE", 5_000), refund, row("INCOME", 9_000)].filter { TransactionTypeFilter.expense.matches($0) }
        XCTAssertEqual(PeriodSpending.shared.totals(rows: listed).spent, [CurrencyTotal(currency: "JOD", amountMinor: 3_000)])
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
            groupType: "LIMIT", currency: "JOD", categoryLimits: [],
            repeatAnchor: nil, rolloverEnabled: false, weekendRegion: ""
        )
        XCTAssertEqual(facade.getBudgetDetail(budgetId: budgetId)?.spentMinor, 12_005)

        let answer = try facade.chatMonthSummary(month: month)
        XCTAssertTrue(answer.contains("JOD 12.005 spent"), answer)
        XCTAssertTrue(answer.contains("JOD 50.000 received"), answer)
    }
}
