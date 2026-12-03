import Shared
import SwiftUI
import UserNotifications

enum LedgerSummaryCadence: String, CaseIterable, Identifiable, Sendable {
    case daily, weekly

    var id: Self { self }

    var title: LocalizedStringKey {
        switch self {
        case .daily: "Daily Spending Summary"
        case .weekly: "Weekly Spending Summary"
        }
    }

    var scheduleLabel: LocalizedStringKey {
        switch self {
        case .daily: "Every day at 9:00 PM"
        case .weekly: "At 10:00 AM on the first day of your calendar week"
        }
    }

    var notificationRoute: PlanningNotificationLink.Destination {
        switch self {
        case .daily: .dailySummary
        case .weekly: .weeklySummary
        }
    }

    func dateComponents(calendar: Calendar) -> DateComponents {
        switch self {
        case .daily: DateComponents(hour: 21, minute: 0)
        case .weekly: DateComponents(hour: 10, minute: 0, weekday: calendar.firstWeekday)
        }
    }

    func period(on date: Date = .now, calendar: Calendar = .current) -> DateInterval {
        switch self {
        case .daily:
            calendar.dateInterval(of: .day, for: date) ?? DateInterval(start: date, duration: 0)
        case .weekly:
            AnalyticsReviewCycle.week.latestCompleted(on: date, calendar: calendar)
        }
    }

    func previousPeriod(before period: DateInterval, calendar: Calendar = .current) -> DateInterval {
        let before = period.start.addingTimeInterval(-1)
        switch self {
        case .daily: return self.period(on: before, calendar: calendar)
        case .weekly: return AnalyticsReviewCycle.week.interval(containing: before, calendar: calendar)
        }
    }

    func identifier(profileID: String, token: UUID) -> String {
        Self.prefix(profileID: profileID) + rawValue + "." + token.uuidString
    }

    static func prefix(profileID: String) -> String { "pennywise.summary.\(profileID)." }

    func token(profileID: String, defaults: UserDefaults = .standard) -> UUID? {
        defaults.string(forKey: key(profileID)).flatMap(UUID.init(uuidString:))
    }

    func key(_ profileID: String) -> String {
        LocalProfilePreferences.key("ledgerSummaryReminder.\(rawValue)", profileId: profileID)
    }
}

@MainActor
enum LedgerSummaryReminders {
    enum Change: Equatable, Sendable { case updated, permissionRequired, unavailable, schedulingFailed }

    private static var notificationWork: Task<Void, Never>?

    static func setEnabled(_ enabled: Bool, cadence: LedgerSummaryCadence, facade: PennyWiseSharedFacade) async -> Change {
        guard canConfigure(facade) else { return .unavailable }
        return await serialized {
            guard canConfigure(facade) else { return .unavailable }
            let profileID = facade.profileId
            if !enabled {
                let token = cadence.token(profileID: profileID)
                UserDefaults.standard.removeObject(forKey: cadence.key(profileID))
                if let token { remove([cadence.identifier(profileID: profileID, token: token)]) }
                return .updated
            }

            let center = UNUserNotificationCenter.current()
            let permission = await center.notificationSettings().authorizationStatus
            let allowed = permission == .notDetermined
                ? (try? await center.requestAuthorization(options: [.alert])) == true
                : permitsAlerts(permission)
            guard canConfigure(facade) else { return .unavailable }
            guard allowed else { return .permissionRequired }

            let previous = cadence.token(profileID: profileID)
            let token = previous ?? UUID()
            let key = cadence.key(profileID)
            UserDefaults.standard.set(token.uuidString, forKey: key)
            let request = request(for: cadence, profileID: profileID, token: token)
            do {
                try await center.add(request)
                guard isActiveLedger(facade) else {
                    remove([request.identifier])
                    return .unavailable
                }
                return .updated
            } catch {
                if previous == nil, cadence.token(profileID: profileID) == token {
                    UserDefaults.standard.removeObject(forKey: key)
                }
                return .schedulingFailed
            }
        }
    }

    static func reconcile(_ facade: PennyWiseSharedFacade) async {
        guard canConfigure(facade) else { return }
        await serialized {
            guard canConfigure(facade) else { return }
            let profileID = facade.profileId
            let enabled = LedgerSummaryCadence.allCases.compactMap { cadence in
                cadence.token(profileID: profileID).map { (cadence, $0) }
            }
            guard !enabled.isEmpty else { return }
            let center = UNUserNotificationCenter.current()
            let permission = await center.notificationSettings().authorizationStatus
            let pending = await center.pendingNotificationRequests()
            guard canConfigure(facade) else { return }
            let requests = enabled.map { request(for: $0.0, profileID: profileID, token: $0.1) }
            let registered = pending.filter { $0.identifier.hasPrefix(LedgerSummaryCadence.prefix(profileID: profileID)) }
            let expected = permitsAlerts(permission) ? requests : []
            remove(registered.map(\.identifier).filter { id in !expected.contains(where: { $0.identifier == id }) })
            for request in expected where !registered.contains(where: { matches($0, request) }) {
                guard canConfigure(facade) else { return }
                try? await center.add(request)
                if !isActiveLedger(facade) { remove([request.identifier]) }
            }
        }
    }

