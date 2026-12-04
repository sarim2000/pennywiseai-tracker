import Foundation
import Shared
import UserNotifications

@MainActor
class SubscriptionsViewModel: ObservableObject {
    let facade: PennyWiseSharedFacade

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) { self.facade = facade }

    @Published var subscriptions: [SharedSubscriptionItem] = []
    @Published var incomeSchedules: [SharedSubscriptionItem] = []
    @Published var categories: [String] = []
    @Published private(set) var reviews: [SubscriptionPaymentReview] = []
    @Published private(set) var suggestions: [SubscriptionSuggestion] = []
    @Published private(set) var reminderStatus: SubscriptionReminderStatus = .off
    @Published private(set) var insightsUnavailable = false
    private var request: UUID?

    var automation: ScopedSubscriptionAutomation { SubscriptionAutomation.shared.forLedger(facade: facade) }

    func loadSubscriptions() {
        syncSubscriptions()
        Task { await reloadBilling() }
    }

    func refresh() async {
        syncSubscriptions()
        await reloadBilling()
    }

    private func syncSubscriptions() {
        let schedules = facade.getSubscriptionSchedules()
        subscriptions = schedules.filter { $0.direction == "EXPENSE" }
        incomeSchedules = schedules.filter { $0.direction == "INCOME" }
        SubscriptionReminders.refresh(facade: facade)
    }

    func reloadBilling() async {
        let token = UUID()
        request = token
        do {
            let paid = try await automation.reconcile()
            let insights = try await automation.insights()
            guard request == token, !Task.isCancelled, facade.isCurrentProfileScope else { return }
            if paid.int32Value > 0 { syncSubscriptions() }
            reviews = insights.payments
            suggestions = insights.suggestions
            insightsUnavailable = false
        } catch {
            if request == token, !Task.isCancelled, facade.isCurrentProfileScope { insightsUnavailable = true }
        }
        if request == token, !Task.isCancelled { await updateReminderStatus() }
    }

    func updateReminderStatus() async {
        let status = await SubscriptionReminders.status(facade: facade)
        if !Task.isCancelled, facade.isCurrentProfileScope { reminderStatus = status }
    }

    func confirm(_ review: SubscriptionPaymentReview, updatePrice: Bool) async throws -> String? {
        let problem = try await automation.confirm(review: review, updatePrice: updatePrice)
        if problem == nil { syncSubscriptions() }
        await reloadBilling()
        return problem
    }

    func track(_ suggestion: SubscriptionSuggestion) async throws -> String? {
        let problem = try await automation.track(suggestion: suggestion)
        if problem == nil { syncSubscriptions() }
        await reloadBilling()
        return problem
    }
    func loadCategories() {
        categories = facade.getAllCategories().map { $0.name }
    }

    func createSubscription(
        merchantName: String,
        amountMinor: Int64,
        category: String?,
        currency: String,
        nextPayment: Date?,
        billingCadence: String?,
        automaticallyMatch: Bool,
        direction: String
    ) -> Bool {
        let success = facade.createSubscription(
            merchantName: merchantName,
            amountMinor: amountMinor,
            category: category,
            currency: currency,
            nextPaymentEpochMillis: nextPayment.map { KotlinLong(value: $0.epochMillis) },
            billingCadence: billingCadence,
            automaticallyMatch: automaticallyMatch,
            direction: direction
        )
        if success {
            loadSubscriptions()
            announceScheduleChange()
        }
        return success
    }

    func updateSubscription(
        id: Int64,
        merchantName: String,
        amountMinor: Int64,
        category: String?,
        currency: String,
        nextPayment: Date?,
        billingCadence: String?,
        automaticallyMatch: Bool,
        expectedUpdatedAt: Int64,
        direction: String
    ) -> Bool {
        let success = facade.updateSubscription(
            id: id,
            merchantName: merchantName,
            amountMinor: amountMinor,
            category: category,
            currency: currency,
            nextPaymentEpochMillis: nextPayment.map { KotlinLong(value: $0.epochMillis) },
            billingCadence: billingCadence,
            automaticallyMatch: automaticallyMatch,
            expectedUpdatedAtEpochMillis: KotlinLong(value: expectedUpdatedAt),
            direction: direction
        )
        if success {
            loadSubscriptions()
            announceScheduleChange()
        }
        return success
    }

    func deleteSubscription(id: Int64) -> Bool {
        let success = facade.deleteSubscription(id: id)
        if success {
            loadSubscriptions()
            announceScheduleChange()
        }
        return success
    }

    private func announceScheduleChange() {
        NotificationCenter.default.post(name: .subscriptionScheduleDidChange, object: facade.profileId)
    }
}

enum SubscriptionReminderStatus {
    case off
    case permissionRequired
    case queued(Int)
}

