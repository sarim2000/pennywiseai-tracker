import Shared
import SwiftUI

struct SpendingChallenge: Codable, Identifiable, Equatable, Sendable {
    enum Kind: String, Codable, CaseIterable, Identifiable, Sendable {
        case noSpendDays, categoryWeek

        var id: Self { self }
        var title: LocalizedStringKey {
            switch self {
            case .noSpendDays: "Three No-spend Days"
            case .categoryWeek: "Seven Days Without a Category"
            }
        }
    }

    struct Day: Identifiable {
        enum Status: Equatable { case clean, spent, pending, future }
        let date: Date
        let status: Status
        let expenses: [SharedRecentTransactionItem]
        var id: Date { date }
    }

    let id: UUID
    let kind: Kind
    let categoryId: Int64?
    let categoryName: String?
    let start: Date
    let timeZone: String

    init(kind: Kind, category: SharedCategoryItem? = nil, now: Date = .now, timeZone: TimeZone = .current) {
        id = UUID()
        self.kind = kind
        categoryId = kind == .categoryWeek ? category?.id : nil
        categoryName = kind == .categoryWeek ? category?.name : nil
        self.timeZone = timeZone.identifier
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        start = calendar.startOfDay(for: now)
    }

    var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: timeZone) ?? .gmt
        return calendar
    }

    var target: Int { kind == .noSpendDays ? 3 : 7 }

    var period: SpendingPeriod {
        let end = calendar.date(byAdding: .day, value: 7, to: start).map { calendar.startOfDay(for: $0) } ?? start
        return SpendingPeriod(startEpochMillis: start.epochMillis, endEpochMillis: end.epochMillis)
    }

    var settlesAt: Date {
        calendar.date(byAdding: .day, value: 1, to: period.end) ?? period.end
    }

    func score(rows: [SharedRecentTransactionItem], category currentCategory: String?, now: Date) -> [Day] {
        let calendar = calendar
        let today = calendar.startOfDay(for: now)
        let settledBefore = calendar.date(byAdding: .day, value: -1, to: today) ?? today
        let category = currentCategory ?? categoryName
        let window = period
        let expenses = rows.filter {
            guard window.contains(epochMillis: $0.occurredAtEpochMillis),
                  !$0.excludedFromAnalytics, $0.amountMinor > 0,
                  ["EXPENSE", "CREDIT"].contains($0.transactionType) else { return false }
            if kind == .noSpendDays { return true }
            guard let category else { return false }
            if $0.splits.isEmpty { return $0.category == category }
            return $0.splits.contains { $0.category == category && $0.amountMinor > 0 }
        }
        let byDate = Dictionary(grouping: expenses) {
            calendar.startOfDay(for: Date(epochMillis: $0.occurredAtEpochMillis))
        }
        return (0..<7).compactMap { day -> Day? in
            guard let next = calendar.date(byAdding: .day, value: day, to: start) else { return nil }
            let date = calendar.startOfDay(for: next)
            let hits = byDate[date] ?? []
            if date > today { return Day(date: date, status: .future, expenses: []) }
            if !hits.isEmpty { return Day(date: date, status: .spent, expenses: hits) }
            return Day(date: date, status: date < settledBefore ? .clean : .pending, expenses: [])
        }
    }
}

struct SpendingChallengeArchive: Codable {
    static let storageKey = "spendingChallengesV1"

    struct Result: Codable, Identifiable {
        let challenge: SpendingChallenge
        let cleanDays: Int
        var id: UUID { challenge.id }
        var won: Bool { cleanDays >= challenge.target }
    }

    var active: SpendingChallenge?
    var history: [Result] = []

    static func read(_ data: Data) -> Self {
        (try? JSONDecoder().decode(Self.self, from: data)) ?? Self()
    }

    mutating func finish(_ run: SpendingChallenge, days: [SpendingChallenge.Day], now: Date) {
        guard active?.id == run.id, days.count == 7,
              now >= run.settlesAt,
              days.allSatisfy({ $0.status == .spent || $0.status == .clean }) else { return }
        let result = Result(challenge: run, cleanDays: days.count { $0.status == .clean })
        history = Array(([result] + history).prefix(10))
        active = nil
    }
}

struct SpendingChallengesScreen: View {
    @AppStorage private var stored: Data
    @Environment(\.scenePhase) private var scenePhase
    @State private var kind = SpendingChallenge.Kind.noSpendDays
    @State private var categoryId: Int64?
    @State private var categories: [SharedCategoryItem] = []
    @State private var days: [SpendingChallenge.Day] = []
    @State private var loading = false
    @State private var confirmingStop = false
    @State private var drillDown: AnalyticsDrillDown?

