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

    func testBudgetReadDistinguishesAnInvestmentBucketFromTheSameNameCategory() {
        let ordinary = LedgerRelayTools.budgetCategory(
            SharedBudgetCategoryBreakdown(categoryName: "Investments", limitMinor: 7_125, spentMinor: 2_050, matchType: nil),
            currency: "JOD"
        )
        let typed = LedgerRelayTools.budgetCategory(
            SharedBudgetCategoryBreakdown(categoryName: "Investments", limitMinor: 9_005, spentMinor: 3_150, matchType: "INVESTMENT"),
            currency: "JOD"
        )
        XCTAssertEqual(ordinary["name"] as? String, typed["name"] as? String)
        XCTAssertNil(ordinary["match_type"])
        XCTAssertEqual(typed["match_type"] as? String, "INVESTMENT")
        XCTAssertEqual(ordinary["limit"] as? [String: String], ["amount": "7.125", "currency": "JOD"])
        XCTAssertEqual(typed["limit"] as? [String: String], ["amount": "9.005", "currency": "JOD"])
        XCTAssertEqual(typed["spent"] as? [String: String], ["amount": "3.150", "currency": "JOD"])
    }

    func testSubscriptionReadPreservesIncomeDirectionAndExactCurrency() throws {
        let day = DateFormatter()
        day.locale = Locale(identifier: "en_US_POSIX")
        day.timeZone = zone
        day.dateFormat = "yyyy-MM-dd"
        func subscription(direction: String, state: String) -> SharedSubscriptionItem {
            SharedSubscriptionItem(
                id: 1, merchantName: "Test Schedule", amountMinor: 1_025, category: nil, currency: "JOD", state: state,
                nextPaymentEpochMillis: KotlinLong(value: self.day), createdAtEpochMillis: 0, billingCadence: "MONTHLY",
                billingAnchorDay: nil, automaticallyMatch: false, lastPaidAtEpochMillis: nil, updatedAtEpochMillis: 0,
                direction: direction
            )
        }
        let income = try XCTUnwrap(LedgerRelayTools.subscriptionRecord(subscription(direction: "INCOME", state: "ACTIVE"), day: day))
        XCTAssertEqual(income["direction"] as? String, "INCOME")
        XCTAssertEqual(income["amount"] as? [String: String], ["amount": "1.025", "currency": "JOD"])
        XCTAssertEqual(income["next_payment"] as? String, "2026-07-10")
        XCTAssertEqual(LedgerRelayTools.subscriptionRecord(subscription(direction: "EXPENSE", state: "ACTIVE"), day: day)?["direction"] as? String, "EXPENSE")
        XCTAssertNil(LedgerRelayTools.subscriptionRecord(subscription(direction: "INCOME", state: "PAUSED"), day: day))
    }

    func testRuleListUsesAndroidEnvelopeAndNeverSerializesPrivateConditions() throws {
        let visible = rule(id: "legacy", conditions: #"{"type":"merchant_contains","value":"Test Store"}"#)
        let hidden = rule(id: "hidden", conditions: #"[{"field":"SMS_TEXT","operator":"CONTAINS","value":"synthetic private SMS"}]"#)
        let hiddenAction = SharedRuleItem(
            id: "private-action", name: "Test Private Action",
            conditionsJson: visible.conditionsJson,
            actionsJson: #"[{"field":"NARRATION","actionType":"SET","value":"synthetic private note"}]"#,
            isEnabled: true, priority: 10
        )
        let localTagAction = SharedRuleItem(
            id: "local-tag-action", name: "Test Local Tag Action",
            conditionsJson: visible.conditionsJson,
            actionsJson: #"[{"field":"TAGS","actionType":"ADD_TAG","value":"synthetic private tag"}]"#,
            isEnabled: true, priority: 10
        )
        XCTAssertTrue(try XCTUnwrap(RuleEditorAction.read(localTagAction.actionsJson)?.first).isTagAction)
        let narration = rule(id: "hidden-narration", conditions: #"[{"field":"NARRATION","operator":"EQUALS","value":"  synthetic private description  "}]"#)
        let storedNarration = try XCTUnwrap(RuleEditorCondition.read(narration.conditionsJson)?.first)
        XCTAssertEqual(storedNarration.field, .narration)
        XCTAssertTrue(storedNarration.validPrivateText)
        XCTAssertEqual(storedNarration.forLocalSave(locale: Locale(identifier: "ar")).value, "  synthetic private description  ")
        let storedSms = try XCTUnwrap(RuleEditorCondition.read(hidden.conditionsJson)?.first)
        XCTAssertEqual(storedSms.field, .smsText)
        XCTAssertTrue(storedSms.validPrivateText)
        XCTAssertNil(RuleEditorCondition.read(#"[{"field":"SMS_TEXT","operator":"NOT_EQUALS","value":"Fixture"}]"#))
        let envelope = LedgerRelayTools.ruleList([visible, hidden, narration, hiddenAction, localTagAction])
        XCTAssertEqual(envelope["version"] as? Int, 1)
        XCTAssertEqual(envelope["omitted_rules"] as? Int, 4)
        let exported = try XCTUnwrap((envelope["rules"] as? [[String: Any]])?.first)
        XCTAssertEqual(exported["id"] as? String, "legacy")
        XCTAssertEqual(exported["isActive"] as? Bool, true)
        XCTAssertEqual((exported["conditions"] as? [[String: String]])?.first?["field"], "MERCHANT")
        XCTAssertEqual((exported["actions"] as? [[String: String]])?.first?["value"], "Food")
        let wire = String(decoding: try JSONSerialization.data(withJSONObject: envelope), as: UTF8.self)
        XCTAssertFalse(wire.contains("synthetic private"))
        for localOnly in [hidden, narration, localTagAction] {
            XCTAssertThrowsError(try LedgerRelayTools.categoryRulePreview(
                arguments: ["id": localOnly.id], rules: [localOnly], categories: ["Food"]
            ))
        }
    }

    func testRulePreviewValidatesScopeOfRuleAndCountsWithoutExposingRows() throws {
        let stored = rule(id: "stored")
        let proposed = try LedgerRelayTools.categoryRulePreview(
            arguments: [
                "id": "stored", "name": "Test Revised Rule",
                "actions": [["field": "CATEGORY", "actionType": "SET", "value": "travel"]]
            ],
            rules: [stored], categories: ["Food", "Travel"]
        )
        XCTAssertEqual(proposed.rule.id, "stored")
        XCTAssertEqual(RuleEditorAction.read(proposed.rule.actionsJson)?.first?.value, "Travel")
        let rows = [row(1, category: "Others"), row(2, category: ""), row(3, category: "Test Category"),
                    row(4, category: "Others", excluded: true)]
        let count = LedgerRelayTools.categoryRulePreviewResult(proposed, rows: rows)
        XCTAssertEqual(count["past_transactions_would_update"] as? Int, 2)
        XCTAssertEqual(count["apply_to_past"] as? String, "uncategorized")
        XCTAssertNil(count["transactions"])

        let all = try LedgerRelayTools.categoryRulePreview(
            arguments: ["id": "stored", "apply_to_past": "all"], rules: [stored], categories: ["Food"]
        )
        XCTAssertEqual(LedgerRelayTools.categoryRulePreviewResult(all, rows: rows)["past_transactions_would_update"] as? Int, 4)

        let refused: [[String: Any]] = [
            ["id": "unknown"], ["id": "stored", "apply_to_past": "none"], ["id": "stored", "dry_run": true],
            ["id": "stored", "conditions": [["field": "AMOUNT", "operator": "GREATER_THAN", "value": "5"]]],
            ["id": "stored", "conditions": [["field": "SMS_TEXT", "operator": "CONTAINS", "value": "synthetic"]]],
            ["id": "stored", "conditions": [["field": "NARRATION", "operator": "CONTAINS", "value": "synthetic"]]],
            ["id": "stored", "actions": [["field": "TAGS", "actionType": "ADD_TAG", "value": "Fixture"]]]
        ]
        for args in refused {
            XCTAssertThrowsError(try LedgerRelayTools.categoryRulePreview(arguments: args, rules: [stored], categories: ["Food"]))
        }
        let disabled = SharedRuleItem(id: "off", name: "Test Disabled", conditionsJson: stored.conditionsJson,
                                      actionsJson: stored.actionsJson, isEnabled: false, priority: 100)
        XCTAssertThrowsError(try LedgerRelayTools.categoryRulePreview(arguments: ["id": "off"], rules: [disabled], categories: ["Food"]))
    }

    func testLocalAmountRuleRemainsPrivateToThePhone() throws {
        let amountConditions = #"[{"field":"AMOUNT","operator":"LESS_THAN","value":"1.0000000000001"}]"#
        let stored = rule(id: "local-amount", conditions: amountConditions)
        let condition = try XCTUnwrap(RuleEditorCondition.read(stored.conditionsJson)?.first)
        XCTAssertEqual(condition.field, .amount)
        XCTAssertEqual(condition.value, "1.0000000000001")
        XCTAssertEqual(condition.displayValue(hidingAmounts: true), AmountPrivacy.mask)

        var localized = condition
        localized.value = "−٠,٠٠٠١"
        let savedValue = localized.forLocalSave(locale: Locale(identifier: "fr_FR"))
        XCTAssertEqual(savedValue.value, "-٠.٠٠٠١")
        XCTAssertTrue(savedValue.validAmount)

        let visible = rule(id: "visible")
        let envelope = LedgerRelayTools.ruleList([visible, stored])
        XCTAssertEqual(envelope["omitted_rules"] as? Int, 1)
        XCTAssertEqual((envelope["rules"] as? [[String: Any]])?.compactMap { $0["id"] as? String }, ["visible"])
        XCTAssertThrowsError(try LedgerRelayTools.categoryRulePreview(
            arguments: ["id": stored.id], rules: [stored], categories: ["Food"]
        ))
    }

    func testLocalCalendarConditionsAreValidatedAndExcludedFromTheRelay() throws {
        let stored = rule(id: "local-time", conditions: #"[{"field":"TRANSACTION_TIME","operator":"LESS_THAN_OR_EQUAL","value":"٠٩:٣٠"}]"#)
        let condition = try XCTUnwrap(RuleEditorCondition.read(stored.conditionsJson)?.first)
        XCTAssertTrue(condition.validCalendar)
        XCTAssertEqual(condition.forLocalSave(locale: Locale(identifier: "ar")).value, "09:30")
        XCTAssertNil(RuleEditorCondition.read(#"[{"field":"TRANSACTION_TIME","operator":"EQUALS","value":"24:00"}]"#))
        let envelope = LedgerRelayTools.ruleList([rule(id: "visible"), stored])
        XCTAssertEqual(envelope["omitted_rules"] as? Int, 1)
        XCTAssertThrowsError(try LedgerRelayTools.categoryRulePreview(
            arguments: ["id": stored.id], rules: [stored], categories: ["Food"]
        ))
    }

    func testLocalAccountRulesAreValidButExcludedFromTheRelay() throws {
        let conditions = #"[{"field":"ACCOUNT","operator":"NOT_EQUALS","value":"Fixture Bank||1234"}]"#
        let stored = rule(id: "private-account", conditions: conditions)
        let decoded = try XCTUnwrap(RuleEditorCondition.read(conditions)?.first)
        XCTAssertEqual(decoded.field, .account)
        XCTAssertTrue(decoded.validAccount)
        XCTAssertEqual(decoded.displayValue(hidingAmounts: false), "Fixture Bank ••1234")
        XCTAssertNil(RuleEditorCondition.read(#"[{"field":"ACCOUNT","operator":"EQUALS","value":"Fixture Bank||12"}]"#))
        let envelope = LedgerRelayTools.ruleList([rule(id: "visible"), stored])
        XCTAssertEqual(envelope["omitted_rules"] as? Int, 1)
        let shown = try XCTUnwrap(envelope["rules"] as? [[String: Any]])
        XCTAssertEqual(shown.compactMap { $0["id"] as? String }, ["visible"])
        XCTAssertThrowsError(try LedgerRelayTools.categoryRulePreview(
            arguments: ["id": stored.id], rules: [stored], categories: ["Food"]
        ))
    }

    func testSmartRulePresetsOpenFreshDraftsWithAndroidConditionsAndActions() throws {
        let categories = ["Food & Dining", "Investments"]
        let blockOTP = RulePreset.blockOTP.draft(availableCategories: categories)
        XCTAssertEqual(blockOTP.conditions.map(\.field), [.smsText])
        XCTAssertEqual(blockOTP.conditions.map(\.comparison), [.contains])
        XCTAssertEqual(blockOTP.conditions.map(\.value), ["OTP"])
        XCTAssertTrue(try XCTUnwrap(blockOTP.actions.first).isCaptureBlock)

        let blockSmall = RulePreset.blockSmall.draft(availableCategories: categories)
        XCTAssertEqual(blockSmall.conditions.map(\.field), [.amount])
        XCTAssertEqual(blockSmall.conditions.map(\.comparison), [.lessThan])
        XCTAssertEqual(blockSmall.conditions.map(\.value), ["10"])
        XCTAssertTrue(try XCTUnwrap(blockSmall.actions.first).isCaptureBlock)

        let food = RulePreset.smallFood.draft(availableCategories: categories)
        XCTAssertEqual(food.conditions.map(\.field), [.amount, .type])
        XCTAssertEqual(food.conditions.map(\.comparison), [.lessThan, .equals])
        XCTAssertEqual(food.conditions.map(\.value), ["200", "EXPENSE"])
        XCTAssertEqual(food.conditions.last?.logicalOperator, .and)
        XCTAssertEqual(food.actions.first?.field, "CATEGORY")
        XCTAssertEqual(food.actions.first?.value, "Food & Dining")
        XCTAssertTrue(RulePreset.smallFood.draft(availableCategories: ["Other Food"]).actions.isEmpty)

        let credits = RulePreset.markCredits.draft(availableCategories: categories)
        XCTAssertEqual(credits.conditions.map(\.field), [.smsText])
        XCTAssertEqual(credits.conditions.map(\.comparison), [.contains])
        XCTAssertEqual(credits.conditions.map(\.value), ["credited"])
        XCTAssertEqual(credits.actions.first?.field, "TYPE")
        XCTAssertEqual(credits.actions.first?.value, "INCOME")
        XCTAssertNotEqual(credits.conditions.first?.id, RulePreset.markCredits.draft(availableCategories: categories).conditions.first?.id)

        let investment = RulePreset.dailyInvestment.draft(availableCategories: categories)
        XCTAssertEqual(investment.conditions.map(\.field), [.time, .time])
        XCTAssertEqual(investment.conditions.map(\.comparison), [.greaterThanOrEqual, .lessThan])
        XCTAssertEqual(investment.conditions.map(\.value), ["09:00", "09:30"])
        XCTAssertEqual(investment.conditions.last?.logicalOperator, .and)
        XCTAssertEqual(investment.actions.first?.field, "CATEGORY")
        XCTAssertEqual(investment.actions.first?.value, "Investments")
        XCTAssertTrue(RulePreset.dailyInvestment.draft(availableCategories: []).actions.isEmpty)
    }

    private func rule(
        id: String, conditions: String = #"[{"field":"MERCHANT","operator":"CONTAINS","value":"Test"}]"#
    ) -> SharedRuleItem {
        SharedRuleItem(id: id, name: "Test Rule", conditionsJson: conditions,
                       actionsJson: #"[{"field":"CATEGORY","actionType":"SET","value":"Food"}]"#,
                       isEnabled: true, priority: 100)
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
