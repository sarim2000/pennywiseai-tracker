import Shared
import SwiftUI
import UIKit
import UserNotifications

struct SpendingNudgePlan: Codable, Equatable {
    let week: String
    let fireAt: Date

    static func weekID(for period: DateInterval, calendar: Calendar) -> String {
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone
        let day = gregorian.dateComponents([.year, .month, .day], from: period.start)
        return "\(day.year ?? 0)-\(day.month ?? 0)-\(day.day ?? 0)"
    }

    static func hasPattern(_ report: SpendingInsightReport) -> Bool {
        report.insights.contains { insight in
            switch insight.fact {
            case .categorySpike, .unusualExpense: true
            case .savingsRate: false
            }
        }
    }

    static func next(period: DateInterval, previous: Self?, now: Date, calendar: Calendar) -> Self? {
        let cycle = AnalyticsReviewCycle.week
        guard period.duration > 0, period == cycle.latestCompleted(on: now, calendar: calendar) else { return nil }
        let week = weekID(for: period, calendar: calendar)
        let current = cycle.interval(containing: now, calendar: calendar)
        if let previous, previous.week == week {
            if previous.fireAt <= now { return nil }
            if previous.fireAt < current.end { return previous }
        }
        guard let fire = calendar.nextDate(
            after: now.addingTimeInterval(60), matching: DateComponents(hour: 9, minute: 0, second: 0),
            matchingPolicy: .nextTime
        ), fire < current.end else { return nil }
        return Self(week: week, fireAt: fire)
    }
}

@MainActor
final class SpendingInsightNudges: ObservableObject {
    nonisolated static let enabledKey = "spendingInsightNudgesEnabled"
    private static let historyKey = "spendingInsightNudgePlan"
    private static var notificationWork: Task<Void, Never>?

    private let facade: PennyWiseSharedFacade
    private var observer: WidgetLedgerObservation?
    private var pending: Task<Void, Never>?
    private var revision = UUID()

    init(facade: PennyWiseSharedFacade) { self.facade = facade }

