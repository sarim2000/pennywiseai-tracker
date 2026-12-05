import CoreFoundation
import Foundation

struct AIRelayCategoryProposal: Equatable, Sendable {
    let name: String
    let isIncome: Bool

    init?(arguments: [String: Any]) {
        guard Set(arguments.keys).isSubset(of: ["name", "is_income"]),
              let raw = arguments["name"] as? String, raw.utf8.count <= 120,
              raw.unicodeScalars.allSatisfy(AIRelayReviewText.allowed) else { return nil }
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping
        guard (1...120).contains(name.utf8.count) else { return nil }
        let isIncome: Bool
        if let rawKind = arguments["is_income"] {
            guard let kind = rawKind as? NSNumber, CFGetTypeID(kind) == CFBooleanGetTypeID() else { return nil }
            isIncome = kind.boolValue
        } else {
            isIncome = false
        }
        self.name = name
        self.isIncome = isIncome
    }

}

enum AIRelayReviewText {
    static func allowed(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .control, .format, .lineSeparator, .paragraphSeparator: false
        default: true
        }
    }
}

struct AIRelayMerchantAliasChange: Equatable, Sendable {
    let merchant: String
    let alias: String

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.merchant.utf8.elementsEqual(rhs.merchant.utf8) && lhs.alias.utf8.elementsEqual(rhs.alias.utf8)
    }
}

struct AIRelayMerchantAliasReviewItem: Equatable {
    let merchant: String
    let previousAlias: String?
    let alias: String?

    func matches(_ requested: AIRelayMerchantAliasChange) -> Bool {
        merchant.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().utf8.elementsEqual(requested.merchant.lowercased().utf8) &&
            (alias ?? "").utf8.elementsEqual(requested.alias.utf8) &&
            merchant.unicodeScalars.allSatisfy(AIRelayReviewText.allowed) &&
            (previousAlias ?? "").unicodeScalars.allSatisfy(AIRelayReviewText.allowed)
    }
}

enum AIRelayReviewedVersion: Int {
    case categories = 2
    case categoriesAndAliases = 3
    case includingTransactions = 4
    case includingPlanning = 5
    case includingRules = 6
    case includingInvestmentBudgets = 7

    var supportsRules: Bool { rawValue >= Self.includingRules.rawValue }
    var supportsInvestmentBuckets: Bool { self == .includingInvestmentBudgets }

    var messageSizeLimit: Int { rawValue >= Self.includingTransactions.rawValue ? 256 * 1024 : 64 * 1024 }
}

struct AIRelayTransactionChange: Equatable, Sendable {
    let id: Int64
    let category: String?
    let tags: [String]?
    let excludedFromAnalytics: Bool?

    init?(wire: [String: Any]) {
        guard Set(wire.keys).isSubset(of: ["id", "category", "tags", "excluded_from_analytics"]),
              let rawID = wire["id"] as? String, let id = Int64(rawID), id > 0, String(id) == rawID else { return nil }
        self.id = id
        if let raw = wire["category"] {
            guard let text = raw as? String, let label = Self.label(text, limit: 100, allowJoiners: false) else { return nil }
            category = label
        } else { category = nil }
        if let raw = wire["tags"] {
            guard let list = raw as? [String], list.count <= 10 else { return nil }
            let labels = list.compactMap { Self.label($0, limit: 40, allowJoiners: true) }
            guard labels.count == list.count else { return nil }
            tags = labels
        } else { tags = nil }
        if let raw = wire["excluded_from_analytics"] {
            guard let flag = raw as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() else { return nil }
            excludedFromAnalytics = flag.boolValue
        } else { excludedFromAnalytics = nil }
        guard category != nil || tags != nil || excludedFromAnalytics != nil else { return nil }
    }

    static func allowsLabelScalar(_ scalar: Unicode.Scalar) -> Bool {
        AIRelayReviewText.allowed(scalar) || scalar.value == 0x200C || scalar.value == 0x200D
    }

    private static func label(_ raw: String, limit: Int, allowJoiners: Bool) -> String? {
        guard raw.utf16.count <= limit, raw.unicodeScalars.allSatisfy({
            allowJoiners ? allowsLabelScalar($0) : AIRelayReviewText.allowed($0)
        }) else { return nil }
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.unicodeScalars.contains(where: { AIRelayReviewText.allowed($0) }) else { return nil }
        return text
    }
}

struct AIRelayTransactionReviewItem: Equatable, Identifiable {
    let id: Int64
    let merchant: String
    let amountMinor: Int64
    let currency: String
    let date: Date
    let beforeCategory: String?
    let category: String?
    let beforeTags: [String]?
    let tags: [String]?
    let beforeExcluded: Bool
    let excludedFromAnalytics: Bool?

    func matches(_ change: AIRelayTransactionChange) -> Bool {
        id == change.id && excludedFromAnalytics == change.excludedFromAnalytics &&
            category?.lowercased() == change.category?.lowercased() &&
            tags.map(Self.tagKeys) == change.tags.map(Self.tagKeys) &&
            ([merchant, currency] + [beforeCategory, category].compactMap { $0 } +
                (beforeTags ?? []) + (tags ?? [])).allSatisfy { text in
                    text.unicodeScalars.allSatisfy(AIRelayTransactionChange.allowsLabelScalar)
                }
    }

