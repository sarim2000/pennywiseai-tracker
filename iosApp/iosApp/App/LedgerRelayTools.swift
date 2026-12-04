import CoreFoundation
import Foundation
import Shared

enum LedgerRelayTools {
    static func result(name: String, arguments: [String: Any], facade: PennyWiseSharedFacade) async -> [String: Any] {
        do {
            let request = try Request(name, arguments: arguments, zone: .current)
            try checkScope(facade)
            let body: [String: Any]
            switch name {
            case "search_transactions", "spending_summary":
                guard let from = request.from, let through = request.through else { throw Failure.invalidDates }
                let snapshot = try await facade.captureRelayLedger(
                    from: from, through: through, requestedTags: request.tags + request.excludedTags
                )
                body = ledgerResult(request, snapshot: snapshot)
            case "list_categories":
                body = ["categories": facade.getAllCategories().map {
                    ["name": $0.name, "kind": $0.isIncome ? "income" : "expense"]
                }]
            case "list_accounts":
                body = ["accounts": facade.getAllAccounts().map { row in
                    [
                        "account": maskedAccount(row.bankName, row.accountLast4) ?? row.bankName,
                        "kind": row.isCreditCard ? "credit card" : (row.accountType ?? "account").lowercased(),
                        row.isCreditCard ? "outstanding" : "balance": money(Decimal(row.balanceMinor), row.currency),
                        "as_of": request.dateTime.string(from: date(row.lastUpdatedEpochMillis))
                    ] as [String: Any]
                }]
            case "list_subscriptions":
                body = ["subscriptions": facade.getAllSubscriptions().compactMap { subscriptionRecord($0, day: request.day) }]
            case "list_rules":
                body = ruleList(try await facade.listRelayRules())
            case "preview_rule":
                let plan = try categoryRulePreview(
                    arguments: arguments, rules: try await facade.listRelayRules(),
                    categories: facade.getAllCategories().map(\.name)
                )
                let rows = try await facade.previewHistoricalCategoryRule(rule: plan.rule)
                body = categoryRulePreviewResult(plan, rows: rows)
            case "list_goals":
                body = ["goals": facade.getGoals().map { row in
                    let status = row.isArchived ? "archived" : (row.savedMinor >= row.targetMinor ? "reached" : "active")
                    var item: [String: Any] = [
                        "id": String(row.id), "name": row.name, "status": status,
                        "target": money(Decimal(row.targetMinor), row.currency), "saved": money(Decimal(row.savedMinor), row.currency)
                    ]
                    if let due = row.dueEpochMillis {
                        let day = date(due.int64Value)
                        item["deadline"] = request.day.string(from: day)
                        if status == "active" && day < request.calendar.startOfDay(for: Date()) { item["past_deadline"] = true }
                    }
                    return item
                }]
            case "list_budgets":
                let budgets = facade.getAllBudgets().filter(\.isActive)
                var result: [String: Any] = ["budgets": budgets.map { budget($0, request: request) }]
                if Set(budgets.map(\.currency)).count == 1 { result["limit_currency"] = budgets.first?.currency }
                body = result
            default:
                throw Failure.unsupported
            }
            try checkScope(facade)
            return response(body)
        } catch let failure as Failure {
            return response(["error": failure.message], isError: true)
        } catch {
            return response(["error": "PennyWise couldn’t read this ledger. Check the active profile and try again."], isError: true)
        }
    }

    static func subscriptionRecord(_ row: SharedSubscriptionItem, day: DateFormatter) -> [String: Any]? {
        guard row.state == "ACTIVE" else { return nil }
        var record: [String: Any] = [
            "merchant": row.merchantName, "amount": money(Decimal(row.amountMinor), row.currency),
            "direction": row.direction
        ]
        record["billing_cycle"] = row.billingCadence
        record["category"] = row.category
        if let due = row.nextPaymentEpochMillis { record["next_payment"] = day.string(from: date(due.int64Value)) }
        return record
    }

