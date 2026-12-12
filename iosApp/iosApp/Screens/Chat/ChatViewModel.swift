import Foundation
import Shared
#if canImport(FoundationModels)
import FoundationModels

// The chat's side of Android's LlmRepository on Apple's on-device model. The
// tools mirror Android's PennyWiseTools: lookups answer from the database; an
// add, update or delete only proposes a card (shared ChatAssistant), and
// nothing is written until the user taps its confirm button.

struct ChatLine: Identifiable, Equatable {
    let id = UUID()
    let text: String
    let isUser: Bool
    var sourceIds: [Int64] = []
}

struct LocalChatHistory {
    static let enabledKey = "saveLocalChatHistory"
    private static let maxLines = 100
    private static let maxLineLength = 8_000

    let url: URL

    static var appHistory: Self { forProfile(PennyWiseSharedFacade.companion.shared.profileId) }

    static func forProfile(_ profileID: String) -> Self {
        let folder = URL.applicationSupportDirectory.appendingPathComponent("PrivateChat", isDirectory: true)
        let directory = profileID == LocalLedgerProfile.personalID ? folder : folder.appendingPathComponent(profileID)
        return Self(url: directory.appendingPathComponent("latest.json"))
    }

    private struct Entry: Codable {
        let text: String
        let isUser: Bool
    }

    func read() throws -> [ChatLine] {
        guard FileManager.default.fileExists(atPath: url.path) else { return [] }
        let entries = try JSONDecoder().decode([Entry].self, from: Data(contentsOf: url))
        return entries.suffix(Self.maxLines).map {
            ChatLine(text: $0.text, isUser: $0.isUser)
        }
    }

    func write(_ lines: [ChatLine]) throws {
        guard !lines.isEmpty else { return try clear() }
        var directory = url.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var resources = URLResourceValues()
        resources.isExcludedFromBackup = true
        try directory.setResourceValues(resources)
        // Restored history is display-only. Never persist tool actions or transaction IDs.
        let entries = lines.suffix(Self.maxLines).map {
            Entry(text: String($0.text.prefix(Self.maxLineLength)), isUser: $0.isUser)
        }
        try JSONEncoder().encode(entries).write(to: url, options: [.atomic, .completeFileProtection])
    }

    func clear() throws {
        do {
            try FileManager.default.removeItem(at: url)
        } catch let error as CocoaError where error.code == .fileNoSuchFile {
            return
        }
    }
}

/// What the tools share with the view model during one turn.
final class ChatToolContext: @unchecked Sendable {
    private let lock = NSLock()
    private var _userMessage = ""
    private var _replies: [String] = []
    private var _action: PendingChatAction?
    private var _sourceIds: [Int64] = []

    let currency: String
    let facade: PennyWiseSharedFacade
    init(currency: String, facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.currency = currency
        self.facade = facade
    }

    var userMessage: String { lock.withLock { _userMessage } }

    func startTurn(_ message: String) {
        lock.withLock { _userMessage = message; _replies = []; _action = nil; _sourceIds = [] }
    }

    func record(_ result: ChatToolResult) -> String {
        lock.withLock {
            _replies.append(result.reply)
            if let action = result.action { _action = action }
        }
        return result.reply
    }

    func record(_ reply: String, sources: [SharedRecentTransactionItem] = []) -> String {
        lock.withLock {
            _replies.append(reply)
            var known = Set(_sourceIds)
            for row in sources where _sourceIds.count < 30 {
                if known.insert(row.transactionId).inserted { _sourceIds.append(row.transactionId) }
            }
        }
        return reply
    }

    /// Tool replies of the turn, and the last proposal (a later one replaces an earlier one, as on Android).
    func endTurn() -> (replies: [String], action: PendingChatAction?, sourceIds: [Int64]) {
        lock.withLock { (_replies, _action, _sourceIds) }
    }
}