    private static func tagKeys(_ labels: [String]) -> Set<String> {
        Set(labels.map { $0.split(whereSeparator: \.isWhitespace).joined(separator: " ").lowercased() })
    }
}

enum AIRelayPlanningOperation: String, Equatable, Sendable {
    case createBudget = "create_budget"
    case updateBudget = "update_budget"
    case deleteBudget = "delete_budget"
    case createGoal = "create_goal"
    case updateGoal = "update_goal"
    case deleteGoal = "delete_goal"

    var isBudget: Bool {
        switch self {
        case .createBudget, .updateBudget, .deleteBudget: true
        case .createGoal, .updateGoal, .deleteGoal: false
        }
    }

    var creates: Bool { self == .createBudget || self == .createGoal }
    var deletes: Bool { self == .deleteBudget || self == .deleteGoal }
}

struct AIRelayPlanningProposal: Equatable, Sendable {
    let operation: AIRelayPlanningOperation
    let argumentsJSON: String
    let targetID: Int64?
    let requestedCurrency: String?
    let allowsInvestmentBuckets: Bool
    let requestedInvestmentBucket: Bool?

    init?(operation: AIRelayPlanningOperation, arguments: [String: Any], allowsInvestmentBuckets: Bool = false) {
        self.operation = operation
        self.allowsInvestmentBuckets = allowsInvestmentBuckets
        var hasInvestmentBucket: Bool?
        let fields = Set(arguments.keys)
        if operation.creates {
            guard arguments["name"] != nil, arguments[operation.isBudget ? "limit" : "target_amount"] != nil else { return nil }
            targetID = nil
        } else {
            guard let raw = arguments["id"] as? String, let id = Int64(raw), id > 0, String(id) == raw else { return nil }
            targetID = id
        }

        if operation.deletes {
            guard fields == ["id"] else { return nil }
        } else {
            let allowed: Set<String> = operation.isBudget
                ? ["name", "limit", "period", "week_start_day", "month_start_day", "start_date", "end_date", "rollover", "categories"]
                : ["name", "target_amount", "currency", "deadline"]
            let additional: Set<String>
            switch operation {
            case .createBudget: additional = ["currency"]
            case .createGoal: additional = ["already_saved"]
            default: additional = ["id"]
            }
            guard fields.isSubset(of: allowed.union(additional)),
                  operation.creates || fields.count > 1 else { return nil }
        }
        for (key, raw) in arguments {
            switch key {
            case "name":
                guard Self.isLabel(raw) else { return nil }
            case "currency":
                guard let currency = raw as? String, Self.isCurrency(currency) else { return nil }
            case "limit", "target_amount", "already_saved":
                guard Self.isDecimal(raw) else { return nil }
            case "period":
                guard let period = raw as? String, ["weekly", "monthly", "one_time"].contains(period) else { return nil }
            case "week_start_day", "month_start_day":
                guard let number = raw as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                      let day = raw as? Int, (1...(key == "week_start_day" ? 7 : 31)).contains(day) else { return nil }
            case "start_date", "end_date", "deadline":
                guard let date = raw as? String, AIRelayPlanningDate.parse(date) != nil else { return nil }
            case "rollover":
                guard let flag = raw as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() else { return nil }
            case "categories":
                guard let rows = raw as? [[String: Any]], rows.count <= 50 else { return nil }
                var investmentCount = 0
                for row in rows {
                    guard Set(row.keys).isSubset(of: ["name", "limit", "match_type"]),
                          Self.isLabel(row["name"]), row["limit"].map(Self.isDecimal) ?? true else { return nil }
                    if let matchType = row["match_type"] {
                        guard allowsInvestmentBuckets, matchType as? String == "INVESTMENT" else { return nil }
                        investmentCount += 1
                    }
                }
                guard investmentCount <= 1 else { return nil }
                hasInvestmentBucket = investmentCount == 1
            case "id": break // Checked against the operation before validating optional fields.
            default: return nil
            }
        }
        guard let data = try? JSONSerialization.data(withJSONObject: arguments, options: [.sortedKeys]) else { return nil }
        argumentsJSON = String(decoding: data, as: UTF8.self)
        requestedCurrency = (arguments["currency"] as? String)?.uppercased()
        requestedInvestmentBucket = hasInvestmentBucket
    }

    fileprivate static func isLabel(_ raw: Any?) -> Bool {
        guard let text = raw as? String, text.utf16.count <= 100,
              text.unicodeScalars.allSatisfy(AIRelayTransactionChange.allowsLabelScalar) else { return false }
        return text.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars.contains(where: AIRelayReviewText.allowed)
    }

    fileprivate static func isCurrency(_ text: String) -> Bool {
        text.utf8.count == 3 && text.utf8.allSatisfy { (65...90).contains($0) || (97...122).contains($0) }
    }

    private static func isDecimal(_ raw: Any) -> Bool {
        guard let text = raw as? String, (1...64).contains(text.utf8.count) else { return false }
        let tokens = text.split(separator: ".", omittingEmptySubsequences: false)
        return (1...2).contains(tokens.count) && tokens.allSatisfy { token in
            !token.isEmpty && token.utf8.allSatisfy { (48...57).contains($0) }
        }
    }
}

