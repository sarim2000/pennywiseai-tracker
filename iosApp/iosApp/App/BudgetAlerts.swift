import Shared
import SwiftUI
import UIKit
import UserNotifications

struct BudgetAlertLedger: Codable {
    enum Threshold: Int, Codable, Comparable {
        case nearLimit, limitReached

        static func < (lhs: Self, rhs: Self) -> Bool { lhs.rawValue < rhs.rawValue }

        static func reached(spent: Int64, limit: Int64) -> Self? {
            guard limit > 0, spent >= 0 else { return nil }
            if spent >= limit { return .limitReached }
            // Whole minor units can be close to Int64.max. Decimal keeps the 80% test exact.
            return Decimal(spent) * 5 >= Decimal(limit) * 4 ? .nearLimit : nil
        }
    }

    struct Candidate {
        let id: Int64
        let start: Int64
        let end: Int64
        let spent: Int64
        let limit: Int64
    }

    struct Notice: OptionSet, Equatable {
        let rawValue: Int

        static let near = Self(rawValue: 1)
        static let reached = Self(rawValue: 2)

        var message: String {
            if contains(.reached) && contains(.near) {
                return String(localized: "A budget reached its limit. Another is close to its limit.")
            }
            if contains(.reached) { return String(localized: "A spending budget reached its limit.") }
            return String(localized: "A spending budget is close to its limit.")
        }
    }

    private struct Cycle: Hashable, Codable {
        let id: Int64
        let start: Int64
        let end: Int64
    }

    private var highest: [Cycle: Threshold] = [:]

    mutating func evaluate(_ budgets: [Candidate], at time: Int64) -> Notice {
        // Finished cycles cannot trigger from a new transaction posted to their dates.
        highest = highest.filter { $0.key.end > time }
        var notice: Notice = []
        for budget in budgets where budget.start <= time && time < budget.end {
            guard let threshold = Threshold.reached(spent: budget.spent, limit: budget.limit) else { continue }
            let cycle = Cycle(id: budget.id, start: budget.start, end: budget.end)
            if let previous = highest[cycle], previous >= threshold { continue }
            highest[cycle] = threshold
            notice.insert(threshold == .nearLimit ? .near : .reached)
        }
        return notice
    }
}

@MainActor
final class BudgetAlerts: ObservableObject {
    nonisolated static let enabledKey = "budgetAlertsEnabled"
    private static let stateKey = "budgetAlertThresholdsV1"
    private static let notificationKey = "budgetAlertShortcutNotifications"

