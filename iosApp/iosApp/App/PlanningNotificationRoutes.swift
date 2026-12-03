import Combine
import Foundation
import UIKit
import UserNotifications

struct PlanningNotificationLink: Sendable {
    enum Destination: String, Sendable {
        case budgets, bills
        case savedTransaction = "saved_transaction"

        fileprivate func appDestination(identifier: String, profileID: String) -> AppDestination? {
            let prefix = switch self {
            case .budgets: BudgetAlerts.notificationPrefix(profileID)
            case .bills: SubscriptionReminders.notificationPrefix(profileID: profileID)
            case .savedTransaction: BankSmsImport.notificationPrefix(profileID)
            }
            guard identifier.hasPrefix(prefix) else { return nil }
            let suffix = String(identifier.dropFirst(prefix.count))
            switch self {
            case .budgets, .savedTransaction:
                guard let token = UUID(uuidString: suffix), token.uuidString == suffix else { return nil }
                return self == .budgets ? .financialWidget(.budgets) : .savedTransactionNotification(token)
            case .bills:
                guard let id = Int64(suffix), id > 0, String(id) == suffix else { return nil }
                return .financialWidget(.bills)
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
              let route = destination.appDestination(identifier: identifier, profileID: activeProfileID) else { return nil }
        return AppNavigationRequest(destination: route, profileID: activeProfileID, notificationScope: scope)
    }
}

/// Targets live only in this installation. System notifications hold the generated
/// request token, never a row ID, message fingerprint, amount, or merchant.
@MainActor
enum SavedTransactionNotificationTargets {
    private struct Target: Codable {
        let token: UUID
        let transactionID: Int64
    }

    private static let storageKey = "savedTransactionNotificationTargetsV1"
    private static let limit = 128

    static func register(
        token: UUID, transactionID: Int64, profileID: String, defaults: UserDefaults = .standard
    ) -> [String: String]? {
        guard transactionID > 0 else { return nil }
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        var recent = targets(key: key, defaults: defaults)
        guard !recent.contains(where: { $0.token == token }) else { return nil }
        recent.append(Target(token: token, transactionID: transactionID))
        guard let encoded = try? JSONEncoder().encode(Array(recent.suffix(limit))) else { return nil }
        defaults.set(encoded, forKey: key)
        return PlanningNotificationLink.metadata(for: .savedTransaction, profileID: profileID, defaults: defaults)
    }

    static func transactionID(for token: UUID, profileID: String, defaults: UserDefaults = .standard) -> Int64? {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        return targets(key: key, defaults: defaults).first { $0.token == token }?.transactionID
    }

    static func remove(token: UUID, profileID: String, defaults: UserDefaults = .standard) {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        var remaining = targets(key: key, defaults: defaults)
        guard let index = remaining.firstIndex(where: { $0.token == token }) else { return }
        remaining.remove(at: index)
        if remaining.isEmpty {
            defaults.removeObject(forKey: key)
        } else if let encoded = try? JSONEncoder().encode(remaining) {
            defaults.set(encoded, forKey: key)
        }
    }

    static func clear(profileID: String, defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: LocalProfilePreferences.key(storageKey, profileId: profileID))
    }

    private static func targets(key: String, defaults: UserDefaults) -> [Target] {
        guard let bytes = defaults.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([Target].self, from: bytes)) ?? []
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