enum AIRelayPlanningDate {
    static func parse(_ text: String) -> Date? {
        let bytes = Array(text.utf8)
        guard bytes.count == 10, bytes[4] == 45, bytes[7] == 45,
              bytes.enumerated().allSatisfy({ $0.offset == 4 || $0.offset == 7 || (48...57).contains($0.element) })
        else { return nil }
        let parts = text.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, parts[0] > 0 else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        let values = DateComponents(year: parts[0], month: parts[1], day: parts[2])
        guard let date = calendar.date(from: values),
              calendar.dateComponents([.year, .month, .day], from: date) == values else { return nil }
        return date
    }
}

struct AIRelayBudgetReviewState: Equatable {
    struct Category: Equatable {
        let name: String
        let limitMinor: Int64
        let matchType: String?

        var isInvestment: Bool { matchType == "INVESTMENT" }
    }

    let id: Int64?
    let name: String
    let currency: String
    let kind: String
    let limitMinor: Int64
    let period: String
    let weekStartDay: Int?
    let monthStartDay: Int?
    let startDate: String?
    let endDate: String?
    let rollover: Bool
    let categories: [Category]

    var hasInvestmentBucket: Bool { categories.contains(where: \.isInvestment) }

    var canPresent: Bool {
        AIRelayPlanningProposal.isLabel(name) && AIRelayPlanningProposal.isCurrency(currency) &&
            ["limit", "target", "expected"].contains(kind) && ["weekly", "monthly", "one_time"].contains(period) &&
            (weekStartDay.map { (1...7).contains($0) } ?? true) &&
            (monthStartDay.map { $0 == -1 || (1...31).contains($0) } ?? true) &&
            limitMinor >= 0 && categories.count <= 50 && categories.filter(\.isInvestment).count <= 1 &&
            categories.allSatisfy {
                AIRelayPlanningProposal.isLabel($0.name) && $0.limitMinor >= 0 && ($0.matchType == nil || $0.isInvestment)
            } && [startDate, endDate].compactMap { $0 }.allSatisfy { AIRelayPlanningDate.parse($0) != nil }
    }
}

struct AIRelayGoalReviewState: Equatable {
    let id: Int64?
    let name: String
    let currency: String
    let targetMinor: Int64
    let alreadySavedMinor: Int64
    let savedMinor: Int64
    let dueDate: String?
    let contributionCount: Int
    let linkedTransactionCount: Int
    let isArchived: Bool

    var canPresent: Bool {
        AIRelayPlanningProposal.isLabel(name) && AIRelayPlanningProposal.isCurrency(currency) &&
            targetMinor >= 0 && alreadySavedMinor >= 0 && contributionCount >= 0 && linkedTransactionCount >= 0 &&
            (dueDate.map { AIRelayPlanningDate.parse($0) != nil } ?? true)
    }
}

struct AIRelayBudgetReview: Equatable {
    let operation: AIRelayPlanningOperation
    let before: AIRelayBudgetReviewState?
    let after: AIRelayBudgetReviewState?
    let deletedCategoryCount: Int
    let deletedHistoryCount: Int
    let resetsRollover: Bool

    func matches(_ request: AIRelayPlanningProposal) -> Bool {
        let states = [before, after].compactMap { $0 }
        return operation == request.operation && operation.isBudget &&
            states.allSatisfy { $0.canPresent && (request.allowsInvestmentBuckets || !$0.hasInvestmentBucket) } &&
            (request.requestedInvestmentBucket.map { after?.hasInvestmentBucket == $0 } ?? true) &&
            planningReviewMatches(request, before: before.map { ($0.id, $0.currency) }, after: after.map { ($0.id, $0.currency) }) &&
            deletedCategoryCount >= 0 && deletedHistoryCount >= 0 &&
            (operation.deletes || (deletedCategoryCount == 0 && deletedHistoryCount == 0)) &&
            (!resetsRollover || (operation == .updateBudget && after?.rollover == true))
    }
}

struct AIRelayGoalReview: Equatable {
    let operation: AIRelayPlanningOperation
    let before: AIRelayGoalReviewState?
    let after: AIRelayGoalReviewState?

    func matches(_ request: AIRelayPlanningProposal) -> Bool {
        operation == request.operation && !operation.isBudget &&
            [before, after].compactMap { $0 }.allSatisfy(\.canPresent) &&
            planningReviewMatches(request, before: before.map { ($0.id, $0.currency) }, after: after.map { ($0.id, $0.currency) })
    }
}

private func planningReviewMatches(
    _ request: AIRelayPlanningProposal, before: (id: Int64?, currency: String)?, after: (id: Int64?, currency: String)?
) -> Bool {
    let operation = request.operation
    if operation.creates {
        guard before == nil, let after, after.id == nil else { return false }
        return request.requestedCurrency.map { after.currency.uppercased() == $0 } ?? true
    }
    guard let before, before.id == request.targetID else { return false }
    if operation.deletes { return after == nil }
    guard let after, after.id == request.targetID else { return false }
    let expectedCurrency = request.requestedCurrency ?? before.currency.uppercased()
    return after.currency.uppercased() == expectedCurrency
}

private enum AIRelayClassificationValidation {
    static let transactionTypes: Set<String> = ["EXPENSE", "INCOME", "INVESTMENT", "CREDIT", "TRANSFER"]

    static func label(_ raw: Any?) -> String? {
        guard let raw = raw as? String, raw.utf16.count <= 100,
              raw.unicodeScalars.allSatisfy(AIRelayTransactionChange.allowsLabelScalar) else { return nil }
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return value.unicodeScalars.contains(where: AIRelayReviewText.allowed) ? value : nil
    }

