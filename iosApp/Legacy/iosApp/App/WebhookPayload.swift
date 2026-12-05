import CryptoKit
import Foundation
import Shared

enum WebhookSection: String, Codable, CaseIterable, Identifiable, Sendable {
    case summary, transactions, budgets, accounts, subscriptions
    var id: Self { self }

    var label: String {
        switch self {
        case .summary: String(localized: "Spending Summary")
        case .transactions: String(localized: "Transactions")
        case .budgets: String(localized: "Budgets")
        case .accounts: String(localized: "Accounts")
        case .subscriptions: String(localized: "Subscriptions")
        }
    }
}

enum WebhookRange: String, Codable, CaseIterable, Identifiable, Sendable {
    case incremental = "since_last_success"
    case today
    case currentWeek = "current_week"
    case currentMonth = "current_month"
    case previousMonth = "previous_month"
    case last30Days = "last_30_days"
    case custom

    var id: Self { self }
    var label: String {
        switch self {
        case .incremental: String(localized: "Since Last Successful Sync")
        case .today: String(localized: "Today")
        case .currentWeek: String(localized: "This Week")
        case .currentMonth: String(localized: "This Month")
        case .previousMonth: String(localized: "Last Month")
        case .last30Days: String(localized: "Last 30 Days")
        case .custom: String(localized: "Custom Dates")
        }
    }

    func dates(now: Date, calendar: Calendar, from: Date, through: Date, lastSuccess: Date?) -> (Date, Date) {
        let startToday = calendar.startOfDay(for: now)
        switch self {
        case .incremental:
            return (lastSuccess.flatMap { $0 <= now ? $0 : nil } ?? .distantPast, now)
        case .today:
            return (startToday, now)
        case .currentWeek:
            var week = calendar
            week.firstWeekday = 2
            return (week.dateInterval(of: .weekOfYear, for: now)?.start ?? startToday, now)
        case .currentMonth:
            return (calendar.dateInterval(of: .month, for: now)?.start ?? startToday, now)
        case .previousMonth:
            let current = calendar.dateInterval(of: .month, for: now)?.start ?? startToday
            return (calendar.date(byAdding: .month, value: -1, to: current) ?? current, current.addingTimeInterval(-0.001))
        case .last30Days:
            return (calendar.date(byAdding: .day, value: -29, to: startToday) ?? startToday, now)
        case .custom:
            let end = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: through)) ?? through
            return (calendar.startOfDay(for: from), min(end.addingTimeInterval(-0.001), now))
        }
    }
}

struct WebhookDestination: Identifiable, Codable, Equatable, Sendable {
    let id: UUID
    var name: String
    var endpoint: URL
    var currency: String
    var sections: Set<WebhookSection>
    var range: WebhookRange
    var customStart: Date
    var customEnd: Date
    var automaticHours: Int?

    static func validatedURL(_ text: String) -> URL? {
        let input = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard input.utf8.count <= 2_048, !input.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              let url = URL(string: input), url.user == nil, url.password == nil,
              url.fragment == nil, let host = url.host?.lowercased(), !host.isEmpty else { return nil }
        if url.scheme?.lowercased() == "https" { return url }
        #if DEBUG
        if url.scheme == "http", ["localhost", "127.0.0.1", "::1", "[::1]"].contains(host) { return url }
        #endif
        return nil
    }

    var isValid: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && name.utf8.count <= 80 &&
            Self.validatedURL(endpoint.absoluteString) == endpoint &&
            currency.utf8.count == 3 && currency.utf8.allSatisfy { (65...90).contains($0) } &&
            !sections.isEmpty && (range != .custom || customStart <= customEnd) &&
            (automaticHours.map { (1...24).contains($0) } ?? true)
    }
}

struct WebhookHeaderValue: Identifiable, Codable, Equatable, Sendable {
    var id = UUID()
    var name = ""
    var value = ""

    var isValid: Bool {
        let blocked: Set<String> = ["host", "content-type", "content-length", "transfer-encoding", "connection", "cookie",
                                    "expect", "proxy-authorization", "upgrade"]
        return !name.isEmpty && name.utf8.count <= 55 && name.utf8.allSatisfy {
            (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
        } && !blocked.contains(name.lowercased()) && !value.isEmpty &&
            value.utf8.count <= 2_048 && value.utf8.allSatisfy { (32...126).contains($0) }
    }

    static func validate(_ rows: [Self]) -> Bool {
        rows.count <= 8 && rows.allSatisfy(\.isValid) && Set(rows.map { $0.name.lowercased() }).count == rows.count
    }
}

enum WebhookPayloadFailure: Error, Equatable {
    case overLimit
}

enum WebhookJSON: Encodable, Sendable {
    case string(String), number(Int), boolean(Bool), list([Self]), object([String: Self])

