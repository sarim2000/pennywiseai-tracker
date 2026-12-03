import Shared
import SwiftUI
import WidgetKit

@MainActor
final class WidgetSnapshotPublisher: ObservableObject {
    nonisolated static let enabledKey = "widgetFinancialDetailsEnabled"

    private let store = WidgetSnapshotStore()
    private let facade: PennyWiseSharedFacade
    private var observer: WidgetLedgerObservation?
    private var pending: Task<Void, Never>?

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) { self.facade = facade }

    static func clearPublishedLedger() {
        WidgetSnapshotStore().remove()
        for kind in WidgetSnapshot.Kind.allCases {
            WidgetCenter.shared.reloadTimelines(ofKind: kind.identifier)
        }
    }

    func update(active: Bool, enabled: Bool, amountsHidden: Bool, appLockEnabled: Bool) {
        guard facade.isCurrentProfileScope, facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else {
            stop()
            return
        }
        guard enabled && !amountsHidden && !appLockEnabled else {
            stop()
            if store.remove() { reload() }
            return
        }
        guard active else {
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
    }

    private func refresh() {
        guard observer != nil else { return }
        let facade = self.facade
        pending?.cancel()
        pending = Task {
            // Room sometimes invalidates several affected tables during one user action.
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }
            let snapshot = await Task.detached(priority: .utility) { Self.readLedger(facade: facade) }.value
            guard !Task.isCancelled, observer != nil, Self.isEnabled, facade.isCurrentProfileScope,
                  facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else { return }
            if let old = store.load(), old.summaries.mapValues(\.rows) == snapshot.summaries.mapValues(\.rows),
               Date.now.timeIntervalSince(old.generatedAt) < 3_600,
               WidgetSnapshot.Kind.allCases.allSatisfy({ old.summary(for: $0, at: .now) != nil }) {
                return
            }
            do {
                try store.write(snapshot)
                reload()
            } catch {
                store.remove()
                reload()
            }
        }
    }

    private static var isEnabled: Bool {
        let defaults = UserDefaults.standard
        return defaults.bool(forKey: enabledKey) && !defaults.bool(forKey: AmountPrivacy.storageKey) && !defaults.bool(forKey: "appLockEnabled")
    }

    private func reload() {
        for kind in WidgetSnapshot.Kind.allCases {
            WidgetCenter.shared.reloadTimelines(ofKind: kind.identifier)
        }
    }

    nonisolated static func currentBudgets(from budgets: [SharedBudgetItem], at epochMillis: Int64) -> [SharedBudgetItem] {
        Array(budgets.lazy.filter {
            $0.isActive && $0.startEpochMillis <= epochMillis && epochMillis < $0.endEpochMillis
        }.prefix(3))
    }

    private nonisolated static func readLedger(facade: PennyWiseSharedFacade) -> WidgetSnapshot {
        let now = Date.now
        let staleAt = now.addingTimeInterval(36 * 3_600)
        let latest = facade.initializeAndLoadHome()
        let month = SpendingPeriod.month(containing: now)
        var summaries: [String: WidgetSnapshot.Summary] = [:]

        func amount(_ minor: Int64, _ currency: String) -> String {
            // Formatting is done here so the extension never interprets stored minor units.
            minor == Int64.min ? "\(currency) —" : CurrencyFormatter.format(amountMinor: minor, currencyCode: currency)
        }

        func label(_ text: String) -> String { String(text.prefix(64)) }

        func save(_ kind: WidgetSnapshot.Kind, _ rows: [WidgetSnapshot.Row], expires: Date = staleAt) {
            summaries[kind.rawValue] = WidgetSnapshot.Summary(rows: Array(rows.prefix(3)), expires: expires)
        }

        let budgets = currentBudgets(from: facade.getAllBudgets(), at: now.epochMillis)
        let periodEnd = budgets.map { Date(epochMillis: $0.endEpochMillis) }.filter { $0 > now }.min() ?? staleAt
        save(.budgets, budgets.map { budget in
            WidgetSnapshot.Row(
                title: label(budget.name),
                amount: amount(budget.spentMinor, budget.currency),
                subtitle: String(localized: "of \(amount(budget.limitMinor, budget.currency))")
            )
        }, expires: min(periodEnd, staleAt))

        save(.recent, latest.recentTransactions.prefix(3).map { transaction in
            WidgetSnapshot.Row(
                title: label(transaction.merchantName),
                amount: amount(transaction.amountMinor, transaction.currency),
                subtitle: nil,
                date: Date(epochMillis: transaction.occurredAtEpochMillis)
            )
        })

        let spending = originalSpendingTotals(facade.getPeriodTotals(period: month).spendRows)
        save(.spending, spending.prefix(3).map { total in
            WidgetSnapshot.Row(title: total.currency, amount: amount(total.amountMinor, total.currency))
        }, expires: min(staleAt, Date(epochMillis: month.endEpochMillis)))

        save(.goals, facade.getGoals().filter { !$0.isArchived }.prefix(3).map { goal in
            WidgetSnapshot.Row(
                title: label(goal.name),
                amount: amount(goal.savedMinor, goal.currency),
                subtitle: String(localized: "of \(amount(goal.targetMinor, goal.currency))")
            )
        })

        let finalBillDay = Calendar.current.date(byAdding: .day, value: 29, to: now) ?? now
        let bills = UpcomingBills.companion.from(
            subscriptions: facade.getAllSubscriptions(),
            window: SpendingPeriod.days(from: now, through: finalBillDay)
        )
        save(.bills, bills.bills.prefix(3).map { bill in
            WidgetSnapshot.Row(
                title: label(bill.merchantName),
                amount: amount(bill.amountMinor, bill.currency),
                date: Date(epochMillis: bill.dueEpochMillis)
            )
        })

        let challengeKey = LocalProfilePreferences.key(SpendingChallengeArchive.storageKey, profileId: facade.profileId)
        let challengeData = UserDefaults.standard.data(forKey: challengeKey) ?? Data()
        if let challenge = SpendingChallengeArchive.read(challengeData).active, now < challenge.settlesAt {
            let actualCategory = facade.getAllCategories().first { $0.id == challenge.categoryId }?.name
            let rows = facade.getPeriodTotals(period: challenge.period).rows
            let days = challenge.score(rows: rows, category: actualCategory, now: now)
            let completed = days.count { $0.status == .clean }
            let nextDay = challenge.calendar.date(byAdding: .day, value: 1, to: challenge.calendar.startOfDay(for: now))
            save(.challenge, [
                WidgetSnapshot.Row(
                    title: String(localized: "Clean days"),
                    amount: String(localized: "\(completed) of \(challenge.target)")
                )
            ], expires: min(staleAt, nextDay ?? staleAt))
        } else {
            save(.challenge, [])
        }

        return WidgetSnapshot(generatedAt: now, summaries: summaries)
    }
}

struct WidgetSnapshotLifecycle: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage(WidgetSnapshotPublisher.enabledKey) private var enabled = false
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false
    @AppStorage("appLockEnabled") private var appLock = false
    @AppStorage private var challenge: Data
    @StateObject private var publisher: WidgetSnapshotPublisher

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        _challenge = AppStorage(wrappedValue: Data(), LocalProfilePreferences.key(SpendingChallengeArchive.storageKey, profileId: facade.profileId))
        _publisher = StateObject(wrappedValue: WidgetSnapshotPublisher(facade: facade))
    }

    func body(content: Content) -> some View {
        content
            .onAppear(perform: update)
            .onDisappear { publisher.stop() }
            .onChange(of: scenePhase) { _ in update() }
            .onChange(of: enabled) { _ in update() }
            .onChange(of: hidden) { _ in update() }
            .onChange(of: appLock) { _ in update() }
            .onChange(of: challenge) { _ in update() }
    }

    private func update() {
        publisher.update(active: scenePhase == .active, enabled: enabled, amountsHidden: hidden, appLockEnabled: appLock)
    }
}