    static func merchantKey(_ name: String) -> Data {
        // This matches Android's whole-name SQLite LOWER, which folds only ASCII.
        Data(name.trimmingCharacters(in: .whitespacesAndNewlines).utf8.map { byte in
            (65...90).contains(byte) ? byte + 32 : byte
        })
    }
}

enum AIRelayRuleOperation: String, Equatable, Sendable {
    case create = "create_rule"
    case update = "update_rule"
    case delete = "delete_rule"
}

struct AIRelayRuleConditionReview: Equatable {
    let field: String
    let operatorName: String
    let value: String
    let logicalOperator: String

    var canPresent: Bool {
        guard AIRelayClassificationValidation.label(value) != nil, ["AND", "OR"].contains(logicalOperator) else { return false }
        switch field {
        case "MERCHANT", "BANK_NAME", "CATEGORY": return ["EQUALS", "CONTAINS", "STARTS_WITH"].contains(operatorName)
        case "TYPE": return ["EQUALS", "NOT_EQUALS"].contains(operatorName) &&
            AIRelayClassificationValidation.transactionTypes.contains(value)
        default: return false
        }
    }
}

struct AIRelayRuleActionReview: Equatable {
    let field: String
    let actionType: String
    let value: String

    var canPresent: Bool {
        guard actionType == "SET", AIRelayClassificationValidation.label(value) != nil else { return false }
        return field == "CATEGORY" || (field == "TYPE" && AIRelayClassificationValidation.transactionTypes.contains(value))
    }
}

struct AIRelayRuleProposal: Equatable, Sendable {
    let operation: AIRelayRuleOperation
    let argumentsJSON: String
    let ruleID: String?
    let applyToPast: String

    init?(operation: AIRelayRuleOperation, arguments: [String: Any]) {
        self.operation = operation
        let keys = Set(arguments.keys)
        switch operation {
        case .create:
            guard Set(["name", "conditions", "actions"]).isSubset(of: keys) else { return nil }
            ruleID = nil
        case .update, .delete:
            guard let id = AIRelayClassificationValidation.label(arguments["id"]) else { return nil }
            guard operation == .delete ? keys == ["id"] : keys.count > 1 else { return nil }
            ruleID = id
        }
        let definition: Set<String> = ["name", "priority", "conditions", "actions", "apply_to_past"]
        let allowed = operation == .create ? definition : definition.union(["id"])
        guard keys.isSubset(of: allowed) else { return nil }
        if let name = arguments["name"], AIRelayClassificationValidation.label(name) == nil { return nil }
        if let priority = arguments["priority"] {
            guard let number = priority as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                  let numberValue = priority as? Int, Int32(exactly: numberValue) != nil else { return nil }
        }
        if let raw = arguments["apply_to_past"] {
            guard let mode = raw as? String, ["none", "uncategorized", "all"].contains(mode) else { return nil }
            applyToPast = mode
        } else {
            applyToPast = "none"
        }
        if let conditions = arguments["conditions"] {
            guard let rows = conditions as? [[String: Any]], (1...20).contains(rows.count),
                  rows.allSatisfy(Self.validCondition) else { return nil }
        }
        if let actions = arguments["actions"] {
            guard let rows = actions as? [[String: Any]], (1...2).contains(rows.count) else { return nil }
            let parsed = rows.compactMap(Self.action)
            guard parsed.count == rows.count, Set(parsed.map(\.field)).count == parsed.count,
                  applyToPast == "none" || (parsed.count == 1 && parsed[0].field == "CATEGORY") else { return nil }
        }
        guard let data = try? JSONSerialization.data(withJSONObject: arguments, options: [.sortedKeys]) else { return nil }
        argumentsJSON = String(decoding: data, as: UTF8.self)
    }

    private static func validCondition(_ row: [String: Any]) -> Bool {
        guard Set(row.keys).isSubset(of: ["field", "operator", "value", "logicalOperator"]),
              let field = row["field"] as? String, let operation = row["operator"] as? String,
              let value = row["value"] as? String else { return false }
        if let logicalOperator = row["logicalOperator"], !(logicalOperator is String) { return false }
        return AIRelayRuleConditionReview(field: field, operatorName: operation, value: value,
                                          logicalOperator: row["logicalOperator"] as? String ?? "AND").canPresent
    }

    private static func action(_ row: [String: Any]) -> AIRelayRuleActionReview? {
        guard Set(row.keys) == ["field", "actionType", "value"],
              let field = row["field"] as? String, let actionType = row["actionType"] as? String,
              let value = row["value"] as? String else { return nil }
        let action = AIRelayRuleActionReview(field: field, actionType: actionType, value: value)
        return action.canPresent ? action : nil
    }
}

struct AIRelayRuleReviewState: Equatable {
    let id: String?
    let name: String
    let priority: Int
    let isEnabled: Bool
    let conditions: [AIRelayRuleConditionReview]
    let actions: [AIRelayRuleActionReview]

    var canPresent: Bool {
        AIRelayClassificationValidation.label(name) != nil && (1...20).contains(conditions.count) &&
            (1...2).contains(actions.count) && conditions.allSatisfy(\.canPresent) &&
            actions.allSatisfy(\.canPresent) && Set(actions.map(\.field)).count == actions.count
    }

    var visibleLabels: [String] {
        [name] + conditions.map(\.value) + actions.map(\.value)
    }
}