/// Scheduling uses the stored next due date. Content contains neither a merchant
/// nor a figure, so a notification is safe after the privacy setting changes.
@MainActor
enum SubscriptionReminders {
    static let storageKey = "subscriptionRemindersEnabled"
    private static var updateTask: Task<Void, Never>?
    private static var profileUpdates: [String: Task<Void, Never>] = [:]

    nonisolated static func notificationPrefix(profileID: String) -> String {
        profileID == LocalLedgerProfile.personalID ? "pennywise.bill." : "pennywise.ledger.\(profileID).bill."
    }

    static func requestPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) == true
    }

    static func reconcileLedger(facade: PennyWiseSharedFacade) async {
        guard facade.isCurrentProfileScope, !Task.isCancelled else { return }
        let paid = try? await SubscriptionAutomation.shared.forLedger(facade: facade).reconcile()
        guard facade.isCurrentProfileScope, !Task.isCancelled else { return }
        refresh(facade: facade)
        if (paid?.int32Value ?? 0) > 0 {
            NotificationCenter.default.post(name: .subscriptionScheduleDidChange, object: facade.profileId)
        }
    }

    static func status(facade: PennyWiseSharedFacade) async -> SubscriptionReminderStatus {
        let profileID = facade.profileId
        await profileUpdates[profileID]?.value
        guard facade.isCurrentProfileScope,
              UserDefaults.standard.bool(forKey: LocalProfilePreferences.key(storageKey, profileId: profileID)) else { return .off }
        let center = UNUserNotificationCenter.current()
        let authorization = await center.notificationSettings().authorizationStatus
        guard [.authorized, .provisional, .ephemeral].contains(authorization) else { return .permissionRequired }
        let prefix = notificationPrefix(profileID: profileID)
        let requests = await center.pendingNotificationRequests()
        return .queued(requests.filter { $0.identifier.hasPrefix(prefix) }.count)
    }

    static func refresh(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        let profileID = facade.profileId
        guard facade.isCurrentProfileScope else { return }
        let previous = updateTask
        profileUpdates[profileID]?.cancel()
        let prefix = notificationPrefix(profileID: profileID)
        let preference = LocalProfilePreferences.key(storageKey, profileId: profileID)
        let task = Task {
            // A prior request may already be in flight. Wait for it before
            // applying an edit or removal so the latest state wins.
            await previous?.value
            guard !Task.isCancelled, facade.isCurrentProfileScope else { return }
            let center = UNUserNotificationCenter.current()
            let enabled = UserDefaults.standard.bool(forKey: preference)
            let permission = await center.notificationSettings().authorizationStatus
            let canSchedule = enabled && [.authorized, .provisional, .ephemeral].contains(permission)
            let calendar = Calendar.current
            let now = Date()
            let pending = await center.pendingNotificationRequests()
            guard !Task.isCancelled, facade.isCurrentProfileScope else { return }
            // Read after joining the scheduler queue so a stale view snapshot can't
            // replace a reminder from a newer edit.
            let current = canSchedule ? await Task.detached { facade.getAllSubscriptions() }.value : []
            guard !Task.isCancelled, facade.isCurrentProfileScope else { return }
            let availableSlots = max(0, 56 - pending.filter { !$0.identifier.hasPrefix(prefix) }.count)
            let upcoming = dueDates(subscriptions: current, after: now, calendar: calendar).prefix(availableSlots)
            let desired = Set(upcoming.map { prefix + String($0.id) })
            let obsolete = pending.map(\.identifier).filter { $0.hasPrefix(prefix) && !desired.contains($0) }
            center.removePendingNotificationRequests(withIdentifiers: obsolete)
            let byID = Dictionary(uniqueKeysWithValues: current.map { ($0.id, $0) })
            for bill in upcoming {
                guard !Task.isCancelled, facade.isCurrentProfileScope else { return }
                let content = UNMutableNotificationContent()
                content.title = String(localized: "Bill due today")
                content.body = String(localized: "Open PennyWise to check your subscriptions.")
                content.sound = .default
                if let subscription = byID[bill.id],
                   let target = BillReminderTarget(subscription: subscription, timeZoneID: calendar.timeZone.identifier),
                   let metadata = BillReminderTargets.metadata(target, profileID: profileID) {
                    content.userInfo = metadata
                    content.categoryIdentifier = BillReminderAction.categoryIdentifier
                } else {
                    content.userInfo = PlanningNotificationLink.metadata(for: .bills, profileID: profileID)
                }
                let date = calendar.dateComponents(in: calendar.timeZone, from: bill.date)
                let trigger = UNCalendarNotificationTrigger(
                    dateMatching: DateComponents(
                        calendar: calendar, timeZone: calendar.timeZone,
                        year: date.year, month: date.month, day: date.day, hour: date.hour, minute: date.minute
                    ),
                    repeats: false
                )
                try? await center.add(UNNotificationRequest(identifier: prefix + String(bill.id), content: content, trigger: trigger))
            }
        }
        updateTask = task
        profileUpdates[profileID] = task
    }

    static func eraseProfileNotifications(_ profileID: String) async {
        profileUpdates[profileID]?.cancel()
        await profileUpdates[profileID]?.value
        profileUpdates[profileID] = nil
        let prefix = notificationPrefix(profileID: profileID)
        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests()
        center.removePendingNotificationRequests(withIdentifiers: pending.map(\.identifier).filter { $0.hasPrefix(prefix) })
        let delivered = await center.deliveredNotifications()
        center.removeDeliveredNotifications(withIdentifiers: delivered.map(\.request.identifier).filter { $0.hasPrefix(prefix) })
    }

    nonisolated static func dueDates(
        subscriptions: [SharedSubscriptionItem],
        after now: Date,
        calendar: Calendar
    ) -> [(id: Int64, date: Date)] {
        let dates = subscriptions.compactMap { subscription -> (id: Int64, date: Date)? in
            guard subscription.direction == "EXPENSE", MoneyTotals.shared.isActiveSubscription(state: subscription.state),
                  let due = subscription.nextPaymentEpochMillis,
                  let date = calendar.date(bySettingHour: 9, minute: 0, second: 0, of: Date(epochMillis: due.int64Value)),
                  date > now else { return nil }
            return (subscription.id, date)
        }
        // Leave space in the system's pending queue for other app alerts.
        return Array(dates.sorted { ($0.date, $0.id) < ($1.date, $1.id) }.prefix(32))
    }
}

