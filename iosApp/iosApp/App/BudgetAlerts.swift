import Shared
import SwiftUI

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

        var message: LocalizedStringKey {
            if contains(.reached) && contains(.near) {
                return "A budget reached its limit. Another is close to its limit."
            }
            if contains(.reached) { return "A spending budget reached its limit." }
            return "A spending budget is close to its limit."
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

    @Published var notice: BudgetAlertLedger.Notice = []
    private var observer: WidgetLedgerObservation?
    private var pending: Task<Void, Never>?
    private let facade: PennyWiseSharedFacade

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) { self.facade = facade }

    static func eraseProfileHistory(_ profileID: String) {
        UserDefaults.standard.removeObject(forKey: LocalProfilePreferences.key(stateKey, profileId: profileID))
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
            let budgets = await Task.detached(priority: .utility) {
                facade.getAllBudgets()
                    .filter { $0.isActive && $0.groupType == "LIMIT" }
                    .map {
                        BudgetAlertLedger.Candidate(
                            id: $0.id, start: $0.startEpochMillis, end: $0.endEpochMillis,
                            spent: $0.spentMinor, limit: $0.limitMinor
                        )
                    }
            }.value
            guard !Task.isCancelled, observer != nil,
                  UserDefaults.standard.bool(forKey: Self.enabledKey),
                  !AppLockManager.shared.isLocked, facade.isCurrentProfileScope,
                  facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else { return }
            let defaults = UserDefaults.standard
            let scopedKey = LocalProfilePreferences.key(Self.stateKey, profileId: facade.profileId)
            let stored = defaults.data(forKey: scopedKey)
            var ledger = stored.flatMap { try? JSONDecoder().decode(BudgetAlertLedger.self, from: $0) } ?? BudgetAlertLedger()
            let next = ledger.evaluate(budgets, at: Date.now.epochMillis)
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