struct AIRelayClassificationHistoryItem: Equatable, Identifiable {
    let id: Int64
    let merchant: String
    let amountMinor: Int64
    let currency: String
    let date: Date
    let beforeCategory: String
    let afterCategory: String

    var canPresent: Bool {
        id > 0 && AIRelayPlanningProposal.isCurrency(currency) &&
            [merchant, beforeCategory, afterCategory].allSatisfy {
                $0.unicodeScalars.allSatisfy(AIRelayTransactionChange.allowsLabelScalar)
            }
    }
}

struct AIRelayRuleReview: Equatable {
    let operation: AIRelayRuleOperation
    let before: AIRelayRuleReviewState?
    let after: AIRelayRuleReviewState?
    let applyToPast: String
    let historicalChanges: [AIRelayClassificationHistoryItem]
    let deletedHistoryCount: Int

    func matches(_ requested: AIRelayRuleProposal) -> Bool {
        guard operation == requested.operation, applyToPast == requested.applyToPast,
              deletedHistoryCount >= 0, operation == .delete || deletedHistoryCount == 0,
              historicalChanges.count <= 500, historicalChanges.allSatisfy(\.canPresent),
              Set(historicalChanges.map(\.id)).count == historicalChanges.count,
              [before, after].compactMap({ $0 }).allSatisfy(\.canPresent),
              applyToPast != "none" || historicalChanges.isEmpty else { return false }
        switch operation {
        case .create: return before == nil && after != nil && after?.id == nil
        case .update: return before?.id == requested.ruleID && after?.id == requested.ruleID
        case .delete: return before?.id == requested.ruleID && after == nil && historicalChanges.isEmpty
        }
    }
}

struct AIRelayMerchantCategoryChange: Equatable, Sendable {
    let merchant: String
    let category: String
    let fromCategory: String?

    init?(wire: [String: Any]) {
        guard Set(wire.keys).isSubset(of: ["merchant", "category", "from_category"]),
              let merchant = AIRelayClassificationValidation.label(wire["merchant"]),
              let category = AIRelayClassificationValidation.label(wire["category"]) else { return nil }
        if let raw = wire["from_category"] {
            guard let from = AIRelayClassificationValidation.label(raw) else { return nil }
            fromCategory = from
        } else {
            fromCategory = nil
        }
        self.merchant = merchant
        self.category = category
    }

    var merchantKey: Data { AIRelayClassificationValidation.merchantKey(merchant) }

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.merchant.utf8.elementsEqual(rhs.merchant.utf8) && lhs.category.utf8.elementsEqual(rhs.category.utf8) &&
            lhs.fromCategory.map { Data($0.utf8) } == rhs.fromCategory.map { Data($0.utf8) }
    }
}

struct AIRelayMerchantCategoryReviewItem: Equatable {
    let merchant: String
    let previousCategory: String?
    let category: String
    let fromCategory: String
    let pastTransactionCount: Int
    let pastTransactions: [AIRelayClassificationHistoryItem]

    func matches(_ requested: AIRelayMerchantCategoryChange) -> Bool {
        AIRelayClassificationValidation.merchantKey(merchant) == requested.merchantKey &&
            category.caseInsensitiveCompare(requested.category) == .orderedSame &&
            fromCategory.caseInsensitiveCompare(requested.fromCategory ?? "Others") == .orderedSame &&
            pastTransactionCount == pastTransactions.count && pastTransactions.allSatisfy(\.canPresent) &&
            visibleLabels.allSatisfy { $0.unicodeScalars.allSatisfy(AIRelayTransactionChange.allowsLabelScalar) }
    }

    var visibleLabels: [String] { [merchant, category, fromCategory] + [previousCategory].compactMap { $0 } }
}

enum AIRelayReviewedProposal: Equatable, Sendable {
    case category(AIRelayCategoryProposal)
    case merchantAliases([AIRelayMerchantAliasChange])
    case transactions([AIRelayTransactionChange])
    case planning(AIRelayPlanningProposal)
    case rule(AIRelayRuleProposal)
    case merchantCategories([AIRelayMerchantCategoryChange])