    private var archive: SpendingChallengeArchive { .read(stored) }
    private let facade: PennyWiseSharedFacade

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.facade = facade
        _stored = AppStorage(wrappedValue: Data(), LocalProfilePreferences.key(SpendingChallengeArchive.storageKey, profileId: facade.profileId))
    }

    var body: some View {
        List {
            if let active = archive.active {
                currentChallenge(active)
            } else {
                setup
            }
            if !archive.history.isEmpty {
                Section("Recent Challenges") {
                    ForEach(archive.history) { result in
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Label(result.challenge.kind.title, systemImage: result.won ? "checkmark.seal.fill" : "calendar")
                            Text(result.won ? "Challenge completed" : "Challenge ended")
                                .font(.caption).foregroundStyle(.secondary)
                            Text("\(result.cleanDays) of \(result.challenge.target) clean days")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
        .navigationTitle("Spending Challenges")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: archive.active?.id) { await load() }
        .refreshable { await load() }
        .onChange(of: scenePhase) { phase in
            if phase == .active { Task { await load() } }
        }
        .onReceive(NotificationCenter.default.publisher(for: .automaticTransactionsDidPost)) { _ in Task { await load() } }
        .confirmationDialog("End this challenge?", isPresented: $confirmingStop, titleVisibility: .visible) {
            Button("End Challenge", role: .destructive) {
                var next = archive
                next.active = nil
                save(next)
            }
        }
        .sheet(item: $drillDown) { detail in
            AnalyticsDrillDownSheet(drill: detail, onChange: { Task { await load() } })
        }
    }

    private var setup: some View {
        Section {
            Picker("Challenge", selection: $kind) {
                ForEach(SpendingChallenge.Kind.allCases) { option in Text(option.title).tag(option) }
            }
            if kind == .categoryWeek {
                Picker("Category", selection: $categoryId) {
                    Text("Choose category").tag(nil as Int64?)
                    ForEach(categories, id: \.id) { category in Text(category.name).tag(Optional(category.id)) }
                }
            }
            Button("Start Challenge") {
                let category = categories.first { $0.id == categoryId }
                guard kind == .noSpendDays || category != nil else { return }
                var next = archive
                next.active = SpendingChallenge(kind: kind, category: category)
                save(next)
            }
            .disabled(loading || kind == .categoryWeek && categoryId == nil)
        } footer: {
            Text("Both challenges run for seven days. PennyWise counts expense and card purchases from your recorded transactions. A day settles after one extra day for late entries.")
        }
    }

    private func currentChallenge(_ run: SpendingChallenge) -> some View {
        Section {
            if loading { ProgressView() }
            ForEach(days) { day in
                Button {
                    drillDown = AnalyticsDrillDown(
                        title: dayTitle(day.date, in: run.calendar),
                        transactions: day.expenses
                    )
                } label: {
                    HStack {
                        Text(dayTitle(day.date, in: run.calendar))
                        Spacer()
                        Text(statusTitle(day.status)).foregroundStyle(.secondary)
                    }
                }
                .disabled(day.expenses.isEmpty)
            }
            Button("End Challenge", role: .destructive) { confirmingStop = true }
        } header: {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(run.kind.title)
                if let category = categories.first(where: { $0.id == run.categoryId })?.name ?? run.categoryName {
                    Text(category)
                }
                let clean = days.count { $0.status == .clean }
                Text("\(clean) of \(run.target) clean days")
            }
        }
    }

    private func statusTitle(_ state: SpendingChallenge.Day.Status) -> LocalizedStringKey {
        switch state {
        case .clean: "No spending"
        case .spent: "Spending recorded"
        case .pending: "Pending"
        case .future: "Upcoming"
        }
    }

    private func dayTitle(_ date: Date, in calendar: Calendar) -> String {
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.setLocalizedDateFormatFromTemplate("EEEMMMd")
        return formatter.string(from: date)
    }

    private func save(_ archive: SpendingChallengeArchive) {
        if let data = try? JSONEncoder().encode(archive) { stored = data }
    }

    private func load() async {
        let run = archive.active
        let facade = facade
        loading = true
        let result = await Task.detached(priority: .userInitiated) {
            let categories = facade.getAllCategories().filter { !$0.isIncome }
            let rows = run.map { facade.getPeriodTotals(period: $0.period).rows } ?? []
            return (categories, rows)
        }.value
        guard !Task.isCancelled else { return }
        loading = false
        guard run?.id == archive.active?.id else { return }
        categories = result.0
        guard let run else { days = []; return }
        let name = categories.first { $0.id == run.categoryId }?.name
        let now = Date.now
        days = run.score(rows: result.1, category: name, now: now)
        var next = archive
        next.finish(run, days: days, now: now)
        if next.active == nil { save(next) }
    }
}
