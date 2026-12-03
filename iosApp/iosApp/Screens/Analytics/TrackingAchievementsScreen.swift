import Shared
import SwiftUI

enum TrackingAchievementKind: String, CaseIterable, Identifiable {
    case transactions
    case streak
    case goals

    var id: Self { self }

    var thresholds: [Int] {
        switch self {
        case .transactions: return [100, 500, 1_000, 5_000]
        case .streak: return [3, 6, 12, 24]
        case .goals: return [1, 3, 5]
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .transactions: return "Transactions Tracked"
        case .streak: return "Tracking Streak"
        case .goals: return "Savings Goals Reached"
        }
    }

    var symbol: String {
        switch self {
        case .transactions: return "list.bullet.rectangle"
        case .streak: return "flame"
        case .goals: return "target"
        }
    }

    func label(_ count: Int) -> LocalizedStringKey {
        switch self {
        case .transactions: return "^[\(count) transaction](inflect: true)"
        case .streak: return "^[\(count) month](inflect: true)"
        case .goals: return "^[\(count) goal](inflect: true)"
        }
    }
}

struct TrackingAchievement: Identifiable {
    let kind: TrackingAchievementKind
    let progress: Int
    let tier: Int
    let unlockedOn: Date?

    var id: TrackingAchievementKind { kind }
    var nextThreshold: Int? { kind.thresholds.indices.contains(tier) ? kind.thresholds[tier] : nil }

    static func calculate(
        recorded: [Date],
        goalDates: [Date],
        today: Date,
        calendar: Calendar = .current
    ) -> [Self] {
        let latest = calendar.dateInterval(of: .day, for: today)?.end ?? today
        let days = recorded.filter { $0 < latest }.sorted()
        let goals = goalDates.filter { $0 < latest }.sorted()
        var streak = 0
        var previousMonth: Date?
        var monthly: [(Date, Int)] = []
        let months = Dictionary(grouping: days) { calendar.dateInterval(of: .month, for: $0)?.start ?? $0 }
        for month in months.keys.sorted() {
            let afterPrevious = previousMonth.flatMap { calendar.date(byAdding: .month, value: 1, to: $0) }
            streak = afterPrevious.map { calendar.isDate($0, equalTo: month, toGranularity: .month) } == true ? streak + 1 : 1
            previousMonth = month
            if let first = months[month]?.first { monthly.append((first, streak)) }
        }
        let lastMonth = calendar.date(byAdding: .month, value: -1, to: today) ?? today
        let current = previousMonth.map {
            calendar.isDate($0, equalTo: today, toGranularity: .month) ||
                calendar.isDate($0, equalTo: lastMonth, toGranularity: .month)
        } == true ? streak : 0
        return [
            from(.transactions, timeline: counted(days), progress: days.count),
            from(.streak, timeline: monthly, progress: current),
            from(.goals, timeline: counted(goals), progress: goals.count),
        ]
    }

    private static func counted(_ dates: [Date]) -> [(Date, Int)] {
        dates.enumerated().map { ($0.element, $0.offset + 1) }
    }

    private static func from(_ kind: TrackingAchievementKind, timeline: [(Date, Int)], progress: Int) -> Self {
        let unlocks = kind.thresholds.compactMap { target in timeline.first { $0.1 >= target }?.0 }
        return TrackingAchievement(kind: kind, progress: progress, tier: unlocks.count, unlockedOn: unlocks.last)
    }

    static func dateReached(goal: SharedGoalItem, contributions: [SharedGoalContributionItem], today: Date) -> Date? {
        guard goal.targetMinor > 0 else { return nil }
        let created = Date(epochMillis: goal.createdAtEpochMillis)
        let end = SpendingPeriod.day(containing: today).endEpochMillis
        guard goal.createdAtEpochMillis < end else { return nil }
        let target = Decimal(goal.targetMinor)
        var saved = Decimal(goal.alreadySavedMinor)
        if saved >= target { return created }
        for contribution in contributions.sorted(by: {
            ($0.occurredAtEpochMillis, $0.id) < ($1.occurredAtEpochMillis, $1.id)
        }) where contribution.occurredAtEpochMillis < end {
            saved += Decimal(contribution.amountMinor)
            if saved >= target { return Date(epochMillis: contribution.occurredAtEpochMillis) }
        }
        return nil
    }
}

struct TrackingAchievementsScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared
    @State private var achievements: [TrackingAchievement]?

    var body: some View {
        List {
            if let achievements {
                ForEach(achievements) { achievement in
                    achievementRow(achievement)
                }
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Achievements")
        .task { await load() }
        .refreshable { await load() }
    }

    private func achievementRow(_ achievement: TrackingAchievement) -> some View {
        Label {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(achievement.kind.title)
                    .font(AppTypography.headline)
                if let earned = achievement.unlockedOn {
                    Text("Tier \(achievement.tier) earned \(earned.formatted(date: .abbreviated, time: .omitted))")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
                if let next = achievement.nextThreshold {
                    ProgressView(value: Double(min(achievement.progress, next)), total: Double(next))
                    Text(achievement.kind.label(achievement.progress)) +
                        Text(" of ") + Text(achievement.kind.label(next))
                } else {
                    Text("All tiers earned")
                        .foregroundStyle(.secondary)
                }
            }
        } icon: {
            Image(systemName: achievement.kind.symbol)
                .foregroundStyle(achievement.tier > 0 ? Color.accentColor : Color.secondary)
        }
        .padding(.vertical, AppSpacing.xs)
    }

    private func load() async {
        let facade = facade
        let data = await Task.detached {
            let now = Date()
            let dates = facade.getAllTransactions().map { Date(epochMillis: $0.occurredAtEpochMillis) }
            let goals = facade.getGoals().compactMap { goal in
                TrackingAchievement.dateReached(goal: goal, contributions: facade.getGoalContributions(goalId: goal.id), today: now)
            }
            return TrackingAchievement.calculate(recorded: dates, goalDates: goals, today: now)
        }.value
        if !Task.isCancelled { achievements = data }
    }
}
