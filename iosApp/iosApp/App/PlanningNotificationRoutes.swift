import Combine
import Foundation
import UIKit
import UserNotifications

struct PlanningNotificationLink: Sendable {
    enum Destination: String, Sendable {
        case budgets, bills

        fileprivate var appDestination: AppDestination {
            switch self {
            case .budgets: .financialWidget(.budgets)
            case .bills: .financialWidget(.bills)
            }
        }

        fileprivate func matches(identifier: String, profileID: String) -> Bool {
            let prefix = switch self {
            case .budgets: BudgetAlerts.notificationPrefix(profileID)
            case .bills: SubscriptionReminders.notificationPrefix(profileID: profileID)
            }
            guard identifier.hasPrefix(prefix) else { return false }
            let suffix = String(identifier.dropFirst(prefix.count))
            switch self {
            case .budgets:
                return UUID(uuidString: suffix)?.uuidString == suffix
            case .bills:
                guard let id = Int64(suffix) else { return false }
                return id > 0 && String(id) == suffix
            }
        }
    }

    private static let routeKey = "pennywisePlanningRoute"
    private static let scopeKey = "pennywisePlanningScope"
    private static let storageKey = "planningNotificationScopeV1"

    private let destination: Destination
    private let scope: UUID

    init?(actionIdentifier: String, isLocal: Bool, userInfo: [AnyHashable: Any]) {
        guard actionIdentifier == UNNotificationDefaultActionIdentifier, isLocal,
              userInfo.count == 2, let rawRoute = userInfo[Self.routeKey] as? String,
              let destination = Destination(rawValue: rawRoute),
              let rawScope = userInfo[Self.scopeKey] as? String,
              let scope = UUID(uuidString: rawScope), scope.uuidString == rawScope else { return nil }
        self.destination = destination
        self.scope = scope
    }

    /// Keeps a notification bound to the original ledger even after a relaunch.
    /// The installation-local generation is intentionally outside native backups.
    @MainActor
    static func metadata(for destination: Destination, profileID: String, defaults: UserDefaults = .standard) -> [String: String] {
        let scope: UUID
        if let existing = currentScope(profileID: profileID, defaults: defaults) {
            scope = existing
        } else {
            scope = UUID()
            defaults.set(scope.uuidString, forKey: LocalProfilePreferences.key(storageKey, profileId: profileID))
        }
        return [routeKey: destination.rawValue, scopeKey: scope.uuidString]
    }

    static func currentScope(profileID: String, defaults: UserDefaults = .standard) -> UUID? {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        return defaults.string(forKey: key).flatMap(UUID.init(uuidString:))
    }

    @MainActor
    static func retireScope(profileID: String, defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: LocalProfilePreferences.key(storageKey, profileId: profileID))
    }

    func navigationRequest(
        identifier: String, activeProfileID: String, erasingProfileID: String?, defaults: UserDefaults = .standard
    ) -> AppNavigationRequest? {
        guard activeProfileID != erasingProfileID,
              scope == Self.currentScope(profileID: activeProfileID, defaults: defaults),
              destination.matches(identifier: identifier, profileID: activeProfileID) else { return nil }
        return AppNavigationRequest(destination: destination.appDestination, profileID: activeProfileID, notificationScope: scope)
    }
}

@MainActor
final class PlanningNotificationRequests: ObservableObject {
    static let shared = PlanningNotificationRequests()
    @Published private(set) var pending: AppNavigationRequest?

    func stage(_ link: PlanningNotificationLink, identifier: String) {
        let profiles = LocalProfilesStore.shared
        if let request = link.navigationRequest(
            identifier: identifier, activeProfileID: profiles.activeProfile.id, erasingProfileID: profiles.pendingErase?.profileID
        ) {
            pending = request
        }
    }

    func consume(_ request: AppNavigationRequest) {
        if pending?.id == request.id { pending = nil }
    }

    func discard(profileID: String) {
        if pending?.profileID == profileID { pending = nil }
    }
}

final class PlanningNotificationAppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, willFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping @Sendable () -> Void
    ) {
        let request = response.notification.request
        let identifier = request.identifier
        let link = PlanningNotificationLink(
            actionIdentifier: response.actionIdentifier, isLocal: !(request.trigger is UNPushNotificationTrigger),
            userInfo: request.content.userInfo
        )
        Task { @MainActor in
            // UIKit can update the scene snapshot when the response completes.
            defer { completionHandler() }
            if let link {
                PlanningNotificationRequests.shared.stage(link, identifier: identifier)
            }
        }
    }
}