    static func requestPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert])) == true
    }

    static func canChangePreference(_ facade: PennyWiseSharedFacade) -> Bool {
        facade.isCurrentProfileScope && facade.profileId == PennyWiseSharedFacade.companion.shared.profileId &&
            !LocalProfilePreferences.isErasePending(facade.profileId) && !AppLockManager.shared.isLocked
    }

    func update(active: Bool, enabled: Bool) {
        guard active, enabled, Self.canChangePreference(facade) else {
            stop()
            return
        }
        if observer == nil {
            observer = WidgetLedgerChanges.shared.observe(profileId: facade.profileId) { [weak self] in
                Task { @MainActor in self?.refresh() }
            }
        } else {
            refresh()
        }
    }

    func stop() {
        observer?.cancel()
        observer = nil
        pending?.cancel()
        pending = nil
        revision = UUID()
    }

    /// Preserve this week's deduplication when a delivered request is removed after changing profiles.
    static func cancelProfile(_ profileID: String, erase: Bool = false) async {
        if erase { UserDefaults.standard.removeObject(forKey: scoped(enabledKey, profileID)) }
        await serialized {
            cancelRequest(profileID, delivered: true)
            if erase { UserDefaults.standard.removeObject(forKey: scoped(historyKey, profileID)) }
        }
    }

    private func refresh() {
        guard observer != nil else { return }
        pending?.cancel()
        let token = UUID()
        revision = token
        pending = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            await Self.serialized {
                guard let self else { return }
                await self.evaluate(token: token)
            }
        }
    }

    private func evaluate(token: UUID) async {
        guard canEvaluate(token) else { return }
        let profileID = facade.profileId
        let calendar = Calendar.current
        let now = Date.now
        let query = SpendingInsightQuery(cycle: .week)
        let windows = SpendingInsights.windows(query: query, now: now, calendar: calendar)
        guard let current = windows.first, let earliest = windows.last else { return }
        let previous = Self.storedPlan(profileID)
        guard let plan = SpendingNudgePlan.next(period: current, previous: previous, now: now, calendar: calendar) else {
            Self.cancelRequest(profileID)
            return
        }

        let center = UNUserNotificationCenter.current()
        let permission = await center.notificationSettings().authorizationStatus
        guard canEvaluate(token) else { return }
        guard [.authorized, .provisional, .ephemeral].contains(permission) else {
            Self.cancelRequest(profileID)
            return
        }
        guard let snapshot = try? await facade.captureSpendingInsightLedger(
            from: earliest.start.epochMillis, through: current.end.epochMillis - 1
        ), canEvaluate(token) else { return }
        let hasPattern = await Task.detached(priority: .utility) {
            let ledger = SpendingInsightLedger(
                rows: snapshot.transactions,
                categoryParents: CategoryHierarchy.shared.parents(categories: snapshot.categories),
                trackedPayments: snapshot.trackedPayments
            )
            return SpendingNudgePlan.hasPattern(SpendingInsights.evaluate(ledger, query: query, now: now, calendar: calendar))
        }.value

        guard canEvaluate(token) else { return }
        guard hasPattern else {
            Self.cancelRequest(profileID)
            return
        }
        let id = Self.identifier(profileID)
        let pending = await center.pendingNotificationRequests()
        let interval = plan.fireAt.timeIntervalSinceNow
        guard canEvaluate(token), interval > 0 else { return }
        if previous == plan, pending.contains(where: { $0.identifier == id }) { return }

        let content = UNMutableNotificationContent()
        content.title = String(localized: "Spending Insights")
        content.body = String(localized: "Open Spending Insights to review your latest completed week.")
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: interval, repeats: false)
        let request = UNNotificationRequest(identifier: id, content: content, trigger: trigger)
        do {
            let key = Self.scoped(Self.historyKey, profileID)
            let reservation = try JSONEncoder().encode(plan)
            UserDefaults.standard.set(reservation, forKey: key)
            try await center.add(request)
            if !canEvaluate(token) { Self.cancelRequest(profileID) }
        } catch {
            Self.cancelRequest(profileID)
        }
    }

    private func canEvaluate(_ token: UUID) -> Bool {
        token == revision && observer != nil && canUseLedger &&
            UserDefaults.standard.bool(forKey: Self.scoped(Self.enabledKey, facade.profileId))
    }

    private var canUseLedger: Bool {
        Self.canChangePreference(facade) && UIApplication.shared.isProtectedDataAvailable && UIApplication.shared.applicationState == .active
    }

    private static func serialized(_ work: @escaping @MainActor () async -> Void) async {
        let previous = notificationWork
        let next = Task {
            await previous?.value
            await work()
        }
        notificationWork = next
        await next.value
    }

    private static func cancelRequest(_ profileID: String, delivered: Bool = false) {
        let center = UNUserNotificationCenter.current()
        let id = identifier(profileID)
        center.removePendingNotificationRequests(withIdentifiers: [id])
        if delivered { center.removeDeliveredNotifications(withIdentifiers: [id]) }
        if let plan = storedPlan(profileID), plan.fireAt > Date.now {
            UserDefaults.standard.removeObject(forKey: scoped(historyKey, profileID))
        }
    }

    private static func storedPlan(_ profileID: String) -> SpendingNudgePlan? {
        UserDefaults.standard.data(forKey: scoped(historyKey, profileID)).flatMap {
            try? JSONDecoder().decode(SpendingNudgePlan.self, from: $0)
        }
    }

    private static func scoped(_ key: String, _ profileID: String) -> String {
        LocalProfilePreferences.key(key, profileId: profileID)
    }

    private static func identifier(_ profileID: String) -> String { "pennywise.spending-insight.\(profileID)" }
}

struct SpendingNudgeSurface: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @AppStorage("hasCompletedOnboarding") private var onboarded = false
    @AppStorage private var enabled: Bool
    @StateObject private var nudges: SpendingInsightNudges

    init(facade: PennyWiseSharedFacade) {
        _enabled = AppStorage(wrappedValue: false, LocalProfilePreferences.key(SpendingInsightNudges.enabledKey, profileId: facade.profileId))
        _nudges = StateObject(wrappedValue: SpendingInsightNudges(facade: facade))
    }

    private var active: Bool { onboarded && scenePhase == .active && !appLock.isLocked }

    func body(content: Content) -> some View {
        content
            .onAppear { nudges.update(active: active, enabled: enabled) }
            .onChange(of: enabled) { nudges.update(active: active, enabled: $0) }
            .onChange(of: active) { nudges.update(active: $0, enabled: enabled) }
            .onDisappear { nudges.stop() }
    }
}