@available(iOS 26.0, *)
struct AddTransactionTool: Tool {
    let name = "addTransaction"
    let description = "Record a transaction the user is telling you about: money they spent, paid, bought, or received."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "Amount of money as a number, without currency symbol")
        var amount: Double
        @Guide(description: "The shop, service or person the money went to or came from. Never a bank or card.")
        var merchant: String
        @Guide(description: "One of the known category names")
        var category: String
        @Guide(description: "EXPENSE for money spent or paid (the usual case), INCOME only for money received such as salary, refund or cashback", .anyOf(["EXPENSE", "INCOME"]))
        var type: String
        @Guide(description: "The bank, card or cash the user mentioned, or empty if not mentioned")
        var account: String
    }

    func call(arguments: Arguments) async throws -> String {
        context.record(try context.facade.chatProposeAdd(
            amount: arguments.amount, merchant: arguments.merchant, category: arguments.category,
            type: arguments.type, account: arguments.account,
            userMessage: context.userMessage, currency: context.currency
        ))
    }
}

/// deleteTransaction and updateTransaction share their lookup arguments.
@available(iOS 26.0, *)
struct DeleteTransactionTool: Tool {
    let name = "deleteTransaction"
    let description = "Delete a transaction the user recorded earlier, e.g. 'delete the starbucks coffee from yesterday'."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "Merchant, shop or description words the user used to identify it")
        var merchant: String
        @Guide(description: "Amount if the user mentioned one, else 0")
        var amount: Double
        @Guide(description: "How many days ago: 0 for today, 1 for yesterday, -1 if not mentioned")
        var daysAgo: Int
    }

    func call(arguments: Arguments) async throws -> String {
        context.record(try context.facade.chatProposeChange(
            delete: true, words: arguments.merchant, amount: arguments.amount,
            daysAgo: Int32(clamping: arguments.daysAgo), newCategory: "", newMerchant: ""
        ))
    }
}

@available(iOS 26.0, *)
struct UpdateTransactionTool: Tool {
    let name = "updateTransaction"
    let description = "Change the category or merchant name of a transaction the user recorded earlier, e.g. 'the uber yesterday was actually Transportation'."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "Merchant, shop or description words the user used to identify it")
        var merchant: String
        @Guide(description: "Amount if the user mentioned one, else 0")
        var amount: Double
        @Guide(description: "How many days ago: 0 for today, 1 for yesterday, -1 if not mentioned")
        var daysAgo: Int
        @Guide(description: "The new category, or empty to keep it")
        var newCategory: String
        @Guide(description: "The new merchant name, or empty to keep it")
        var newMerchant: String
    }

    func call(arguments: Arguments) async throws -> String {
        context.record(try context.facade.chatProposeChange(
            delete: false, words: arguments.merchant, amount: arguments.amount,
            daysAgo: Int32(clamping: arguments.daysAgo),
            newCategory: arguments.newCategory, newMerchant: arguments.newMerchant
        ))
    }
}

@available(iOS 26.0, *)
struct MonthSummaryTool: Tool {
    let name = "monthSummary"
    let description = "Look up this month's totals: money spent, money received and number of transactions."
    let context: ChatToolContext

    @Generable
    struct Arguments {}

    func call(arguments: Arguments) async throws -> String {
        let facade = context.facade
        let period = SpendingPeriod.month()
        let totals = facade.getPeriodTotals(period: period)
        return context.record(try facade.chatMonthSummary(month: period), sources: totals.spendRows + totals.incomeRows)
    }
}

@available(iOS 26.0, *)
struct SpendingByCategoryTool: Tool {
    let name = "spendingByCategory"
    let description = "Look up how much the user has spent in a category this month."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "One of the known category names")
        var category: String
    }

    func call(arguments: Arguments) async throws -> String {
        let facade = context.facade
        let period = SpendingPeriod.month()
        let rows = ChatSpendingQuery.rows(
            facade: facade, period: period, category: arguments.category, merchant: ""
        )
        return context.record(try facade.chatSpendingByCategory(category: arguments.category, month: period), sources: rows)
    }
}

enum ChatSpendWindow: String {
    case thisWeek, lastWeek, thisMonth, lastMonth, thisYear, lastYear

    var label: String {
        switch self {
        case .thisWeek: return "This week"
        case .lastWeek: return "Last week"
        case .thisMonth: return "This month"
        case .lastMonth: return "Last month"
        case .thisYear: return "This year"
        case .lastYear: return "Last year"
        }
    }