    static func cancelProfile(_ profileID: String, erase: Bool = false) async {
        await serialized {
            if erase {
                for cadence in LedgerSummaryCadence.allCases {
                    UserDefaults.standard.removeObject(forKey: cadence.key(profileID))
                }
            }
            let center = UNUserNotificationCenter.current()
            let pending = await center.pendingNotificationRequests()
            let delivered = await center.deliveredNotifications().map(\.request)
            let prefix = LedgerSummaryCadence.prefix(profileID: profileID)
            remove(Array(Set((pending + delivered).map(\.identifier).filter { $0.hasPrefix(prefix) })))
        }
    }

    static func request(
        for cadence: LedgerSummaryCadence,
        profileID: String,
        token: UUID,
        calendar: Calendar = .current,
        defaults: UserDefaults = .standard
    ) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        switch cadence {
        case .daily: content.title = String(localized: "Daily Spending Summary")
        case .weekly: content.title = String(localized: "Weekly Spending Summary")
        }
        content.body = String(localized: "Open PennyWise to review your spending.")
        content.userInfo = PlanningNotificationLink.metadata(for: cadence.notificationRoute, profileID: profileID, defaults: defaults)
        return UNNotificationRequest(
            identifier: cadence.identifier(profileID: profileID, token: token),
            content: content,
            trigger: UNCalendarNotificationTrigger(dateMatching: cadence.dateComponents(calendar: calendar), repeats: true)
        )
    }

    private static func permitsAlerts(_ permission: UNAuthorizationStatus) -> Bool {
        [.authorized, .provisional, .ephemeral].contains(permission)
    }

    private static func matches(_ existing: UNNotificationRequest, _ desired: UNNotificationRequest) -> Bool {
        guard existing.identifier == desired.identifier,
              let existingTrigger = existing.trigger as? UNCalendarNotificationTrigger,
              let desiredTrigger = desired.trigger as? UNCalendarNotificationTrigger else { return false }
        return existingTrigger.repeats && existingTrigger.dateComponents == desiredTrigger.dateComponents &&
            existing.content.title == desired.content.title && existing.content.body == desired.content.body &&
            (existing.content.userInfo as? [String: String]) == (desired.content.userInfo as? [String: String])
    }

    private static func isActiveLedger(_ facade: PennyWiseSharedFacade) -> Bool {
        facade.isCurrentProfileScope && facade.profileId == PennyWiseSharedFacade.companion.shared.profileId &&
            !LocalProfilePreferences.isErasePending(facade.profileId)
    }

    private static func canConfigure(_ facade: PennyWiseSharedFacade) -> Bool {
        isActiveLedger(facade) && !AppLockManager.shared.isLocked &&
            UIApplication.shared.isProtectedDataAvailable
    }

    private static func remove(_ identifiers: [String]) {
        guard !identifiers.isEmpty else { return }
        let center = UNUserNotificationCenter.current()
        center.removePendingNotificationRequests(withIdentifiers: identifiers)
        center.removeDeliveredNotifications(withIdentifiers: identifiers)
    }

    private static func serialized<T: Sendable>(_ work: @escaping @MainActor () async -> T) async -> T {
        let previous = notificationWork
        let next = Task {
            await previous?.value
            return await work()
        }
        notificationWork = Task { _ = await next.value }
        return await next.value
    }
}

struct LedgerSummaryReminderSettings: View {
    let facade: PennyWiseSharedFacade
    @State private var enabled: Set<LedgerSummaryCadence> = []
    @State private var updating = false
    @State private var permissionRequired = false
    @State private var schedulingFailed = false

    var body: some View {
        Form {
            Section {
                ForEach(LedgerSummaryCadence.allCases) { cadence in
                    Toggle(isOn: Binding(
                        get: { enabled.contains(cadence) },
                        set: { value in Task { await update(cadence, enabled: value) } }
                    )) {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            Text(cadence.title)
                            Text(cadence.scheduleLabel).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                if permissionRequired {
                    Button("Allow Notifications in Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                }
                if schedulingFailed {
                    Text("Couldn’t schedule the summary reminder. Try again.")
                        .foregroundStyle(.secondary)
                }
            } footer: {
                Text("iOS delivers these reminders without financial details. PennyWise calculates the summary when you open it.")
            }
        }
        .navigationTitle("Spending Summary Reminders")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(updating)
        .onAppear { refreshSelection() }
    }

    private func refreshSelection() {
        enabled = Set(LedgerSummaryCadence.allCases.filter { $0.token(profileID: facade.profileId) != nil })
    }

    @MainActor private func update(_ cadence: LedgerSummaryCadence, enabled: Bool) async {
        guard !updating else { return }
        updating = true
        defer { updating = false }
        let result = await LedgerSummaryReminders.setEnabled(enabled, cadence: cadence, facade: facade)
        permissionRequired = result == .permissionRequired
        schedulingFailed = result == .schedulingFailed
        refreshSelection()
    }
}