    static func ruleList(_ rules: [SharedRuleItem]) -> [String: Any] {
        let entries: [[String: Any]] = rules.compactMap { rule in
            guard let conditions = RuleEditorCondition.read(rule.conditionsJson), validConditions(conditions),
                  let actions = RuleEditorAction.read(rule.actionsJson), validActions(actions)
            else { return nil }
            return [
                "id": rule.id, "name": rule.name, "description": NSNull(), "priority": rule.priority, "isActive": rule.isEnabled,
                "conditions": conditions.map {
                    ["field": $0.field.rawValue, "operator": $0.comparison.rawValue, "value": $0.value,
                     "logicalOperator": $0.logicalOperator.rawValue]
                },
                "actions": actions.map { ["field": $0.field, "actionType": $0.actionType, "value": $0.value] }
            ]
        }
        var result: [String: Any] = ["version": 1, "rules": entries]
        if entries.count != rules.count { result["omitted_rules"] = rules.count - entries.count }
        return result
    }

    struct CategoryRulePreview {
        let rule: SharedRuleItem
        let mode: String
    }

    /// Reuses the in-app category preview. Refuses rules the iPhone cannot evaluate completely.
    static func categoryRulePreview(
        arguments: [String: Any], rules: [SharedRuleItem], categories: [String]
    ) throws -> CategoryRulePreview {
        let accepted: Set<String> = ["id", "name", "description", "priority", "conditions", "actions", "apply_to_past"]
        guard Set(arguments.keys).isSubset(of: accepted) else { throw Failure.invalidArguments }
        let mode: String
        if let raw = arguments["apply_to_past"] {
            if let text = raw as? String, ["all", "uncategorized"].contains(text) {
                mode = text
            } else if let number = raw as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID(), number.boolValue {
                mode = "uncategorized"
            } else {
                throw Failure.invalidArguments
            }
        } else {
            mode = "uncategorized"
        }
        // A description never affects the preview and is not returned to the caller.
        if let description = arguments["description"], !(description is String), !(description is NSNull) {
            throw Failure.invalidArguments
        }

        let id = try ruleText(arguments, "id")
        let existing = id.flatMap { target in rules.first { $0.id == target } }
        if id != nil && existing == nil { throw Failure.invalidRule }
        let priorConditions = existing.flatMap { RuleEditorCondition.read($0.conditionsJson) }
        let priorActions = existing.flatMap { RuleEditorAction.read($0.actionsJson) }
        if let existing {
            guard existing.isEnabled, let priorConditions, validConditions(priorConditions),
                  let priorActions, validActions(priorActions) else { throw Failure.invalidRule }
        }
        guard let name = try ruleText(arguments, "name") ?? existing?.name else { throw Failure.invalidRule }
        if rules.contains(where: { $0.id != id && key($0.name) == key(name) }) { throw Failure.invalidRule }

        let priority: Int32
        if let raw = arguments["priority"] {
            guard let number = raw as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                  let value = Int32(exactly: number.doubleValue) else { throw Failure.invalidArguments }
            priority = value
        } else {
            priority = existing?.priority ?? 100
        }
        let conditions = try ruleFields(
            arguments["conditions"], keys: ["field", "operator", "value", "logicalOperator"], as: RuleEditorCondition.self
        ) ?? priorConditions
        let actions = try ruleFields(
            arguments["actions"], keys: ["field", "actionType", "value"], as: RuleEditorAction.self
        ) ?? priorActions
        guard let conditions, validConditions(conditions),
              let actions, actions.allSatisfy({ $0.field == "CATEGORY" && $0.actionType == "SET" }),
              let last = actions.last, let category = categories.first(where: { key($0) == key(last.value) })
        else { throw Failure.invalidRule }
        let encoder = JSONEncoder()
        let rule = SharedRuleItem(
            id: existing?.id ?? "relay-preview", name: name,
            conditionsJson: String(decoding: try encoder.encode(conditions), as: UTF8.self),
            actionsJson: String(decoding: try encoder.encode([RuleEditorAction(field: "CATEGORY", value: category)]), as: UTF8.self),
            isEnabled: true, priority: priority
        )
        return CategoryRulePreview(rule: rule, mode: mode)
    }