    func period(now: Date = Date(), calendar: Calendar = .current) -> SpendingPeriod {
        let component: Calendar.Component
        switch self {
        case .thisWeek, .lastWeek: component = .weekOfYear
        case .thisMonth, .lastMonth: component = .month
        case .thisYear, .lastYear: component = .year
        }
        guard let current = calendar.dateInterval(of: component, for: now) else {
            return .day(containing: now, calendar: calendar)
        }
        let offset = self == .lastWeek || self == .lastMonth || self == .lastYear
        let interval = offset
            ? calendar.dateInterval(of: component, for: current.start.addingTimeInterval(-1)) ?? current
            : current
        return SpendingPeriod(startEpochMillis: interval.start.epochMillis, endEpochMillis: interval.end.epochMillis)
    }
}

enum ChatSpendingQuery {
    static func rows(
        facade: PennyWiseSharedFacade, period: SpendingPeriod, category: String, merchant: String
    ) -> [SharedRecentTransactionItem] {
        let spent = facade.getPeriodTotals(period: period).spendRows
        let name = category.trimmingCharacters(in: .whitespacesAndNewlines)
        let shop = merchant.trimmingCharacters(in: .whitespacesAndNewlines)
        let sliced = name.isEmpty ? spent : PeriodSpending.shared.categoryRows(rows: spent)
        return sliced.filter { row in
            (name.isEmpty || row.category.caseInsensitiveCompare(name) == .orderedSame) &&
                (shop.isEmpty || row.merchantName.localizedCaseInsensitiveContains(shop))
        }
    }

    static func amount(_ minor: Int64, _ currency: String) -> String {
        "\(currency) \(AmountFormatter.format(minorUnits: minor, currency: currency))"
    }

    static func totals(_ amounts: [CurrencyTotal]) -> String {
        guard !amounts.isEmpty else { return "No matching spending" }
        return amounts.sorted { $0.currency < $1.currency }
            .map { amount($0.amountMinor, $0.currency) }.joined(separator: "; ")
    }

    static func totals(_ rows: [SharedRecentTransactionItem]) -> String {
        totals(MoneyTotals.shared.spendTotals(transactions: rows, includeCardSpend: false))
    }
}

@available(iOS 26.0, *)
struct QuerySpendingTool: Tool {
    let name = "querySpending"
    let description = "Look up spending in a week, month or year, optionally for a merchant or category and grouped by category, merchant, account or weekday."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "Period the user asked for, thisMonth if unspecified", .anyOf(["thisWeek", "lastWeek", "thisMonth", "lastMonth", "thisYear", "lastYear"]))
        var period: String
        @Guide(description: "Exact category name, or empty for all categories")
        var category: String
        @Guide(description: "Merchant name, or empty for all merchants")
        var merchant: String
        @Guide(description: "Breakdown requested by the user, or none", .anyOf(["none", "category", "merchant", "account", "weekday"]))
        var groupBy: String
    }

    func call(arguments: Arguments) async throws -> String {
        let window = ChatSpendWindow(rawValue: arguments.period) ?? .thisMonth
        let rows = ChatSpendingQuery.rows(
            facade: context.facade,
            period: window.period(),
            category: arguments.category,
            merchant: arguments.merchant
        )
        var reply = "\(window.label): \(ChatSpendingQuery.totals(rows))."
        let grouping = AnalyticsGrouping.allCases.first { $0.rawValue.lowercased() == arguments.groupBy }
        if let grouping, grouping != .tag {
            let groups = grouping.breakdown(rows: rows, filter: .expense)
            if !groups.isEmpty {
                let lines = groups.prefix(8).map { group in
                    "\(group.title): \(ChatSpendingQuery.totals(group.totals))"
                }
                reply += "\n" + lines.joined(separator: "\n")
                if groups.count > lines.count { reply += "\n\(groups.count - lines.count) other groups." }
            }
        }
        return context.record(reply, sources: rows)
    }
}

