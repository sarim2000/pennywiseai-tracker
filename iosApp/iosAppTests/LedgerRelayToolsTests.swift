import Shared
import XCTest
@testable import iosApp

final class LedgerRelayToolsTests: XCTestCase {
    private let zone = TimeZone(secondsFromGMT: 0)!
    private let day = 1_783_684_800_000 as Int64 // 2026-07-10 12:00 UTC
    private let dates: [String: Any] = ["from": "2026-07-10", "to": "2026-07-10"]

    func testSearchHonorsAllFiltersPagesMaskedAccountsAndOmitsPrivateFields() throws {
        let ledger = SharedRelayLedger(
            transactions: [
                row(1, merchant: "Test Café", bank: "Test Bank", account: "SYNTHETIC1234"),
                row(2, merchant: "Test Café", bank: "Test Bank", account: "SYNTHETIC1234"),
                row(3, merchant: "Test Café", bank: "Test Bank", account: "SYNTHETIC5678"),
                row(4, merchant: "Test Café", bank: "Test Bank", account: "SYNTHETIC1234"),
                row(5, merchant: "Test Café", bank: "Test Bank", account: "SYNTHETIC1234", time: day + 86_400_000),
                row(6, merchant: "Test Café", bank: "Test Bank", account: "SYNTHETIC1234", type: "INCOME")
            ],
            categories: [],
            aliases: [SharedMerchantAliasEntity(merchantKey: "test café", merchantName: "Test Café", alias: "Test Alias", updatedAtEpochMillis: day)],
            tags: [tags("Fixture", [1, 2, 3, 4, 5, 6]), tags("Exclude Fixture", [4])]
        )
        let result = LedgerRelayTools.transactionResult(name: "search_transactions", arguments: dates.merging([
            "query": "Alias", "type": "EXPENSE", "category": "food", "tag": ["FIXTURE"],
            "exclude_tags": ["exclude   fixture"], "account": "Test Bank ••1234", "limit": 1, "offset": 1
        ]) { _, new in new }, snapshot: ledger, zone: zone)
        XCTAssertEqual(result["isError"] as? Bool, false)
        let text = try resultText(result)
        let body = try decode(text)
        XCTAssertEqual(body["total_matches"] as? Int, 2)
        XCTAssertEqual(body["shown"] as? Int, 1)
        XCTAssertEqual(body["accounts"] as? [String], ["Test Bank ••1234"])
        let row = try XCTUnwrap((body["transactions"] as? [[String: Any]])?.first)
        XCTAssertEqual(row["id"] as? String, "2")
        XCTAssertEqual(row["alias"] as? String, "Test Alias")
        XCTAssertEqual(row["amount"] as? [String: String], ["amount": "8.125", "currency": "JOD"])
        XCTAssertEqual((body["filters"] as? [String: [String]])?["tag"], ["FIXTURE"])
        XCTAssertFalse(text.contains("private note"))
        XCTAssertFalse(text.contains("SYNTHETIC1234"))
        XCTAssertNil(row["receipt"])
        XCTAssertNil(row["reference"])
    }

    func testSpendingRespectsChildExclusionsRefundsCardPurchasesAndSeparateCurrencyTotals() throws {
        let ledger = SharedRelayLedger(
            transactions: [
                row(1, minor: 10_225, splits: [
                    SharedTransactionSplit(category: "Test Child", amountMinor: 2_000),
                    SharedTransactionSplit(category: "Food", amountMinor: 8_225)
                ]),
                row(2, minor: 100, currency: "USD", type: "CREDIT"),
                row(3, minor: 225, type: "INCOME", refund: true),
                row(4, minor: 3_000, excluded: true),
                row(5, minor: 100, category: "Test Child"),
                row(6, minor: 111, type: "INCOME"),
                row(7, minor: 50, type: "TRANSFER")
            ],
            categories: [
                SharedCategoryItem(id: 1, name: "Test Parent", colorHex: "#002244", isSystem: false, isIncome: false, displayOrder: 0, parentId: nil),
                SharedCategoryItem(id: 2, name: "Test Child", colorHex: "#002244", isSystem: false, isIncome: false, displayOrder: 1, parentId: KotlinLong(value: 1))
            ],
            aliases: [], tags: []
        )
        let result = LedgerRelayTools.transactionResult(name: "spending_summary", arguments: dates.merging([
            "group_by": "month_category", "exclude_categories": ["test parent"]
        ]) { _, new in new }, snapshot: ledger, zone: zone)
        XCTAssertEqual(result["isError"] as? Bool, false)
        let body = try decode(resultText(result))
        let totals = try XCTUnwrap(body["grand_total"] as? [[String: String]])
        XCTAssertEqual(totals, [["amount": "8.000", "currency": "JOD"], ["amount": "1.00", "currency": "USD"]])
        let groups = try XCTUnwrap(body["groups"] as? [[String: Any]])
        XCTAssertEqual(groups.count, 1)
        XCTAssertEqual(groups.first?["group"] as? String, "2026-07")
        XCTAssertEqual(groups.first?["sub"] as? String, "Food")
        XCTAssertEqual(groups.first?["count"] as? Int, 2)
        XCTAssertEqual((body["filters"] as? [String: [String]])?["exclude_categories"], ["test parent"])
    }

    func testInvalidFiltersAndWriteRequestsNeverReturnLedgerRows() throws {
        let ledger = SharedRelayLedger(transactions: [row(1)], categories: [], aliases: [], tags: [])
        let invalid: [[String: Any]] = [
            ["from": "2026-02-31"], ["sort": "unknown"], ["offset": true], ["limit": 1.5],
            ["category": ["Food"]], ["exclude_tags": ["Test", 1]], ["ignored_filter": "Foo"]
        ]
        for arguments in invalid {
            let result = LedgerRelayTools.transactionResult(
                name: "search_transactions", arguments: dates.merging(arguments) { _, new in new }, snapshot: ledger, zone: zone
            )
            XCTAssertEqual(result["isError"] as? Bool, true)
            XCTAssertNil(try decode(resultText(result))["transactions"])
        }
        let write = LedgerRelayTools.transactionResult(name: "update_transactions", arguments: [:], snapshot: ledger, zone: zone)
        XCTAssertEqual(write["isError"] as? Bool, true)
        XCTAssertNil(try decode(resultText(write))["transactions"])
    }

    private func row(
        _ id: Int64, merchant: String = "Test Shop", bank: String? = nil, account: String? = nil,
        time: Int64? = nil, minor: Int64 = 8_125, currency: String = "JOD", category: String = "Food",
        type: String = "EXPENSE", refund: Bool = false, excluded: Bool = false, splits: [SharedTransactionSplit] = []
    ) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: id, merchantName: merchant, category: category, amountMinor: minor, currency: currency,
            transactionType: type, occurredAtEpochMillis: time ?? day, note: "Synthetic private note",
            bankName: bank, accountLast4: account, isRefund: refund, excludedFromAnalytics: excluded,
            splits: splits, transferPairId: nil, isTransferIn: false, reimbursementStatus: nil,
            billShareMinor: 0, billRepaymentMinor: 0
        )
    }

    private func tags(_ name: String, _ ids: [Int64]) -> SharedRelayTagMatches {
        SharedRelayTagMatches(tagName: name, transactionIds: ids.map { KotlinLong(value: $0) })
    }

    private func resultText(_ result: [String: Any]) throws -> String {
        try XCTUnwrap((result["content"] as? [[String: String]])?.first?["text"])
    }

    private func decode(_ text: String) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
    }
}