    static func categoryRulePreviewResult(_ preview: CategoryRulePreview, rows: [SharedRecentTransactionItem]) -> [String: Any] {
        let count = preview.mode == "all" ? rows.count : rows.filter { row in
            let category = key(row.category)
            let allocated = row.transactionType == "INCOME" ? row.billRepaymentMinor : row.billShareMinor
            return (category.isEmpty || category == "others") && !row.excludedFromAnalytics && row.amountMinor > max(allocated, 0)
        }.count
        return ["rule": preview.rule.name, "past_transactions_would_update": count, "apply_to_past": preview.mode]
    }

    private static let transactionTypes: Set<String> = ["EXPENSE", "INCOME", "TRANSFER", "CREDIT", "INVESTMENT"]

    // Keep the relay's supported model independent from richer local rule conditions.
    private static func validConditions(_ conditions: [RuleEditorCondition]) -> Bool {
        !conditions.isEmpty && conditions.allSatisfy {
            [.merchant, .bank, .category, .type].contains($0.field) &&
                !$0.value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                $0.field.operators.contains($0.comparison) &&
                ($0.field != .type || transactionTypes.contains($0.value))
        }
    }

    private static func validActions(_ actions: [RuleEditorAction]) -> Bool {
        if actions.count == 1, actions[0].isCaptureBlock { return true }
        return !actions.isEmpty && actions.allSatisfy {
            $0.actionType == "SET" && (
                ($0.field == "CATEGORY" && !key($0.value).isEmpty) ||
                ($0.field == "TYPE" && transactionTypes.contains($0.value))
            )
        }
    }

    private static func ruleFields<T: Decodable>(_ raw: Any?, keys: Set<String>, as type: T.Type) throws -> [T]? {
        guard let raw else { return nil }
        guard let fields = raw as? [[String: Any]], fields.allSatisfy({ Set($0.keys).isSubset(of: keys) }),
              let data = try? JSONSerialization.data(withJSONObject: fields),
              let decoded = try? JSONDecoder().decode([T].self, from: data)
        else { throw Failure.invalidRule }
        return decoded
    }

