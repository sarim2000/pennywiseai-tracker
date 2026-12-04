import Shared
import XCTest
@testable import iosApp

final class SpendingInsightsTests: XCTestCase {
    private let now = "2026-04-15T12:00:00Z"

    func testLatestCompletedMonthScalesEarlierDaysAndCountsPersonalCategoryParts() throws {
        let rows = [
            row(1, "2026-01-14T12:00:00Z", "Cafe", 3_100),
            row(2, "2026-02-14T12:00:00Z", "Groceries", 2_800),
            row(3, "2026-03-07T12:00:00Z", "Food", 9_000, splits: [
                SharedTransactionSplit(category: "Cafe", amountMinor: 5_000),
                SharedTransactionSplit(category: "Groceries", amountMinor: 4_000)
            ]),
            row(4, "2026-03-08T12:00:00Z", "Cafe", 1_000, type: "INCOME", refund: true),
            row(5, "2026-03-09T12:00:00Z", "Cafe", 8_000, billShare: 2_000),
            row(6, "2026-03-09T12:00:00Z", "Groceries", 100_000, excluded: true),
            row(7, "2026-04-02T12:00:00Z", "Cafe", 100_000),
            row(8, "2026-03-06T12:00:00Z", "Cafe", 500_000, currency: "USD"),
        ]
        let result = evaluate(rows, parents: ["Cafe": "Food", "Groceries": "Food"], query: .init(currency: "JOD", category: "Food"))
        XCTAssertEqual(result.period.start, date("2026-03-01T00:00:00Z"))
        XCTAssertEqual(result.period.end, date("2026-04-01T00:00:00Z"))
        let insight = try XCTUnwrap(result.insights.first)
        guard case let .categorySpike(category, spent, usual, cycles) = insight.fact else {
            return XCTFail("Expected a category spike")
        }
        XCTAssertEqual(category, "Food")
        XCTAssertEqual(spent, 14_000)
        XCTAssertEqual(usual, 3_100)
        XCTAssertEqual(cycles, 2)
        XCTAssertEqual(insight.current.map(\.minor).reduce(0, +), spent)
        XCTAssertEqual(Set(insight.current.map(\.row.transactionId)), [3, 4, 5])
    }

    func testUnusualPurchaseUsesPriorMedianAndSkipsTrackedBills() throws {
        let prior = (1...5).map { index in
            row(Int64(index), "2026-02-0\(index)T12:00:00Z", "Cafe", 1_000)
        }
        let purchase = row(6, "2026-03-09T12:00:00Z", "Cafe", 4_000, merchant: "Test Lunch")
        let subscription = row(7, "2026-03-09T12:00:00Z", "Cafe", 5_000, merchant: "Test Plan")
        let tracked = SharedSubscriptionItem(
            id: 1, merchantName: "Test Plan", amountMinor: 5_000, category: "Cafe", currency: "JOD", state: "ACTIVE",
            nextPaymentEpochMillis: nil, createdAtEpochMillis: 1, billingCadence: nil, billingAnchorDay: nil,
            automaticallyMatch: false, lastPaidAtEpochMillis: nil, updatedAtEpochMillis: 1, direction: "EXPENSE"
        )
        let result = evaluate(prior + [purchase, subscription], payments: [tracked])
        let unusuallyLarge = result.insights.filter { insight in
            if case .unusualExpense = insight.fact { return true }
            return false
        }
        XCTAssertEqual(unusuallyLarge.count, 1)
        let insight = try XCTUnwrap(unusuallyLarge.first)
        guard case let .unusualExpense(merchant, _, amount, median) = insight.fact else {
            return XCTFail("Expected a large purchase")
        }
        XCTAssertEqual(merchant, "Test Lunch")
        XCTAssertEqual(amount, 4_000)
        XCTAssertEqual(median, 1_000)
        XCTAssertEqual(insight.earlier.count, 5)
    }

    func testSavingsUsesPersonalAmountsAndAppliesOnlyToTheOverallScope() throws {
        let rows = [
            row(1, "2026-03-02T12:00:00Z", "Salary", 100_000, type: "INCOME", repayment: 20_000),
            row(2, "2026-03-04T12:00:00Z", "Food", 70_000, billShare: 10_000),
            row(3, "2026-03-06T12:00:00Z", "Salary", 999_000, type: "INCOME", currency: "USD", excluded: true),
        ]
        let result = evaluate(rows)
        let savings = try XCTUnwrap(result.insights.first)
        guard case let .savingsRate(income, saved, share) = savings.fact else {
            return XCTFail("Expected savings")
        }
        XCTAssertEqual(income, 80_000)
        XCTAssertEqual(saved, 20_000)
        XCTAssertEqual(share, 25)
        XCTAssertTrue(evaluate(rows, query: .init(category: "Food")).insights.isEmpty)
    }