    @Published var notice: BudgetAlertLedger.Notice = []
    private var observer: WidgetLedgerObservation?
    private var pending: Task<Void, Never>?
    private let facade: PennyWiseSharedFacade

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) { self.facade = facade }

    static func eraseProfileHistory(_ profileID: String) async {
        UserDefaults.standard.removeObject(forKey: historyKey(profileID))
        await setNotifications(false, profileID: profileID)
    }

    static func notificationsEnabled(_ profileID: String) -> Bool {
        UserDefaults.standard.bool(forKey: LocalProfilePreferences.key(notificationKey, profileId: profileID))
    }

    static func requestNotificationPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) == true
    }

    static func setNotifications(_ enabled: Bool, profileID: String) async {
        let key = LocalProfilePreferences.key(notificationKey, profileId: profileID)
        if enabled {
            UserDefaults.standard.set(true, forKey: key)
        } else {
            UserDefaults.standard.removeObject(forKey: key)
            let center = UNUserNotificationCenter.current()
            let prefix = notificationPrefix(profileID)
            let pending = await center.pendingNotificationRequests().map(\.identifier).filter { $0.hasPrefix(prefix) }
            let delivered = await center.deliveredNotifications().map(\.request.identifier).filter { $0.hasPrefix(prefix) }
            if !notificationsEnabled(profileID) {
                center.removePendingNotificationRequests(withIdentifiers: pending)
                center.removeDeliveredNotifications(withIdentifiers: delivered)
            }
        }
    }

    static func notifyAfterBankMessage(_ facade: PennyWiseSharedFacade) async {
        guard canNotify(facade) else { return }
        let center = UNUserNotificationCenter.current()
        let permission = await center.notificationSettings().authorizationStatus
        guard [.authorized, .provisional, .ephemeral].contains(permission), canNotify(facade) else { return }
        let budgets = await Task.detached(priority: .utility) { readCandidates(facade) }.value
        guard canNotify(facade) else { return }

        let key = historyKey(facade.profileId)
        let defaults = UserDefaults.standard
        let previous = defaults.data(forKey: key)
        let (ledger, notice) = evaluate(budgets, stored: previous)
        guard !notice.isEmpty, let accepted = try? JSONEncoder().encode(ledger) else { return }
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Budget Alert")
        content.body = notice.message
        content.sound = .default
        content.userInfo = PlanningNotificationLink.metadata(for: .budgets, profileID: facade.profileId)
        let id = notificationPrefix(facade.profileId) + UUID().uuidString
        defaults.set(accepted, forKey: key)
        func releaseReservation() {
            if facade.isCurrentProfileScope && defaults.data(forKey: key) == accepted {
                defaults.set(previous, forKey: key)
            }
        }
        do {
            try await center.add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
            if !canNotify(facade) {
                center.removePendingNotificationRequests(withIdentifiers: [id])
                center.removeDeliveredNotifications(withIdentifiers: [id])
                releaseReservation()
            }
        } catch {
            releaseReservation()
        }
    }

    private static func canNotify(_ facade: PennyWiseSharedFacade) -> Bool {
        !Task.isCancelled && UIApplication.shared.applicationState != .active && facade.isCurrentProfileScope &&
            !LocalProfilePreferences.isErasePending(facade.profileId) && notificationsEnabled(facade.profileId) &&
            UserDefaults.standard.bool(forKey: enabledKey)
    }

    private static func historyKey(_ profileID: String) -> String {
        LocalProfilePreferences.key(stateKey, profileId: profileID)
    }

    nonisolated static func notificationPrefix(_ profileID: String) -> String {
        "pennywise.budget.\(profileID)."
    }

    private nonisolated static func readCandidates(_ facade: PennyWiseSharedFacade) -> [BudgetAlertLedger.Candidate] {
        facade.getAllBudgets()
            .filter { $0.isActive && $0.groupType == "LIMIT" }
            .map {
                BudgetAlertLedger.Candidate(id: $0.id, start: $0.startEpochMillis, end: $0.endEpochMillis,
                                            spent: $0.spentMinor, limit: $0.limitMinor)
            }
    }

    private static func evaluate(_ budgets: [BudgetAlertLedger.Candidate], stored: Data?) -> (BudgetAlertLedger, BudgetAlertLedger.Notice) {
        var ledger = stored.flatMap { try? JSONDecoder().decode(BudgetAlertLedger.self, from: $0) } ?? BudgetAlertLedger()
        let notice = ledger.evaluate(budgets, at: Date.now.epochMillis)
        return (ledger, notice)
    }

    func update(active: Bool, enabled: Bool) {
        guard enabled && active && facade.isCurrentProfileScope && facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else {
            observer?.cancel()
            observer = nil
            pending?.cancel()
            pending = nil
            if !enabled { notice = [] }
            return
        }
        if observer == nil {
            observer = WidgetLedgerChanges.shared.observe(profileId: facade.profileId) { [weak self] in
                Task { @MainActor in self?.check() }
            }
        } else {
            check()
        }
    }

    private func check() {
        guard observer != nil else { return }
        let facade = self.facade
        pending?.cancel()
        pending = Task {
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            let budgets = await Task.detached(priority: .utility) { Self.readCandidates(facade) }.value
            guard !Task.isCancelled, observer != nil,
                  UserDefaults.standard.bool(forKey: Self.enabledKey),
                  !AppLockManager.shared.isLocked, facade.isCurrentProfileScope,
                  facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else { return }
            let defaults = UserDefaults.standard
            let scopedKey = Self.historyKey(facade.profileId)
            let stored = defaults.data(forKey: scopedKey)
            let (ledger, next) = Self.evaluate(budgets, stored: stored)
            if let data = try? JSONEncoder().encode(ledger), data != stored {
                defaults.set(data, forKey: scopedKey)
            }
            if !next.isEmpty { notice.formUnion(next) }
        }
    }
}

struct BudgetAlertSurface: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @AppStorage(BudgetAlerts.enabledKey) private var enabled = false
    @AppStorage("hasCompletedOnboarding") private var onboarded = false
    @StateObject private var alerts: BudgetAlerts

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        _alerts = StateObject(wrappedValue: BudgetAlerts(facade: facade))
    }

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .top, spacing: 0) {
                if enabled, onboarded, scenePhase == .active, !appLock.isLocked, !alerts.notice.isEmpty {
                    HStack(spacing: AppSpacing.sm) {
                        Label(alerts.notice.message, systemImage: "chart.pie")
                            .font(.subheadline)
                        Spacer(minLength: 0)
                        Button {
                            alerts.notice = []
                        } label: {
                            Image(systemName: "xmark").font(.caption.weight(.semibold))
                                .padding(AppSpacing.sm)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Dismiss budget alert")
                    }
                    .padding(.horizontal, AppSpacing.md)
                    .padding(.vertical, AppSpacing.xs)
                    .background(.regularMaterial)
                }
            }
            .onAppear(perform: update)
            .onDisappear { alerts.update(active: false, enabled: false) }
            .onChange(of: scenePhase) { _ in update() }
            .onChange(of: appLock.isLocked) { _ in update() }
            .onChange(of: enabled) { _ in update() }
            .onChange(of: onboarded) { _ in update() }
    }

    private func update() {
        alerts.update(active: scenePhase == .active && !appLock.isLocked && onboarded, enabled: enabled)
    }
}