@available(iOS 26.0, *)
struct CompareSpendingTool: Tool {
    let name = "compareSpending"
    let description = "Compare spending between two calendar periods, including by a named category or merchant."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "First period", .anyOf(["thisWeek", "lastWeek", "thisMonth", "lastMonth", "thisYear", "lastYear"]))
        var first: String
        @Guide(description: "Second period", .anyOf(["thisWeek", "lastWeek", "thisMonth", "lastMonth", "thisYear", "lastYear"]))
        var second: String
        @Guide(description: "Exact category name, or empty for all categories")
        var category: String
        @Guide(description: "Merchant name, or empty for all merchants")
        var merchant: String
    }

    func call(arguments: Arguments) async throws -> String {
        let facade = context.facade
        let first = ChatSpendWindow(rawValue: arguments.first) ?? .thisMonth
        let second = ChatSpendWindow(rawValue: arguments.second) ?? .lastMonth
        let now = Date()
        let left = ChatSpendingQuery.rows(facade: facade, period: first.period(now: now), category: arguments.category, merchant: arguments.merchant)
        let right = ChatSpendingQuery.rows(facade: facade, period: second.period(now: now), category: arguments.category, merchant: arguments.merchant)
        let reply = "\(first.label): \(ChatSpendingQuery.totals(left)).\n\(second.label): \(ChatSpendingQuery.totals(right))."
        // Share the source limit across both sides so a busy first period cannot hide the second.
        return context.record(reply, sources: Array(left.prefix(15)) + Array(right.prefix(15)))
    }
}

@available(iOS 26.0, *)
struct PlanningStatusTool: Tool {
    let name = "planningStatus"
    let description = "Look up current budgets, open savings goals, or bills due within the next 30 days."
    let context: ChatToolContext

    @Generable
    struct Arguments {
        @Guide(description: "Which kind of plan to look up", .anyOf(["budgets", "goals", "bills"]))
        var kind: String
    }

    func call(arguments: Arguments) async throws -> String {
        let facade = context.facade
        let amount = ChatSpendingQuery.amount
        let plans: [String]
        switch arguments.kind {
        case "goals":
            plans = facade.getGoals().filter { !$0.isArchived }.map {
                "\($0.name): \(amount($0.savedMinor, $0.currency)) saved toward \(amount($0.targetMinor, $0.currency))"
            }
        case "bills":
            let due = UpcomingBills.companion.from(subscriptions: facade.getAllSubscriptions(), window: .days(30))
            plans = due.bills.map { bill in
                let date = Date(epochMillis: bill.dueEpochMillis).formatted(date: .abbreviated, time: .omitted)
                return "\(bill.merchantName): \(amount(bill.amountMinor, bill.currency)), \(bill.isOverdue ? "overdue" : "due") \(date)"
            }
        default:
            let now = Date().epochMillis
            plans = facade.getAllBudgets().filter { budget in
                budget.isActive && budget.startEpochMillis <= now && budget.endEpochMillis > now
            }.map {
                "\($0.name): \(amount($0.spentMinor, $0.currency)) used out of \(amount($0.limitMinor, $0.currency))"
            }
        }
        var reply = plans.isEmpty ? "No active \(arguments.kind) found." : plans.prefix(8).joined(separator: "\n")
        if plans.count > 8 { reply += "\n\(plans.count - 8) other items." }
        return context.record(reply)
    }
}

@available(iOS 26.0, *)
@MainActor
final class ChatViewModel: ObservableObject {
    @Published private(set) var lines: [ChatLine] = [] {
        didSet { saveHistory() }
    }
    /// The reply as it streams in; nil between turns.
    @Published private(set) var streaming: String?
    @Published private(set) var pending: PendingChatAction?
    @Published private(set) var isConfirming = false
    @Published var error: String?
    @Published private(set) var remembersChat: Bool