    func testAccountFilterCountsOnlyTheCompletedWeekAndItsOwnHistory() throws {
        let earlierOne = row(1, "2026-03-24T12:00:00Z", "Food", 500, bank: "Test Bank", last4: "0001")
        let earlierTwo = row(2, "2026-03-31T12:00:00Z", "Food", 500, bank: "Test Bank", last4: "0001")
        let recent = row(3, "2026-04-08T12:00:00Z", "Food", 2_000, bank: "Test Bank", last4: "0001")
        let otherAccount = row(4, "2026-04-08T12:00:00Z", "Food", 70_000, bank: "Test Bank", last4: "0002")
        let openWeek = row(5, "2026-04-13T00:00:00Z", "Food", 90_000, bank: "Test Bank", last4: "0001")
        let result = evaluate(
            [earlierOne, earlierTwo, recent, otherAccount, openWeek],
            query: .init(cycle: .week, account: SpendingInsightAccount(recent))
        )
        XCTAssertEqual(result.period.start, date("2026-04-06T00:00:00Z"))
        XCTAssertEqual(result.period.end, date("2026-04-13T00:00:00Z"))
        let insight = try XCTUnwrap(result.insights.first)
        XCTAssertEqual(insight.current.map(\.row.transactionId), [3])
        XCTAssertEqual(Set(insight.earlier.map(\.row.transactionId)), [1, 2])
    }

    func testSpendingNudgesReuseVerifiedPatternsAndSkipSavingsAlone() {
        let rows = [
            row(1, "2026-03-24T12:00:00Z", "Food", 500),
            row(2, "2026-03-31T12:00:00Z", "Food", 500),
            row(3, "2026-04-08T12:00:00Z", "Food", 2_000)
        ]
        XCTAssertTrue(SpendingNudgePlan.hasPattern(evaluate(rows, query: .init(cycle: .week))))
        XCTAssertFalse(SpendingNudgePlan.hasPattern(evaluate([
            row(4, "2026-04-08T12:00:00Z", "Salary", 20_000, type: "INCOME"),
            row(5, "2026-04-08T12:00:00Z", "Food", 10_000)
        ], query: .init(cycle: .week))))
    }

    func testSpendingNudgeKeepsOnePendingTimeAndExpiresAtTheCurrentWeekBoundary() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        calendar.firstWeekday = 2
        let wednesday = date("2026-04-15T12:00:00Z")
        let period = AnalyticsReviewCycle.week.latestCompleted(on: wednesday, calendar: calendar)
        let plan = try XCTUnwrap(SpendingNudgePlan.next(period: period, previous: nil, now: wednesday, calendar: calendar))
        let thursday = date("2026-04-16T09:00:00Z")
        XCTAssertEqual(plan.fireAt, thursday)
        XCTAssertEqual(SpendingNudgePlan.next(period: period, previous: plan, now: thursday.addingTimeInterval(-20), calendar: calendar), plan)
        XCTAssertNil(SpendingNudgePlan.next(period: period, previous: plan, now: thursday, calendar: calendar))
        let lateSunday = date("2026-04-19T12:00:00Z")
        XCTAssertNil(SpendingNudgePlan.next(period: period, previous: nil, now: lateSunday, calendar: calendar))
        let nextMonday = date("2026-04-20T08:00:00Z")
        let nextPeriod = AnalyticsReviewCycle.week.latestCompleted(on: nextMonday, calendar: calendar)
        XCTAssertNil(SpendingNudgePlan.next(period: period, previous: nil, now: nextMonday, calendar: calendar))
        XCTAssertEqual(SpendingNudgePlan.next(period: nextPeriod, previous: plan, now: nextMonday, calendar: calendar)?.fireAt,
                       date("2026-04-20T09:00:00Z"))
    }

    private func evaluate(
        _ rows: [SharedRecentTransactionItem], parents: [String: String] = [:],
        payments: [SharedSubscriptionItem] = [], query: SpendingInsightQuery = .init()
    ) -> SpendingInsightReport {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        calendar.firstWeekday = 2
        return SpendingInsights.evaluate(
            .init(rows: rows, categoryParents: parents, trackedPayments: payments),
            query: query, now: date(now), calendar: calendar
        )
    }

    private func date(_ value: String) -> Date {
        ISO8601DateFormatter().date(from: value)!
    }

    private func row(
        _ id: Int64, _ timestamp: String, _ category: String, _ amount: Int64,
        type: String = "EXPENSE", merchant: String = "Test Merchant", currency: String = "JOD",
        refund: Bool = false, excluded: Bool = false, billShare: Int64 = 0, repayment: Int64 = 0,
        splits: [SharedTransactionSplit] = [], bank: String? = nil, last4: String? = nil
    ) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: id, merchantName: merchant, category: category, amountMinor: amount,
            currency: currency, transactionType: type, occurredAtEpochMillis: date(timestamp).epochMillis,
            note: nil, bankName: bank, accountLast4: last4, isRefund: refund, excludedFromAnalytics: excluded,
            splits: splits, transferPairId: nil, isTransferIn: false, reimbursementStatus: nil,
            billShareMinor: billShare, billRepaymentMinor: repayment
        )
    }
}
