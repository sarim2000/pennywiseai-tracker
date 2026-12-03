import Foundation
import Shared
import UserNotifications

@MainActor
class SubscriptionsViewModel: ObservableObject {
    let facade: PennyWiseSharedFacade

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) { self.facade = facade }

    @Published var subscriptions: [SharedSubscriptionItem] = []
    @Published var categories: [String] = []

    func loadSubscriptions() {
        subscriptions = facade.getAllSubscriptions()
        SubscriptionReminders.refresh(subscriptions: subscriptions, facade: facade)
    }

    func loadCategories() {
        categories = facade.getAllCategories().map { $0.name }
    }

    func createSubscription(
        merchantName: String,
        amountMinor: Int64,
        category: String?,
        currency: String,
        nextPayment: Date?
    ) -> Bool {
        let success = facade.createSubscription(
            merchantName: merchantName,
            amountMinor: amountMinor,
            category: category,
            currency: currency,
            nextPaymentEpochMillis: nextPayment.map { KotlinLong(value: $0.epochMillis) }
        )
        if success {
            loadSubscriptions()
        }
        return success
    }

    func updateSubscription(
        id: Int64,
        merchantName: String,
        amountMinor: Int64,
        category: String?,
        currency: String,
        nextPayment: Date?
    ) -> Bool {
        let success = facade.updateSubscription(
            id: id,
            merchantName: merchantName,
            amountMinor: amountMinor,
            category: category,
            currency: currency,
            nextPaymentEpochMillis: nextPayment.map { KotlinLong(value: $0.epochMillis) }
        )
        if success {
            loadSubscriptions()
        }
        return success
    }

    func deleteSubscription(id: Int64) -> Bool {
        let success = facade.deleteSubscription(id: id)
        if success {
            loadSubscriptions()
        }
        return success
    }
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

    static func refresh(
        subscriptions: [SharedSubscriptionItem], facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared
    ) {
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
            let availableSlots = max(0, 56 - pending.filter { !$0.identifier.hasPrefix(prefix) }.count)
            let upcoming = canSchedule ? dueDates(subscriptions: subscriptions, after: now, calendar: calendar).prefix(availableSlots) : []
            let desired = Set(upcoming.map { prefix + String($0.id) })
            let obsolete = pending.map(\.identifier).filter { $0.hasPrefix(prefix) && !desired.contains($0) }
            center.removePendingNotificationRequests(withIdentifiers: obsolete)
            for bill in upcoming {
                guard !Task.isCancelled, facade.isCurrentProfileScope else { return }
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