extension Notification.Name {
    static let subscriptionScheduleDidChange = Notification.Name("pennywise.subscriptionScheduleDidChange")
}

/// Scheduling uses the stored next due date. Content contains neither a merchant
/// nor a figure, so a notification is safe after the privacy setting changes.
@MainActor
enum SubscriptionReminders {
    static let storageKey = "subscriptionRemindersEnabled"
    private static let prefix = "pennywise.bill."
    private static var updateTask: Task<Void, Never>?

    static func requestPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) == true
    }

    static func refresh(subscriptions: [SharedSubscriptionItem]) {
        let previous = updateTask
        previous?.cancel()
        updateTask = Task {
            // A prior request may already be in flight. Wait for it before
            // applying an edit or removal so the latest state wins.
            await previous?.value
            guard !Task.isCancelled else { return }
            let center = UNUserNotificationCenter.current()
            let enabled = UserDefaults.standard.bool(forKey: storageKey)
            let permission = await center.notificationSettings().authorizationStatus
            let canSchedule = enabled && [.authorized, .provisional, .ephemeral].contains(permission)
            let calendar = Calendar.current
            let now = Date()
            let upcoming = canSchedule ? dueDates(subscriptions: subscriptions, after: now, calendar: calendar) : []
            let desired = Set(upcoming.map { prefix + String($0.id) })
            let pending = await center.pendingNotificationRequests()
            guard !Task.isCancelled else { return }
            let obsolete = pending.map(\.identifier).filter { $0.hasPrefix(prefix) && !desired.contains($0) }
            center.removePendingNotificationRequests(withIdentifiers: obsolete)
            for bill in upcoming {
                guard !Task.isCancelled else { return }
                let content = UNMutableNotificationContent()
                content.title = String(localized: "Bill due today")
                content.body = String(localized: "Open PennyWise to check your subscriptions.")
                content.sound = .default
                let date = calendar.dateComponents(in: calendar.timeZone, from: bill.date)
                let trigger = UNCalendarNotificationTrigger(
                    dateMatching: DateComponents(
                        calendar: calendar, timeZone: calendar.timeZone,
                        year: date.year, month: date.month, day: date.day, hour: date.hour, minute: date.minute
                    ),
                    repeats: false
                )
                try? await center.add(UNNotificationRequest(identifier: prefix + String(bill.id), content: content, trigger: trigger))
            }
        }
    }

    nonisolated static func dueDates(
        subscriptions: [SharedSubscriptionItem],
        after now: Date,
        calendar: Calendar
    ) -> [(id: Int64, date: Date)] {
        let dates = subscriptions.compactMap { subscription -> (id: Int64, date: Date)? in
            guard MoneyTotals.shared.isActiveSubscription(state: subscription.state),
                  let due = subscription.nextPaymentEpochMillis,
                  let date = calendar.date(bySettingHour: 9, minute: 0, second: 0, of: Date(epochMillis: due.int64Value)),
                  date > now else { return nil }
            return (subscription.id, date)
        }
        // Leave space in the system's pending queue for other app alerts.
        return Array(dates.sorted { ($0.date, $0.id) < ($1.date, $1.id) }.prefix(32))
    }
}