    private static func ruleText(_ arguments: [String: Any], _ field: String) throws -> String? {
        guard let value = arguments[field] else { return nil }
        guard let text = value as? String else { throw Failure.invalidArguments }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let limit = field == "name" ? 100 : 300
        guard !trimmed.isEmpty, trimmed.utf16.count <= limit,
              !trimmed.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains)
        else { throw Failure.invalidArguments }
        return trimmed
    }

    /// Used by the route and fixture tests, with no reads or writes outside this snapshot.
    static func transactionResult(name: String, arguments: [String: Any], snapshot: SharedRelayLedger, zone: TimeZone) -> [String: Any] {
        do {
            let request = try Request(name, arguments: arguments, zone: zone)
            guard request.from != nil else { throw Failure.unsupported }
            return response(ledgerResult(request, snapshot: snapshot))
        } catch let failure as Failure {
            return response(["error": failure.message], isError: true)
        } catch {
            return response(["error": "PennyWise couldn’t read these transactions."], isError: true)
        }
    }

    private static func checkScope(_ facade: PennyWiseSharedFacade) throws {
        guard !Task.isCancelled, facade.isCurrentProfileScope,
              PennyWiseSharedFacade.companion.shared.profileId == facade.profileId
        else { throw Failure.inactive }
    }

    private static func ledgerResult(_ request: Request, snapshot: SharedRelayLedger) -> [String: Any] {
        let aliases = Dictionary(snapshot.aliases.map { (Data($0.merchantKey.utf8), $0.alias) }, uniquingKeysWith: { a, _ in a })
        let tagsIncluded = Set(request.tags.compactMap { Tags.shared.key(name: $0) })
        let tagsExcluded = Set(request.excludedTags.compactMap { Tags.shared.key(name: $0) })
        let tagIDs: (Set<String>) -> Set<Int64> = { names in
            Set(snapshot.tags.filter { tag in
                Tags.shared.key(name: tag.tagName).map(names.contains) == true
            }.flatMap { $0.transactionIds.map(\.int64Value) })
        }
        let included = tagIDs(tagsIncluded)
        let excluded = tagIDs(tagsExcluded)
        let categoriesByID = Dictionary(snapshot.categories.map { ($0.id, $0.name) }, uniquingKeysWith: { a, _ in a })
        var excludedCategories = Set(request.excludedCategories.map(key))
        for category in snapshot.categories {
            if let parent = category.parentId,
               let parentName = categoriesByID[parent.int64Value], excludedCategories.contains(key(parentName)) {
                excludedCategories.insert(key(category.name))
            }
        }
        let rows = snapshot.transactions.filter { row in
            guard let from = request.from, let through = request.through,
                  (from...through).contains(row.occurredAtEpochMillis)
            else { return false }
            return (request.account == nil || maskedAccount(row.bankName, row.accountLast4) == request.account)
                && (tagsIncluded.isEmpty || included.contains(row.transactionId))
                && !excluded.contains(row.transactionId)
        }
        var body = request.name == "search_transactions"
            ? search(rows, request: request, aliases: aliases, excludedCategories: excludedCategories)
            : spending(rows, request: request, aliases: aliases, excludedCategories: excludedCategories)
        if !request.tags.isEmpty || !request.excludedTags.isEmpty || !request.excludedCategories.isEmpty {
            body["filters"] = ["tag": request.tags, "exclude_tags": request.excludedTags, "exclude_categories": request.excludedCategories]
        }
        return body
    }

    private static func search(
        _ rows: [SharedRecentTransactionItem], request: Request,
        aliases: [Data: String], excludedCategories: Set<String>
    ) -> [String: Any] {
        let matches = rows.filter { row in
            let category = key(row.category)
            return (request.category == nil || category == request.category.map(key))
                && (request.type == nil || row.transactionType == request.type)
                && !excludedCategories.contains(category)
                && !row.splits.contains { excludedCategories.contains(key($0.category)) }
                && (request.query == nil
                    || key(row.merchantName).contains(request.query ?? "")
                    || key(aliases[aliasKey(row.merchantName)] ?? "").contains(request.query ?? ""))
        }.sorted { a, b in
            switch request.sort {
            case "amount_asc", "amount_desc":
                if a.currency != b.currency { return a.currency < b.currency }
                if a.amountMinor != b.amountMinor { return request.sort == "amount_asc" ? a.amountMinor < b.amountMinor : a.amountMinor > b.amountMinor }
            default:
                if a.occurredAtEpochMillis != b.occurredAtEpochMillis {
                    return request.sort == "date_asc" ? a.occurredAtEpochMillis < b.occurredAtEpochMillis : a.occurredAtEpochMillis > b.occurredAtEpochMillis
                }
            }
            return a.transactionId < b.transactionId
        }
        let page = matches.dropFirst(request.offset).prefix(request.limit ?? 50)
        return [
            "total_matches": matches.count, "offset": request.offset, "shown": page.count,
            "categories": Set(matches.map(\.category)).sorted(),
            "accounts": Set(matches.compactMap { maskedAccount($0.bankName, $0.accountLast4) }).sorted(),
            "transactions": page.map { row in
                var record: [String: Any] = [
                    "id": String(row.transactionId), "date": request.dateTime.string(from: date(row.occurredAtEpochMillis)),
                    "merchant": row.merchantName, "category": row.category, "type": row.transactionType,
                    "amount": money(Decimal(row.amountMinor), row.currency)
                ]
                record["account"] = maskedAccount(row.bankName, row.accountLast4)
                record["alias"] = aliases[aliasKey(row.merchantName)]
                return record
            }
        ]
    }

    private struct GroupKey: Hashable {
        let name: String
        var sub: String?
    }

    private struct Totals {
        var net: [String: Decimal] = [:]
        var currencies: Set<String> = []
        var transactionIDs: Set<Int64> = []

        mutating func add(_ row: SharedRecentTransactionItem, minor: Int64, refund: Bool) {
            net[row.currency, default: 0] += Decimal(minor)
            if !refund {
                currencies.insert(row.currency)
                transactionIDs.insert(row.transactionId)
            }
        }

        var amounts: [[String: String]] {
            currencies.sorted().map { LedgerRelayTools.money(max(0, net[$0, default: 0]), $0) }
        }
    }

    private static func spending(
        _ rows: [SharedRecentTransactionItem], request: Request,
        aliases: [Data: String], excludedCategories: Set<String>
    ) -> [String: Any] {
        let income = request.type == "INCOME"
        let groupedByCategory = request.group == "category" || request.group == "month_category"
        let parts = groupedByCategory || !excludedCategories.isEmpty ? PeriodSpending.shared.categoryRows(rows: rows) : rows
        var grand = Totals()
        var groups: [GroupKey: Totals] = [:]
        for row in parts where !excludedCategories.contains(key(row.category)) {
            let logic = PeriodSpending.shared
            let amount = income ? logic.incomeMinor(row: row) : logic.spendMinor(row: row, includeCardSpend: true)
            guard let value = amount?.int64Value else { continue }
            let refund = logic.isRefund(row: row)
            let day = request.day.string(from: date(row.occurredAtEpochMillis))
            let group: GroupKey = switch request.group {
            case "merchant": GroupKey(name: aliases[aliasKey(row.merchantName)] ?? row.merchantName)
            case "day": GroupKey(name: day)
            case "month": GroupKey(name: String(day.prefix(7)))
            case "month_category": GroupKey(name: String(day.prefix(7)), sub: row.category)
            case "account": GroupKey(name: maskedAccount(row.bankName, row.accountLast4) ?? "Unknown account")
            default: GroupKey(name: row.category)
            }
            groups[group, default: Totals()].add(row, minor: value, refund: refund)
            grand.add(row, minor: value, refund: refund)
        }
        let ranked = groups.filter { !$0.value.transactionIDs.isEmpty }.sorted { a, b in
            let left = a.value.transactionIDs.count
            let right = b.value.transactionIDs.count
            if left != right { return left > right }
            if a.key.name != b.key.name { return a.key.name < b.key.name }
            return (a.key.sub ?? "") < (b.key.sub ?? "")
        }
        return [
            "type": income ? "INCOME" : "EXPENSE", "grand_total": grand.amounts, "total_groups": ranked.count,
            "groups": ranked.prefix(request.limit ?? ranked.count).map { group, total in
                var record: [String: Any] = ["group": group.name, "count": total.transactionIDs.count, "totals": total.amounts]
                record["sub"] = group.sub
                return record
            }
        ]
    }

    private static func budget(_ row: SharedBudgetItem, request: Request) -> [String: Any] {
        let period = row.periodType.lowercased()
        var record: [String: Any] = [
            "id": String(row.id), "name": row.name, "kind": row.groupType.lowercased(),
            "period": period == "custom" ? "one_time" : period,
            "limit": money(Decimal(row.baseLimitMinor), row.currency),
            "effective_limit": money(Decimal(row.limitMinor), row.currency),
            "spent": money(Decimal(row.spentMinor), row.currency),
            "remaining": money(Decimal(row.limitMinor) - Decimal(row.spentMinor), row.currency),
            "rollover": row.rolloverEnabled, "includes_all_spending": row.categoryBreakdowns.isEmpty,
            "categories": row.categoryBreakdowns.map {
                budgetCategory($0, currency: row.currency)
            }
        ]
        if row.startEpochMillis > 0 && row.endEpochMillis > row.startEpochMillis && row.endEpochMillis < Int64.max {
            record["period_start"] = request.day.string(from: date(row.startEpochMillis))
            record["period_end"] = request.day.string(from: date(row.endEpochMillis - 1))
        }
        if row.rolloverMinor != 0 { record["carried_in"] = money(Decimal(row.rolloverMinor), row.currency) }
        if period == "weekly" { record["week_start_day"] = row.repeatAnchor?.int32Value }
        if period == "monthly" { record["month_start_day"] = row.repeatAnchor?.int32Value }
        return record
    }

    static func budgetCategory(_ item: SharedBudgetCategoryBreakdown, currency: String) -> [String: Any] {
        var record: [String: Any] = [
            "name": item.categoryName, "limit": money(Decimal(item.limitMinor), currency),
            "spent": money(Decimal(item.spentMinor), currency)
        ]
        if item.matchType == "INVESTMENT" {
            record["match_type"] = "INVESTMENT"
        }
        return record
    }

    private static func key(_ value: String) -> String { value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
    private static func aliasKey(_ value: String) -> Data { Data(MerchantAliasNames.shared.key(merchant: value).utf8) }
    private static func date(_ millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

    private static func maskedAccount(_ bank: String?, _ number: String?) -> String? {
        let bank = bank?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let number = number == "WALLET" ? nil : number
        let suffix = number.map { String($0.filter { $0.isLetter || $0.isNumber }.suffix(4)) } ?? ""
        if suffix.isEmpty { return bank.isEmpty ? nil : bank }
        return bank.isEmpty ? "••\(suffix)" : "\(bank) ••\(suffix)"
    }

    private static func money(_ minor: Decimal, _ currency: String) -> [String: String] {
        let factor = Decimal(MinorUnits.shared.factor(currency: currency))
        let digits = Int(MinorUnits.shared.digits(currency: currency))
        let amount = NSDecimalNumber(decimal: minor / factor).stringValue
        let fraction = amount.split(separator: ".", omittingEmptySubsequences: false).dropFirst().first?.count
        let text = if let fraction {
            amount + String(repeating: "0", count: max(0, digits - fraction))
        } else {
            amount + "." + String(repeating: "0", count: digits)
        }
        return ["amount": text, "currency": currency]
    }

    private static func response(_ body: [String: Any], isError: Bool = false) -> [String: Any] {
        guard let bytes = try? JSONSerialization.data(withJSONObject: body, options: [.sortedKeys]),
              let text = String(data: bytes, encoding: .utf8)
        else { return ["content": [["type": "text", "text": "{\"error\":\"Couldn’t encode the ledger result.\"}"]], "isError": true] }
        return ["content": [["type": "text", "text": text]], "isError": isError]
    }

    private enum Failure: Error {
        case unsupported, invalidDates, invalidArguments, invalidRule, inactive

        var message: String {
            switch self {
            case .unsupported: "This tool is unavailable on iPhone. The iPhone supports read-only ledger tools."
            case .invalidDates: "Give from and to as YYYY-MM-DD, in chronological order."
            case .invalidArguments: "One or more arguments are unsupported or invalid. Check the tool’s accepted filters."
            case .invalidRule: "The iPhone can preview active rules with supported conditions that set an existing category."
            case .inactive: "The active PennyWise profile changed or the session ended. Start the session again."
            }
        }
    }

    private struct Request {
        let name: String
        let calendar: Calendar
        let day: DateFormatter
        let dateTime: DateFormatter
        var from: Int64?
        var through: Int64?
        var type: String?
        var account: String?
        var category: String?
        var query: String?
        var group = "category"
        var sort = "date_desc"
        var limit: Int?
        var offset = 0
        var tags: [String] = []
        var excludedTags: [String] = []
        var excludedCategories: [String] = []

        init(_ name: String, arguments: [String: Any], zone: TimeZone) throws {
            self.name = name
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = zone
            self.calendar = calendar
            day = Self.formatter("yyyy-MM-dd", calendar: calendar)
            dateTime = Self.formatter("yyyy-MM-dd'T'HH:mm:ss", calendar: calendar)
            let lists = ["list_accounts", "list_categories", "list_subscriptions", "list_budgets", "list_goals", "list_rules"]
            if lists.contains(name) {
                guard arguments.isEmpty else { throw Failure.invalidArguments }
                return
            }
            if name == "preview_rule" { return }
            guard name == "search_transactions" || name == "spending_summary" else { throw Failure.unsupported }
            let search = name == "search_transactions"
            let common: Set<String> = ["from", "to", "tag", "type", "account", "limit", "exclude_categories", "exclude_tags"]
            guard Set(arguments.keys).isSubset(of: common.union(search ? ["query", "category", "sort", "offset"] : ["group_by"])) else {
                throw Failure.invalidArguments
            }
            let start = try Self.parseDay(arguments["from"], formatter: day)
            let end = try Self.parseDay(arguments["to"], formatter: day)
            guard start <= end, let endExclusive = calendar.date(byAdding: .day, value: 1, to: end) else { throw Failure.invalidDates }
            from = Int64(start.timeIntervalSince1970 * 1000)
            through = Int64(endExclusive.timeIntervalSince1970 * 1000) - 1

            account = try Self.string(arguments["account"])
            type = try Self.string(arguments["type"])
            if let type {
                let allowed = search ? ["EXPENSE", "INCOME", "CREDIT", "TRANSFER", "INVESTMENT"] : ["EXPENSE", "INCOME"]
                guard allowed.contains(type) else { throw Failure.invalidArguments }
            }
            tags = try Self.names(arguments["tag"], allowScalar: true)
            excludedTags = try Self.names(arguments["exclude_tags"])
            excludedCategories = try Self.names(arguments["exclude_categories"])
            limit = try Self.integer(arguments["limit"], minimum: 1, maximum: search ? 200 : Int32.max)
            if search {
                category = try Self.string(arguments["category"])
                query = try Self.string(arguments["query"]).map(LedgerRelayTools.key)
                sort = try Self.string(arguments["sort"]) ?? sort
                guard ["date_desc", "date_asc", "amount_desc", "amount_asc"].contains(sort) else { throw Failure.invalidArguments }
                offset = try Self.integer(arguments["offset"], minimum: 0, maximum: Int32.max) ?? 0
            } else {
                group = try Self.string(arguments["group_by"]) ?? group
                guard ["category", "merchant", "month", "day", "account", "month_category"].contains(group) else {
                    throw Failure.invalidArguments
                }
            }
        }

        private static func formatter(_ format: String, calendar: Calendar) -> DateFormatter {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.calendar = calendar
            formatter.timeZone = calendar.timeZone
            formatter.dateFormat = format
            return formatter
        }

        private static func parseDay(_ raw: Any?, formatter: DateFormatter) throws -> Date {
            guard let text = raw as? String, text.utf8.count == 10,
                  let day = formatter.date(from: text), formatter.string(from: day) == text
            else { throw Failure.invalidDates }
            return day
        }

        private static func string(_ raw: Any?) throws -> String? {
            guard let raw else { return nil }
            guard let value = raw as? String else { throw Failure.invalidArguments }
            let text = value.trimmingCharacters(in: .whitespacesAndNewlines.union(.controlCharacters))
            guard !text.isEmpty else { throw Failure.invalidArguments }
            return text
        }

        private static func names(_ raw: Any?, allowScalar: Bool = false) throws -> [String] {
            guard let raw else { return [] }
            if let list = raw as? [Any] { return try list.compactMap { try string($0) } }
            if allowScalar, let value = try string(raw) { return [value] }
            throw Failure.invalidArguments
        }

        private static func integer(_ raw: Any?, minimum: Int32, maximum: Int32) throws -> Int? {
            guard let raw else { return nil }
            guard let number = raw as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                  let value = Int32(exactly: number.doubleValue), value >= minimum, value <= maximum
            else { throw Failure.invalidArguments }
            return Int(value)
        }
    }
}