    init?(name: String, arguments: [String: Any], version: AIRelayReviewedVersion) {
        switch name {
        case "create_category":
            guard let proposal = AIRelayCategoryProposal(arguments: arguments) else { return nil }
            self = .category(proposal)
        case "set_merchant_aliases" where version.rawValue >= AIRelayReviewedVersion.categoriesAndAliases.rawValue:
            guard Set(arguments.keys) == ["aliases"], let rows = arguments["aliases"] as? [[String: Any]],
                  (1...20).contains(rows.count) else { return nil }
            var changes: [AIRelayMerchantAliasChange] = []
            var seen = Set<Data>()
            for row in rows {
                guard Set(row.keys) == ["merchant", "alias"],
                      let rawMerchant = row["merchant"] as? String, let rawAlias = row["alias"] as? String,
                      rawMerchant.utf16.count <= 100, rawAlias.utf16.count <= 100,
                      rawMerchant.unicodeScalars.allSatisfy(AIRelayReviewText.allowed),
                      rawAlias.unicodeScalars.allSatisfy(AIRelayReviewText.allowed) else { return nil }
                let merchant = rawMerchant.trimmingCharacters(in: .whitespacesAndNewlines)
                let alias = rawAlias.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !merchant.isEmpty, rawAlias.isEmpty || !alias.isEmpty,
                      seen.insert(Data(merchant.lowercased().utf8)).inserted else { return nil }
                changes.append(AIRelayMerchantAliasChange(merchant: merchant, alias: alias))
            }
            self = .merchantAliases(changes)
        case "update_transactions" where version.rawValue >= AIRelayReviewedVersion.includingTransactions.rawValue:
            guard Set(arguments.keys) == ["updates"], let rows = arguments["updates"] as? [[String: Any]],
                  (1...100).contains(rows.count) else { return nil }
            let changes = rows.compactMap(AIRelayTransactionChange.init(wire:))
            guard changes.count == rows.count, Set(changes.map(\.id)).count == changes.count else { return nil }
            self = .transactions(changes)
        case "categorize_merchants" where version.supportsRules:
            guard Set(arguments.keys) == ["mappings"], let rows = arguments["mappings"] as? [[String: Any]],
                  (1...20).contains(rows.count) else { return nil }
            let mappings = rows.compactMap(AIRelayMerchantCategoryChange.init(wire:))
            guard mappings.count == rows.count, Set(mappings.map(\.merchantKey)).count == mappings.count else { return nil }
            self = .merchantCategories(mappings)
        default:
            if version.rawValue >= AIRelayReviewedVersion.includingPlanning.rawValue,
               let operation = AIRelayPlanningOperation(rawValue: name),
               let proposal = AIRelayPlanningProposal(
                   operation: operation, arguments: arguments, allowsInvestmentBuckets: version.supportsInvestmentBuckets
               ) {
                self = .planning(proposal)
            } else if version.supportsRules, let operation = AIRelayRuleOperation(rawValue: name),
                      let proposal = AIRelayRuleProposal(operation: operation, arguments: arguments) {
                self = .rule(proposal)
            } else {
                return nil
            }
        }
    }

    func isSupported(in version: AIRelayReviewedVersion) -> Bool {
        switch self {
        case .category: true
        case .merchantAliases: version != .categories
        case .transactions: version.rawValue >= AIRelayReviewedVersion.includingTransactions.rawValue
        case .planning(let proposal):
            version.rawValue >= AIRelayReviewedVersion.includingPlanning.rawValue &&
                proposal.allowsInvestmentBuckets == version.supportsInvestmentBuckets
        case .rule, .merchantCategories: version.supportsRules
        }
    }

    var reviewInterval: TimeInterval {
        switch self {
        case .transactions, .planning, .rule, .merchantCategories: 300
        case .category, .merchantAliases: 60
        }
    }
}

enum AIRelayReviewStatus: String, Equatable, Sendable {
    case pending = "pending_confirmation"
    case applied, unchanged, refused, cancelled, expired, stale
}

enum AIRelayReviewDetails: Equatable {
    case category(AIRelayCategoryProposal, alreadyExists: Bool)
    case merchantAliases([AIRelayMerchantAliasReviewItem])
    case transactions([AIRelayTransactionReviewItem])
    case budget(AIRelayBudgetReview)
    case goal(AIRelayGoalReview)
    case rule(AIRelayRuleReview)
    case merchantCategories([AIRelayMerchantCategoryReviewItem])

    var requiresDestructiveConfirmation: Bool {
        switch self {
        case let .budget(review): review.operation.deletes
        case let .goal(review): review.operation.deletes
        case let .rule(review): review.operation == .delete
        default: false
        }
    }
}

struct AIRelayPreparedReview {
    let proposal: AIRelayReviewedProposal
    let details: AIRelayReviewDetails
    let apply: @MainActor (AIRelayApprovalPermit) async -> AIRelayReviewStatus

    func matches(_ requested: AIRelayReviewedProposal) -> Bool {
        guard proposal == requested else { return false }
        switch (requested, details) {
        case let (.category(requested), .category(prepared, _)):
            return requested == prepared
        case let (.merchantAliases(requested), .merchantAliases(prepared)):
            return prepared.count == requested.count && zip(prepared, requested).allSatisfy { $0.matches($1) }
        case let (.transactions(requested), .transactions(prepared)):
            return prepared.count == requested.count && zip(prepared, requested).allSatisfy { $0.matches($1) }
        case let (.planning(requested), .budget(prepared)):
            return prepared.matches(requested)
        case let (.planning(requested), .goal(prepared)):
            return prepared.matches(requested)
        case let (.rule(requested), .rule(prepared)):
            return prepared.matches(requested)
        case let (.merchantCategories(requested), .merchantCategories(prepared)):
            let ids = prepared.flatMap { $0.pastTransactions.map(\.id) }
            return prepared.count == requested.count && zip(prepared, requested).allSatisfy { $0.matches($1) } &&
                ids.count <= 500 && Set(ids).count == ids.count
        default:
            return false
        }
    }
}

struct AIRelayReviewPrompt: Identifiable {
    let id: String
    let details: AIRelayReviewDetails
}

/// Read synchronously by the ledger writer at its transaction boundary.
final class AIRelayApprovalPermit: @unchecked Sendable {
    private let lock = NSLock()
    private var revoked = false
    private let deadline: TimeInterval
    private let now: @Sendable () -> TimeInterval
    private let parent: AIRelayApprovalPermit?

    init(deadline: TimeInterval, now: @escaping @Sendable () -> TimeInterval, parent: AIRelayApprovalPermit? = nil) {
        self.deadline = deadline
        self.now = now
        self.parent = parent
    }