    private var session: LanguageModelSession?
    private var context: ChatToolContext
    /// Everything the session holds, for the token budget.
    private var contextTexts: [String] = []
    private let facade: PennyWiseSharedFacade
    private let history: LocalChatHistory
    private let historyKey: String

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.facade = facade
        history = LocalChatHistory.forProfile(facade.profileId)
        historyKey = LocalProfilePreferences.key(LocalChatHistory.enabledKey, profileId: facade.profileId)
        context = ChatToolContext(currency: "INR", facade: facade)
        remembersChat = UserDefaults.standard.bool(forKey: historyKey)
        if remembersChat {
            do {
                lines = try history.read()
            } catch {
                self.error = String(localized: "Saved chat history couldn’t be opened.")
            }
        }
    }

    /// What happened to the last card, told to the model with the next message: the
    /// session can't hear button taps, and "did that save?" must get the right answer.
    private var cardOutcome: String?

    var isResponding: Bool { streaming != nil }
    /// Sending, New chat and Cancel wait while a card's write is in flight.
    var isBusy: Bool { isResponding || isConfirming }

    func send(_ raw: String) {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !isBusy else { return }
        // A new message supersedes a card still waiting; the model hears it was left.
        if pending != nil { cancel() }
        error = nil
        streaming = "" // busy from the tap on: a second tap can't start a second turn

        Task {
            do {
                let session = try await sessionForTurn()
                let prompt = cardOutcome.map { "(\($0))\n\(text)" } ?? text
                let contextSize = SystemLanguageModel.default.contextSize
                guard ChatPrompt.shared.fitsBudget(context: contextTexts, nextMessage: prompt, contextSize: Int32(clamping: contextSize)) else {
                    streaming = nil
                    error = Self.chatFull
                    return
                }
                cardOutcome = nil
                lines.append(ChatLine(text: text, isUser: true))
                context.startTurn(text)
                for try await snapshot in session.streamResponse(to: prompt) {
                    streaming = snapshot.content
                }
                finishTurn(prompt: prompt)
            } catch {
                streaming = nil
                self.error = Self.message(for: error)
            }
        }
    }

    private func finishTurn(prompt: String) {
        let (replies, action, sourceIds) = context.endTurn()
        var reply = (streaming ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if let note = ChatAssistant.companion.nothingChangedNote(reply: reply, proposedSomething: action != nil) {
            reply += reply.isEmpty ? note : "\n\(note)"
        }
        streaming = nil
        if !reply.isEmpty { lines.append(ChatLine(text: reply, isUser: false, sourceIds: sourceIds)) }
        pending = action
        contextTexts += [prompt, reply] + replies
    }

    /// A new chat gets fresh instructions: today's date, this month, the user's lists (#959).
    private func sessionForTurn() async throws -> LanguageModelSession {
        if let session { return session }
        let currency = UserDefaults.standard.string(forKey: "displayCurrency") ?? "INR"
        let facade = self.facade
        let coreInstructions = try await Task.detached { try facade.chatSystemPrompt(month: SpendingPeriod.month()) }.value
        let instructions = coreInstructions + """

        For spending in a different period, at a merchant, or grouped by category, merchant, account or weekday, call querySpending. Call compareSpending for comparisons and planningStatus for budgets, due bills, and goals. Quote tool currencies separately and never compare money across currencies.
        """
        let context = ChatToolContext(currency: currency, facade: facade)
        let tools: [any Tool] = [
            AddTransactionTool(context: context),
            SpendingByCategoryTool(context: context),
            MonthSummaryTool(context: context),
            QuerySpendingTool(context: context),
            CompareSpendingTool(context: context),
            PlanningStatusTool(context: context),
            UpdateTransactionTool(context: context),
            DeleteTransactionTool(context: context),
        ]
        let session = LanguageModelSession(tools: tools, instructions: instructions)
        self.context = context
        self.session = session
        contextTexts = [instructions]
        return session
    }

    func sources(for line: ChatLine) -> [SharedRecentTransactionItem] {
        line.sourceIds.compactMap { facade.getTransactionById(transactionId: $0) }
    }

    func confirm() {
        guard let action = pending, !isBusy else { return }
        isConfirming = true
        let facade = self.facade
        Task {
            defer { isConfirming = false }
            do {
                let failure = try await Task.detached { try facade.chatConfirm(action: action) }.value
                pending = nil
                let line = failure.map { "Nothing changed: \($0)." } ?? Self.done(action)
                lines.append(ChatLine(text: line, isUser: false))
                cardOutcome = "The user tapped the card's button. \(line)"
            } catch {
                self.error = String(localized: "Couldn't apply that: \(error.localizedDescription)")
            }
        }
    }

    func cancel() {
        guard pending != nil, !isConfirming else { return }
        pending = nil
        lines.append(ChatLine(text: "Cancelled. Nothing changed.", isUser: false))
        cardOutcome = "The user cancelled the card. Nothing was changed."
    }

    func clear() {
        guard !isBusy else { return }
        session = nil
        lines = []
        pending = nil
        error = nil
        contextTexts = []
        cardOutcome = nil
        if remembersChat { saveHistory() }
    }

    func setRemembersChat(_ value: Bool) {
        guard facade.isCurrentProfileScope else { return }
        if !value {
            do {
                try history.clear()
            } catch {
                self.error = String(localized: "Saved chat history couldn’t be deleted.")
                return
            }
        }
        UserDefaults.standard.set(value, forKey: historyKey)
        remembersChat = value
        if value { saveHistory() }
    }

    private func saveHistory() {
        guard remembersChat, facade.isCurrentProfileScope else { return }
        do {
            try history.write(lines)
        } catch {
            self.error = String(localized: "Chat history couldn’t be saved on this device.")
        }
    }

    /// "Added ₹120 at Starbucks (Food & Dining)." Each amount in its own currency.
    private static func done(_ action: PendingChatAction) -> String {
        func money(_ minor: Int64, _ currency: String) -> String {
            CurrencyFormatter.format(amountMinor: minor, currencyCode: currency)
        }
        switch action {
        case let add as PendingChatAction.Add:
            let d = add.draft
            return "Added \(money(d.amountMinor, d.currency)) \(d.type.name == "INCOME" ? "from" : "at") \(d.merchant) (\(d.category))."
        case let delete as PendingChatAction.Delete:
            let t = delete.transaction
            return "Deleted \(money(t.amountMinor, t.currency)) at \(t.merchantName)."
        case let update as PendingChatAction.Update:
            let t = update.transaction
            return "Updated \(money(t.amountMinor, t.currency)) at \(update.newMerchant ?? t.merchantName)"
                + (update.newCategory.map { " → \($0)" } ?? "") + "."
        default:
            return "Done."
        }
    }

    static var chatFull: String { String(localized: "Chat is full. Start a new chat to keep going.") }

    private static func message(for error: Error) -> String {
        if #available(iOS 27.0, *), let e = error as? LanguageModelError {
            if case .contextSizeExceeded = e { return chatFull }
            if case .guardrailViolation = e { return String(localized: "I can't help with that one.") }
        }
        if let e = error as? LanguageModelSession.GenerationError {
            switch e {
            case .exceededContextWindowSize: return chatFull
            case .guardrailViolation, .refusal: return String(localized: "I can't help with that one.")
            case .unsupportedLanguageOrLocale: return String(localized: "PennyWise AI doesn't support this language yet.")
            case .assetsUnavailable: return String(localized: "Apple Intelligence is still getting ready. Try again in a few minutes.")
            default: break
            }
        }
        return String(localized: "PennyWise AI couldn't answer that. Try again.")
    }

    #if DEBUG
    /// UI tests on a simulator without Apple Intelligence: shows a card from the
    /// real shared proposal path, as if the model had called addTransaction.
    func debugPropose(_ text: String, amount: Double, merchant: String) {
        lines.append(ChatLine(text: text, isUser: true))
        let result = try? facade.chatProposeAdd(
            amount: amount, merchant: merchant, category: "", type: "EXPENSE", account: "",
            userMessage: text, currency: UserDefaults.standard.string(forKey: "displayCurrency") ?? "INR"
        )
        lines.append(ChatLine(text: "Here's what I'll add. Check the card below.", isUser: false))
        pending = result?.action
    }

    func debugProposeDelete(_ text: String, words: String) {
        lines.append(ChatLine(text: text, isUser: true))
        let result = try? facade.chatProposeChange(delete: true, words: words, amount: 0, daysAgo: -1, newCategory: "", newMerchant: "")
        lines.append(ChatLine(text: result?.action == nil ? (result?.reply ?? "") : "Delete this one? Confirm below.", isUser: false))
        pending = result?.action
    }

    func debugMonthSummary(_ text: String) {
        lines.append(ChatLine(text: text, isUser: true))
        lines.append(ChatLine(text: (try? facade.chatMonthSummary(month: SpendingPeriod.month())) ?? "", isUser: false))
    }

    func debugAnswer(_ text: String, category: String) {
        lines.append(ChatLine(text: text, isUser: true))
        let period = SpendingPeriod.month()
        let rows = ChatSpendingQuery.rows(facade: facade, period: period, category: category, merchant: "")
        let reply = (try? facade.chatSpendingByCategory(category: category, month: period)) ?? ""
        let ids = rows.prefix(30).map(\.transactionId)
        lines.append(ChatLine(text: reply, isUser: false, sourceIds: ids))
    }
    #endif
}
#endif