    func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case let .string(value): try container.encode(value)
        case let .number(value): try container.encode(value)
        case let .boolean(value): try container.encode(value)
        case let .list(value): try container.encode(value)
        case let .object(value): try container.encode(value)
        }
    }
}

struct WebhookPayloadPlan {
    typealias Record = [String: WebhookJSON]
    struct Transaction {
        let id: String
        let record: Record
        // nil denotes a deletion. The server must apply these events idempotently.
        let fingerprint: String?
    }
    struct Batch {
        let body: Data
        let transactions: [Transaction]
    }
    private struct Page {
        var transactions: [Transaction] = []
        var snapshots: [WebhookSection: [Record]] = [:]
        var summary: Record?
    }

    let batches: [Batch]
    private static let snapshotSections: [WebhookSection] = [.budgets, .accounts, .subscriptions]
    private static let byteLimit = 1024 * 1024
    private static let rowLimit = 250

    static func make(
        destination: WebhookDestination, ledger: SharedWebhookLedger?, previous: [String: String],
        dateRange: (Date, Date), now: Date, test: Bool, appVersion: String, replayingRetainedRows: Bool = false
    ) throws -> Self {
        let formatter = localDateFormatter()
        let nowText = formatter.string(from: now)
        let currency = destination.currency
        let batchID = UUID().uuidString.lowercased()
        var transactions: [Transaction] = []
        var summary: Record?
        var snapshots: [WebhookSection: [Record]] = [:]
        let sections = destination.sections
        if test {
            if sections.contains(.summary) {
                summary = ["total_income": .string("120"), "total_expense": .string("25"),
                           "net_amount": .string("95"), "currency": .string(currency), "categories": .list([])]
            }
            if sections.contains(.transactions) {
                let record: Record = [
                    "id": .string("test_txn_1"), "action": .string("upsert"), "amount": .string("25"),
                    "currency": .string(currency), "merchant": .string("Sample Store"), "category": .string("Food"),
                    "transaction_type": .string("EXPENSE"), "date_time": .string(nowText), "updated_at": .string(nowText)
                ]
                transactions = [Transaction(id: "test_txn_1", record: record, fingerprint: nil)]
            }
            for section in snapshotSections where sections.contains(section) {
                snapshots[section] = [sample(section, currency: currency, timestamp: nowText)]
            }
        } else if let ledger {
            if sections.contains(.transactions) {
                let live = Set(ledger.liveTransactionIds.map { "txn_\($0.int64Value)" })
                transactions += previous.keys.sorted().filter { !live.contains($0) }.map { id in
                    Transaction(id: id, record: ["id": .string(id), "action": .string("delete"), "updated_at": .string(nowText)],
                                fingerprint: nil)
                }
                for row in ledger.transactions.sorted(by: { $0.item.transactionId < $1.item.transactionId }) {
                    let id = "txn_\(row.item.transactionId)"
                    let record = transaction(row, id: id, formatter: formatter)
                    let hash = try fingerprint(record)
                    if destination.range != .incremental || replayingRetainedRows || previous[id] != hash {
                        transactions.append(Transaction(id: id, record: record, fingerprint: hash))
                    }
                }
            }
            if sections.contains(.summary) {
                let rows = ledger.transactions.map(\.item).filter {
                    $0.occurredAtEpochMillis >= dateRange.0.epochMillis && $0.occurredAtEpochMillis <= dateRange.1.epochMillis
                }
                summary = spendingSummary(rows, currency: currency)
            }
            if sections.contains(.budgets) {
                snapshots[.budgets] = ledger.budgets.map { budget in
                    let categories = budget.categoryBreakdowns.map {
                        WebhookJSON.object(["category": .string($0.categoryName), "limit": .string(amount($0.limitMinor, currency))])
                    }
                    return ["id": .string("budget_\(budget.id)"), "name": .string(budget.name),
                            "amount": .string(amount(budget.baseLimitMinor, currency)), "currency": .string(currency),
                            "period_type": .string(budget.periodType.uppercased()), "budget_type": .string(budget.groupType),
                            "start_date": .string(day(budget.startEpochMillis)), "end_date": .string(day(max(budget.startEpochMillis, budget.endEpochMillis - 1))),
                            "spending": .string(amount(budget.spentMinor, currency)), "categories": .list(categories)]
                }
            }
            if sections.contains(.accounts) {
                snapshots[.accounts] = ledger.accounts.map { account in
                    let identifier = Data("\(account.bankName)\u{0}\(account.accountLast4)".utf8)
                    return ["id": .string("account_\(digest(identifier))"), "bank_name": .string(account.bankName),
                            "account_last4": .string(account.accountLast4 == "WALLET" ? "WALLET" : String(account.accountLast4.suffix(4))),
                            "balance": .string(amount(account.balanceMinor, currency)),
                            "currency": .string(currency), "is_credit_card": .boolean(account.isCreditCard),
                            "is_wallet": .boolean(account.accountLast4 == "WALLET"), "is_loan": .boolean(account.accountType == "LOAN"),
                            "timestamp": .string(formatter.string(from: Date(epochMillis: account.lastUpdatedEpochMillis)))]
                }
            }
            if sections.contains(.subscriptions) {
                snapshots[.subscriptions] = ledger.subscriptions.map { item in
                    var record: Record = [
                        "id": .string("subscription_\(item.id)"), "merchant": .string(item.merchantName),
                        "amount": .string(amount(item.amountMinor, currency)), "currency": .string(currency), "state": .string(item.state)
                    ]
                    if let category = item.category { record["category"] = .string(category) }
                    if let cadence = item.billingCadence { record["billing_cycle"] = .string(cadence.capitalized) }
                    if let payment = item.nextPaymentEpochMillis { record["next_payment_date"] = .string(day(payment.int64Value)) }
                    if let paid = item.lastPaidAtEpochMillis { record["last_paid_date"] = .string(formatter.string(from: Date(epochMillis: paid.int64Value))) }
                    return record
                }
            }
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        func body(_ page: Page, index: Int, count: Int) throws -> Data {
            let request: Record = [
                "range": .string(test ? "test" : destination.range.rawValue), "currency": .string(currency),
                "start": .string(formatter.string(from: dateRange.0)), "end": .string(formatter.string(from: dateRange.1)),
                "data_types": .list(sections.sorted { $0.rawValue < $1.rawValue }.map { .string($0.rawValue) })
            ]
            var envelope: Record = [
                "schema_version": .string("1.0"), "generated_at": .string(nowText),
                "app": .object(["name": .string("PennyWise"), "version": .string(appVersion)]),
                "profile": .object(["id": .string(destination.id.uuidString.lowercased()), "name": .string(destination.name)]),
                "request": .object(request), "batch": .object(["id": .string(batchID), "index": .number(index), "count": .number(count)]),
                "transactions": .list(page.transactions.map { .object($0.record) })
            ]
            if let summary = page.summary { envelope["summary"] = .object(summary) }
            for section in snapshotSections { envelope[section.rawValue] = .list(page.snapshots[section, default: []].map { .object($0) }) }
            return try encoder.encode(WebhookJSON.object(envelope))
        }
        let count = ([transactions.count] + snapshots.values.map(\.count)).max() ?? 0
        func slice<T>(_ rows: [T], offset: Int) -> [T] {
            Array(rows.dropFirst(offset).prefix(rowLimit))
        }
        let initial: [Page] = stride(from: 0, to: max(1, count), by: rowLimit).map { offset in
            Page(
                transactions: slice(transactions, offset: offset),
                snapshots: snapshots.mapValues { slice($0, offset: offset) },
                summary: offset == 0 ? summary : nil
            )
        }
        func withinSize(_ page: Page) throws -> [Page] {
            if try body(page, index: Int(Int32.max), count: Int(Int32.max)).count <= byteLimit { return [page] }
            let items = page.transactions.count + page.snapshots.values.reduce(0) { $0 + $1.count } + (page.summary == nil ? 0 : 1)
            guard items > 1 else { throw WebhookPayloadFailure.overLimit }
            var left = Page(summary: page.summary)
            var right = Page()
            var capacity = items / 2 - (page.summary == nil ? 0 : 1)
            left.transactions = Array(page.transactions.prefix(capacity))
            right.transactions = Array(page.transactions.dropFirst(capacity))
            capacity -= left.transactions.count
            for section in snapshotSections {
                let rows = page.snapshots[section, default: []]
                let take = min(capacity, rows.count)
                left.snapshots[section] = Array(rows.prefix(take))
                right.snapshots[section] = Array(rows.dropFirst(take))
                capacity -= take
            }
            return try withinSize(left) + withinSize(right)
        }
        let pages = try initial.flatMap(withinSize)
        return try Self(batches: pages.enumerated().map { index, page in
            Batch(body: try body(page, index: index + 1, count: pages.count), transactions: page.transactions)
        })
    }

    private static func transaction(_ row: SharedWebhookTransaction, id: String, formatter: DateFormatter) -> Record {
        let item = row.item
        var record: Record = [
            "id": .string(id), "action": .string("upsert"), "amount": .string(amount(item.amountMinor, item.currency)),
            "currency": .string(item.currency), "merchant": .string(item.merchantName), "category": .string(item.category),
            "transaction_type": .string(item.transactionType),
            "date_time": .string(formatter.string(from: Date(epochMillis: item.occurredAtEpochMillis))),
            "updated_at": .string(formatter.string(from: Date(epochMillis: row.updatedAtEpochMillis)))
        ]
        if let bank = item.bankName { record["bank_name"] = .string(bank) }
        if let suffix = item.accountLast4, !suffix.isEmpty {
            record["account_last4"] = .string(suffix == "WALLET" ? "WALLET" : String(suffix.suffix(4)))
        }
        return record
    }

    private static func spendingSummary(_ rows: [SharedRecentTransactionItem], currency: String) -> Record {
        let income = rows.reduce(Decimal.zero) { $0 + Decimal(PeriodSpending.shared.incomeMinor(row: $1)?.int64Value ?? 0) }
        var groups: [String: (Decimal, Int)] = [:]
        for row in PeriodSpending.shared.categoryRows(rows: rows) {
            if let minor = PeriodSpending.shared.spendMinor(row: row, includeCardSpend: false)?.int64Value {
                let previous = groups[row.category, default: (0, 0)]
                groups[row.category] = (previous.0 + Decimal(minor), previous.1 + 1)
            }
        }
        let expense = groups.values.reduce(Decimal.zero) { $0 + $1.0 }
        let categories = groups.keys.sorted().map { category -> WebhookJSON in
            let (value, count) = groups[category] ?? (0, 0)
            return .object(["category": .string(category), "transaction_count": .number(count), "amount": .string(amount(value, currency))])
        }
        return ["total_income": .string(amount(income, currency)), "total_expense": .string(amount(expense, currency)),
                "net_amount": .string(amount(income - expense, currency)), "currency": .string(currency), "categories": .list(categories)]
    }

    private static func sample(_ section: WebhookSection, currency: String, timestamp: String) -> Record {
        switch section {
        case .budgets:
            return ["id": .string("test_budget_1"), "name": .string("Sample budget"), "amount": .string("100"),
                    "currency": .string(currency), "period_type": .string("MONTHLY"), "budget_type": .string("LIMIT"),
                    "start_date": .string(String(timestamp.prefix(10))), "end_date": .string(String(timestamp.prefix(10))),
                    "spending": .string("25"), "categories": .list([])]
        case .accounts:
            return ["id": .string("test_account_1"), "bank_name": .string("Sample Bank"), "account_last4": .string("0000"),
                    "balance": .string("100"), "currency": .string(currency), "is_credit_card": .boolean(false),
                    "is_wallet": .boolean(false), "is_loan": .boolean(false), "timestamp": .string(timestamp)]
        case .subscriptions:
            return ["id": .string("test_subscription_1"), "merchant": .string("Sample Subscription"), "amount": .string("10"),
                    "currency": .string(currency), "state": .string("ACTIVE"), "next_payment_date": .string(String(timestamp.prefix(10)))]
        default:
            return [:]
        }
    }

    private static func localDateFormatter(_ format: String = "yyyy-MM-dd'T'HH:mm:ss.SSS") -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.dateFormat = format
        return formatter
    }

    private static func day(_ epochMillis: Int64) -> String {
        localDateFormatter("yyyy-MM-dd").string(from: Date(epochMillis: epochMillis))
    }

    private static func amount(_ minor: Int64, _ currency: String) -> String { amount(Decimal(minor), currency) }

    private static func amount(_ minor: Decimal, _ currency: String) -> String {
        NSDecimalNumber(decimal: minor / Decimal(MinorUnits.shared.factor(currency: currency))).stringValue
    }

    private static func fingerprint(_ record: Record) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try digest(encoder.encode(record))
    }

    private static func digest(_ data: Data) -> String { Data(SHA256.hash(data: data)).base64EncodedString() }
}