    var isValid: Bool {
        lock.lock()
        defer { lock.unlock() }
        return !revoked && now() < deadline && (parent?.isValid ?? true)
    }

    func revoke() {
        lock.lock()
        revoked = true
        lock.unlock()
    }
}

enum AIRelayReviewedFrame {
    struct Route {
        let session: String
        let call: String
        let version: AIRelayReviewedVersion

        init(session: String, call: String, version: AIRelayReviewedVersion = .categories) {
            self.session = session
            self.call = call
            self.version = version
        }
    }

    case ready(String, version: AIRelayReviewedVersion)
    case propose(Route, grant: String, key: String, proposal: AIRelayReviewedProposal?)
    case acknowledge(Route, operation: String)
    case status(Route, grant: String, operation: String)

    init?(_ text: String) {
        guard text.utf8.count <= AIRelayReviewedVersion.includingInvestmentBudgets.messageSizeLimit,
              let fields = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              let rawVersion = fields["version"] as? Int, let version = AIRelayReviewedVersion(rawValue: rawVersion),
              text.utf8.count <= version.messageSizeLimit,
              let type = fields["type"] as? String,
              let session = fields["sessionId"] as? String, Self.uuid(session) else { return nil }
        if type == "reviewed_ready" {
            guard Set(fields.keys) == ["type", "version", "sessionId"] else { return nil }
            self = .ready(session, version: version)
            return
        }
        guard let call = fields["id"] as? String, Self.uuid(call) else { return nil }
        let route = Route(session: session, call: call, version: version)
        switch type {
        case "reviewed_propose":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "grantId", "idempotencyKey", "name", "arguments"],
                  let grant = fields["grantId"] as? String, Self.grant(grant),
                  let key = fields["idempotencyKey"] as? String, Self.uuid(key) else { return nil }
            let proposal: AIRelayReviewedProposal?
            if let name = fields["name"] as? String, let arguments = fields["arguments"] as? [String: Any] {
                proposal = AIRelayReviewedProposal(name: name, arguments: arguments, version: version)
            } else {
                proposal = nil
            }
            self = .propose(route, grant: grant, key: key, proposal: proposal)
        case "reviewed_ack":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "operationId"],
                  let operation = fields["operationId"] as? String, Self.uuid(operation) else { return nil }
            self = .acknowledge(route, operation: operation)
        case "reviewed_status":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "grantId", "operationId"],
                  let grant = fields["grantId"] as? String, Self.grant(grant),
                  let operation = fields["operationId"] as? String, Self.uuid(operation) else { return nil }
            self = .status(route, grant: grant, operation: operation)
        default:
            return nil
        }
    }

    private static func uuid(_ value: String) -> Bool {
        value.utf8.count == 36 && UUID(uuidString: value) != nil
    }

    private static func grant(_ value: String) -> Bool {
        value.utf8.count == 32 && value.utf8.allSatisfy { $0 >= 48 && $0 <= 57 || $0 >= 97 && $0 <= 102 }
    }
}

struct AIRelayReviewReply: Equatable {
    let operation: String
    let status: AIRelayReviewStatus

    func packet(for route: AIRelayReviewedFrame.Route, staging: Bool) throws -> String {
        let data = try JSONSerialization.data(withJSONObject: [
            "type": staging ? "reviewed_staged" : "reviewed_status_result",
            "version": route.version.rawValue, "sessionId": route.session, "id": route.call,
            "operationId": operation, "status": status.rawValue,
        ])
        return String(decoding: data, as: UTF8.self)
    }
}

/// One live proposal and a bounded outcome cache for a single foreground relay socket.
@MainActor
final class AIRelayReviewedSession {
    typealias Prepare = @MainActor (AIRelayReviewedProposal) async throws -> AIRelayPreparedReview

    private struct Key: Hashable {
        let grant: String
        let idempotency: String
    }

    private enum Phase {
        case preparing
        case awaitingAck(call: String, expires: TimeInterval)
        case ready
        case applying(AIRelayApprovalPermit)
        case terminal(AIRelayReviewStatus)
    }

    private struct Record {
        let id: String
        let proposal: AIRelayReviewedProposal
        let expires: TimeInterval
        var phase: Phase
        var prepared: AIRelayPreparedReview?

        var reply: AIRelayReviewReply {
            if case let .terminal(status) = phase { return AIRelayReviewReply(operation: id, status: status) }
            return AIRelayReviewReply(operation: id, status: .pending)
        }
    }

    private let capacity = 32
    private let version: AIRelayReviewedVersion
    private let sessionPermit: AIRelayApprovalPermit
    private let deadline: TimeInterval
    private let now: @Sendable () -> TimeInterval
    private let prepare: Prepare
    private var sessionID: String?
    private var records: [Key: Record] = [:]
    private var current: Key?

    init(version: AIRelayReviewedVersion = .categories, deadline: TimeInterval,
         now: @escaping @Sendable () -> TimeInterval, prepare: @escaping Prepare) {
        self.version = version
        self.deadline = deadline
        self.now = now
        self.prepare = prepare
        sessionPermit = AIRelayApprovalPermit(deadline: deadline, now: now)
    }

    var lifecyclePermit: AIRelayApprovalPermit { sessionPermit }
    var isNegotiated: Bool { sessionPermit.isValid && sessionID != nil }

    var prompt: AIRelayReviewPrompt? {
        guard sessionPermit.isValid, let current, let row = records[current],
              row.expires > now(), case .ready = row.phase, let draft = row.prepared else { return nil }
        return AIRelayReviewPrompt(id: row.id, details: draft.details)
    }

    func negotiate(session: String, version: AIRelayReviewedVersion = .categories) {
        guard sessionPermit.isValid, sessionID == nil, self.version == version else { return }
        sessionID = session
    }

    func matches(_ route: AIRelayReviewedFrame.Route) -> Bool {
        sessionPermit.isValid && sessionID == route.session && version == route.version
    }

    func close() {
        sessionPermit.revoke()
        if let current, case let .applying(permit)? = records[current]?.phase { permit.revoke() }
        current = nil
        records.removeAll()
        sessionID = nil
    }

    func stage(
        route: AIRelayReviewedFrame.Route, grant: String, key: String, proposal: AIRelayReviewedProposal?
    ) async -> AIRelayReviewReply {
        expire()
        guard !Task.isCancelled, matches(route), let proposal, proposal.isSupported(in: version) else { return Self.refused() }
        let address = Key(grant: grant, idempotency: key.lowercased())
        if var existing = records[address] {
            guard proposal == existing.proposal else { return Self.refused() }
            if case .preparing = existing.phase { return Self.refused() }
            if case let .awaitingAck(_, expires) = existing.phase {
                existing.phase = .awaitingAck(call: route.call, expires: expires)
                records[address] = existing
            }
            return existing.reply
        }
        guard records.count < capacity, current == nil else { return Self.refused() }

        let id = UUID().uuidString.lowercased()
        let started = now()
        let expires = min(deadline, started + proposal.reviewInterval)
        var record = Record(id: id, proposal: proposal, expires: expires, phase: .preparing)
        records[address] = record
        current = address
        let draft = try? await prepare(proposal)
        expire()
        guard matches(route), current == address,
              records[address]?.id == id, case .preparing? = records[address]?.phase else {
            return records[address]?.reply ?? Self.refused(operation: id)
        }
        guard !Task.isCancelled, now() < started + 15, let draft, draft.matches(proposal) else {
            let status: AIRelayReviewStatus = Task.isCancelled ? .cancelled : (now() >= started + 15 ? .expired : .refused)
            finish(address, status: status)
            return records[address]?.reply ?? Self.refused(operation: id)
        }
        record.phase = .awaitingAck(call: route.call, expires: min(expires, now() + 5))
        record.prepared = draft
        records[address] = record
        return record.reply
    }

    func acknowledge(route: AIRelayReviewedFrame.Route, operation: String) {
        expire()
        guard matches(route), let current, var record = records[current],
              record.id == operation, case let .awaitingAck(call, _) = record.phase, call == route.call else { return }
        record.phase = .ready
        records[current] = record
    }

    func status(route: AIRelayReviewedFrame.Route, grant: String, operation: String) -> AIRelayReviewReply {
        expire()
        guard matches(route),
              let record = records.first(where: { $0.key.grant == grant && $0.value.id == operation })?.value else {
            return Self.refused(operation: operation)
        }
        return record.reply
    }

    func reject(operation: String) {
        expire()
        guard let current, let record = records[current], record.id == operation, case .ready = record.phase else { return }
        finish(current, status: .cancelled)
    }

    func approve(operation: String, confirmedDeletion: Bool = false, onClaim: @MainActor () -> Void = {}) async {
        expire()
        guard !Task.isCancelled, sessionPermit.isValid, let current, var record = records[current], record.id == operation,
              case .ready = record.phase, let draft = record.prepared,
              !draft.details.requiresDestructiveConfirmation || confirmedDeletion else { return }
        let permit = AIRelayApprovalPermit(deadline: record.expires, now: now, parent: sessionPermit)
        record.phase = .applying(permit)
        record.prepared = nil
        records[current] = record
        onClaim()
        let result: AIRelayReviewStatus = await withTaskCancellationHandler {
            if !permit.isValid { return .cancelled }
            return await draft.apply(permit)
        } onCancel: {
            permit.revoke()
        }
        let stillAuthorized = permit.isValid
        permit.revoke()
        guard self.current == current, records[current]?.id == operation else { return }
        let status: AIRelayReviewStatus
        switch result {
        case .applied, .unchanged: status = result // The transaction already crossed its authorization boundary.
        case .pending: status = .refused
        default: status = now() >= record.expires ? .expired : (stillAuthorized ? result : .cancelled)
        }
        finish(current, status: status)
    }

    func expire() {
        if !sessionPermit.isValid {
            close()
            return
        }
        guard let current, let record = records[current] else { return }
        switch record.phase {
        case let .awaitingAck(_, expires) where now() >= expires:
            finish(current, status: .expired)
        case let .applying(permit) where now() >= record.expires:
            permit.revoke()
        case .preparing, .ready:
            if now() >= record.expires { finish(current, status: .expired) }
        default:
            break
        }
    }

    private func finish(_ key: Key, status: AIRelayReviewStatus) {
        records[key]?.phase = .terminal(status)
        records[key]?.prepared = nil
        if current == key { current = nil }
    }

    private static func refused(operation: String = UUID().uuidString.lowercased()) -> AIRelayReviewReply {
        AIRelayReviewReply(operation: operation, status: .refused)
    }
}
