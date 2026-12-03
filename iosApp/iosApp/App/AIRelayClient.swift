import Combine
import Foundation
import Security
import Shared
import SwiftUI
import UIKit

enum AIRelayAccess {
    static var isAvailable: Bool {
        #if DEBUG
        true
        #else
        (Bundle.main.object(forInfoDictionaryKey: "PennyWiseAIRelayEnabled") as? String)?.uppercased() == "YES"
        #endif
    }

    static var reviewedWritesAvailable: Bool {
        guard isAvailable else { return false }
        #if DEBUG
        return true
        #else
        return (Bundle.main.object(forInfoDictionaryKey: "PennyWiseAIReviewedWritesEnabled") as? String)?.uppercased() == "YES"
        #endif
    }
}

enum AIRelayFailure: LocalizedError {
    case invalidServer, unavailable, connection, credentials, registrationExpired, invalidResponse, rateLimited

    var errorDescription: String? {
        switch self {
        case .invalidServer: String(localized: "Enter the HTTPS address of a PennyWise relay.")
        case .unavailable: String(localized: "Open and unlock this profile to use AI access.")
        case .connection: String(localized: "The relay connection ended. Check the connection and try again.")
        case .credentials: String(localized: "Couldn’t access the relay registration on this iPhone.")
        case .registrationExpired: String(localized: "This registration has expired. Remove it and pair again.")
        case .invalidResponse: String(localized: "The relay sent an unexpected response.")
        case .rateLimited: String(localized: "The relay is busy. Try again in a minute.")
        }
    }
}

struct AIRelayServer: Codable, Equatable {
    static let standard = AIRelayServer(url: URL(string: "https://ai.pennywise.zynth.dev")!)
    let url: URL
    var connector: URL { url.appendingPathComponent("mcp") }

    init?(address: String) {
        guard var components = URLComponents(string: address.trimmingCharacters(in: .whitespacesAndNewlines)),
              let scheme = components.scheme?.lowercased(),
              let host = components.host?.lowercased(), !host.isEmpty,
              components.user == nil, components.password == nil, components.query == nil, components.fragment == nil,
              components.path.isEmpty || components.path == "/" else { return nil }
        #if DEBUG
        let loopback = ["localhost", "127.0.0.1", "[::1]", "::1"].contains(host)
        #else
        let loopback = false
        #endif
        guard scheme == "https" || (scheme == "http" && loopback) else { return nil }
        components.scheme = scheme
        components.host = host
        components.path = ""
        guard let url = components.url else { return nil }
        self.url = url
    }

    private init(url: URL) { self.url = url }

    func request(_ path: [String], method: String, credentials: AIRelayCredentials? = nil, socket: Bool = false) throws -> URLRequest {
        let endpoint = path.reduce(url) { $0.appendingPathComponent($1) }
        var components = URLComponents(url: endpoint, resolvingAgainstBaseURL: false)
        if socket { components?.scheme = endpoint.scheme == "https" ? "wss" : "ws" }
        guard let address = components?.url else { throw AIRelayFailure.invalidServer }
        var request = URLRequest(url: address)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let credentials {
            request.setValue("Device \(credentials.deviceId).\(credentials.secret)", forHTTPHeaderField: "Authorization")
        }
        return request
    }
}

struct AIRelayCredentials: Codable {
    let deviceId: String
    let secret: String

    var isValid: Bool {
        deviceId.range(of: "^[0-9a-f]{32}$", options: .regularExpression) != nil &&
            secret.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil
    }
}

private struct AIRelayRegistration: Codable {
    let endpoint: AIRelayServer
    let credentials: AIRelayCredentials

    var isValid: Bool {
        AIRelayServer(address: endpoint.url.absoluteString) == endpoint && credentials.isValid
    }
}

struct AIRelayPairing: Decodable {
    let code: String
    let expiresIn: Int
}

struct AIRelayConnection: Identifiable, Decodable {
    let id: String
    let clientName: String

    var isValid: Bool {
        (1...120).contains(id.utf8.count) &&
            id.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil
    }
}

private struct AIRelayConnections: Decodable {
    let connections: [AIRelayConnection]
}

private struct AIRelayKeychain {
    let profileID: String

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "PennyWise.AIRelay",
         kSecAttrAccount as String: profileID, kSecAttrSynchronizable as String: false]
    }

    func load() throws -> AIRelayRegistration? {
        var item = query
        item[kSecReturnData as String] = true
        item[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(item as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data,
              let registration = try? JSONDecoder().decode(AIRelayRegistration.self, from: data),
              registration.isValid else { throw AIRelayFailure.credentials }
        return registration
    }

    func save(_ registration: AIRelayRegistration) throws {
        let data = try JSONEncoder().encode(registration)
        var item = query
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(item as CFDictionary, nil)
        if status == errSecSuccess { return }
        if status == errSecDuplicateItem,
           SecItemUpdate(query as CFDictionary, [kSecValueData as String: data] as CFDictionary) == errSecSuccess { return }
        throw AIRelayFailure.credentials
    }

    func erase() throws {
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw AIRelayFailure.credentials }
    }
}

struct AIRelayCall {
    let id: String
    let name: String
    let arguments: [String: Any]

    init?(_ text: String) {
        guard let value = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              value["type"] as? String == "call",
              let id = value["id"] as? String, UUID(uuidString: id) != nil,
              let name = value["name"] as? String, (1...120).contains(name.utf8.count),
              let arguments = value["arguments"] as? [String: Any] else { return nil }
        self.id = id
        self.name = name
        self.arguments = arguments
    }

    func reply(_ result: [String: Any]) throws -> String {
        let packet: [String: Any] = ["type": "result", "id": id, "result": result]
        if JSONSerialization.isValidJSONObject(packet) {
            let data = try JSONSerialization.data(withJSONObject: packet)
            if data.count <= 512 * 1024 { return String(decoding: data, as: UTF8.self) }
        }
        let fallback: [String: Any] = [
            "type": "result", "id": id,
            "result": ["isError": true, "content": [["type": "text", "text": "Use a narrower date range or a smaller page."]]],
        ]
        return String(decoding: try JSONSerialization.data(withJSONObject: fallback), as: UTF8.self)
    }
}

private final class AIRelayDelegate: NSObject, URLSessionWebSocketDelegate, @unchecked Sendable {
    let opened: @Sendable (URLSessionWebSocketTask) -> Void

    init(opened: @escaping @Sendable (URLSessionWebSocketTask) -> Void) { self.opened = opened }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        opened(webSocketTask)
    }
}

@MainActor
final class AIRelayClient: ObservableObject {
    private static var clients: [String: AIRelayClient] = [:]

    static func forLedger(_ facade: PennyWiseSharedFacade) -> AIRelayClient {
        if let client = clients[facade.profileId] { return client }
        let client = AIRelayClient(facade: facade) { proposal in
            switch proposal {
            case let .category(category):
                let draft = try await facade.prepareRelayCategoryCreation(name: category.name, isIncome: category.isIncome)
                return AIRelayPreparedReview(proposal: proposal, details: .category(category, alreadyExists: draft.alreadyExists)) { permit in
                    do {
                        let result = try await facade.commitRelayCategoryCreation(draft: draft, isAuthorized: {
                            KotlinBoolean(value: permit.isValid)
                        })
                        if result == .created { return .applied }
                        if result == .unchanged { return .unchanged }
                        if result == .stale { return .stale }
                        return .refused
                    } catch {
                        return .refused
                    }
                }
            case let .merchantAliases(changes):
                let draft = try await facade.prepareRelayMerchantAliases(changes: changes.map {
                    SharedRelayMerchantAliasChange(merchant: $0.merchant, alias: $0.alias)
                })
                let items = draft.changes.map {
                    AIRelayMerchantAliasReviewItem(merchant: $0.merchant, previousAlias: $0.previousAlias, alias: $0.alias)
                }
                return AIRelayPreparedReview(proposal: proposal, details: .merchantAliases(items)) { permit in
                    do {
                        let result = try await facade.applyRelayMerchantAliases(draft: draft, isAuthorized: {
                            KotlinBoolean(value: permit.isValid)
                        })
                        if result == .applied {
                            await MerchantAliasStore.refreshAfterReviewedCommit(facade: facade)
                            return .applied
                        }
                        if result == .unchanged { return .unchanged }
                        if result == .stale { return .stale }
                        return .refused
                    } catch {
                        return .refused
                    }
                }
            case let .transactions(changes):
                let editor = facade.reviewedTransactionEdits()
                let draft = try await editor.prepare(changes: changes.map {
                    SharedReviewedTransactionChange(
                        id: $0.id, category: $0.category, tags: $0.tags,
                        excludedFromAnalytics: $0.excludedFromAnalytics.map { KotlinBoolean(value: $0) }
                    )
                })
                let items = draft.items.map {
                    AIRelayTransactionReviewItem(
                        id: $0.id, merchant: $0.merchant, amountMinor: $0.amountMinor, currency: $0.currency,
                        date: Date(epochMillis: $0.occurredAtEpochMillis), beforeCategory: $0.beforeCategory, category: $0.category,
                        beforeTags: $0.beforeTags, tags: $0.tags, beforeExcluded: $0.beforeExcluded,
                        excludedFromAnalytics: $0.excludedFromAnalytics?.boolValue
                    )
                }
                return AIRelayPreparedReview(proposal: proposal, details: .transactions(items)) { permit in
                    do {
                        let result = try await editor.apply(draft: draft, isAuthorized: { KotlinBoolean(value: permit.isValid) })
                        if result == .applied {
                            NotificationCenter.default.post(name: .transactionsDidPost, object: nil)
                            return .applied
                        }
                        if result == .unchanged { return .unchanged }
                        if result == .stale { return .stale }
                        return .refused
                    } catch {
                        return .refused
                    }
                }
            case let .planning(change):
                return try await preparePlanningReview(change, proposal: proposal, facade: facade)
            case let .rule(change):
                return try await prepareRuleReview(change, proposal: proposal, facade: facade)
            case let .merchantCategories(changes):
                return try await prepareMerchantCategoryReview(changes, proposal: proposal, facade: facade)
            }
        }
        clients[facade.profileId] = client
        return client
    }

    static func prepareRuleReview(
        _ change: AIRelayRuleProposal, proposal: AIRelayReviewedProposal, facade: PennyWiseSharedFacade
    ) async throws -> AIRelayPreparedReview {
        let editor = facade.reviewedRuleEdits()
        let draft = try await editor.prepare(operation: change.operation.rawValue, argumentsJson: change.argumentsJSON)
        guard draft.operation == change.operation.rawValue else { throw AIRelayFailure.invalidResponse }
        let review = AIRelayRuleReview(
            operation: change.operation, before: draft.before.map(ruleState), after: draft.after.map(ruleState),
            applyToPast: draft.applyToPast,
            historicalChanges: draft.historicalChanges.map {
                AIRelayClassificationHistoryItem(
                    id: $0.transactionId, merchant: $0.merchantName, amountMinor: $0.amountMinor, currency: $0.currency,
                    date: Date(epochMillis: $0.occurredAtEpochMillis), beforeCategory: $0.beforeCategory, afterCategory: $0.afterCategory
                )
            },
            deletedHistoryCount: Int(draft.deletedHistoryCount)
        )
        return AIRelayPreparedReview(proposal: proposal, details: .rule(review)) { permit in
            await planningResult(facade: facade) {
                try await editor.apply(draft: draft, isAuthorized: { KotlinBoolean(value: permit.isValid) })
            }
        }
    }

    private static func ruleState(_ state: SharedReviewedRuleState) -> AIRelayRuleReviewState {
        AIRelayRuleReviewState(
            id: state.id, name: state.name, priority: Int(state.priority), isEnabled: state.isEnabled,
            conditions: state.conditions.map {
                .init(field: $0.field, operatorName: $0.operatorName, value: $0.value, logicalOperator: $0.logicalOperator)
            },
            actions: state.actions.map { .init(field: $0.field, actionType: $0.actionType, value: $0.value) }
        )
    }

    private static func prepareMerchantCategoryReview(
        _ changes: [AIRelayMerchantCategoryChange], proposal: AIRelayReviewedProposal, facade: PennyWiseSharedFacade
    ) async throws -> AIRelayPreparedReview {
        let editor = facade.reviewedMerchantCategories()
        let draft = try await editor.prepare(changes: changes.map {
            SharedReviewedMerchantCategoryChange(merchant: $0.merchant, category: $0.category, fromCategory: $0.fromCategory)
        })
        let items = draft.items.map { item in
            AIRelayMerchantCategoryReviewItem(
                merchant: item.merchant, previousCategory: item.previousCategory, category: item.category,
                fromCategory: item.fromCategory, pastTransactionCount: Int(item.pastTransactionCount),
                pastTransactions: item.pastTransactions.map {
                    AIRelayClassificationHistoryItem(
                        id: $0.id, merchant: $0.merchant, amountMinor: $0.amountMinor, currency: $0.currency,
                        date: Date(epochMillis: $0.occurredAtEpochMillis), beforeCategory: item.fromCategory, afterCategory: item.category
                    )
                }
            )
        }
        return AIRelayPreparedReview(proposal: proposal, details: .merchantCategories(items)) { permit in
            do {
                let result = try await editor.apply(draft: draft, isAuthorized: { KotlinBoolean(value: permit.isValid) })
                if result == .applied {
                    notifyLedgerChange(facade: facade)
                    return .applied
                }
                if result == .unchanged { return .unchanged }
                if result == .stale { return .stale }
                return .refused
            } catch {
                return .refused
            }
        }
    }

    private static func preparePlanningReview(
        _ change: AIRelayPlanningProposal, proposal: AIRelayReviewedProposal, facade: PennyWiseSharedFacade
    ) async throws -> AIRelayPreparedReview {
        let operation = change.operation
        let currency = CurrencyManager.shared.displayCurrency
        if operation.isBudget {
            let editor = facade.reviewedBudgetEdits()
            let draft = try await editor.prepare(
                operation: operation.rawValue, argumentsJson: change.argumentsJSON, defaultCurrency: currency,
                allowsInvestmentBuckets: change.allowsInvestmentBuckets
            )
            guard draft.operation == operation.rawValue else { throw AIRelayFailure.invalidResponse }
            let review = AIRelayBudgetReview(
                operation: operation, before: draft.before.map(budgetState), after: draft.after.map(budgetState),
                deletedCategoryCount: Int(draft.deletedCategoryCount), deletedHistoryCount: Int(draft.deletedHistoryCount),
                resetsRollover: draft.resetsRollover
            )
            return AIRelayPreparedReview(proposal: proposal, details: .budget(review)) { permit in
                await planningResult(facade: facade) {
                    try await editor.apply(draft: draft, isAuthorized: { KotlinBoolean(value: permit.isValid) })
                }
            }
        }
        let editor = facade.reviewedGoalEdits()
        let draft = try await editor.prepare(operation: operation.rawValue, argumentsJson: change.argumentsJSON, defaultCurrency: currency)
        guard draft.operation == operation.rawValue else { throw AIRelayFailure.invalidResponse }
        let review = AIRelayGoalReview(operation: operation, before: draft.before.map(goalState), after: draft.after.map(goalState))
        return AIRelayPreparedReview(proposal: proposal, details: .goal(review)) { permit in
            await planningResult(facade: facade) {
                try await editor.apply(draft: draft, isAuthorized: { KotlinBoolean(value: permit.isValid) })
            }
        }
    }

    private static func planningResult(
        facade: PennyWiseSharedFacade, _ apply: @MainActor () async throws -> SharedReviewedPlanningResult
    ) async -> AIRelayReviewStatus {
        do {
            let result = try await apply()
            if result == .applied {
                notifyLedgerChange(facade: facade)
                return .applied
            }
            if result == .unchanged { return .unchanged }
            if result == .stale { return .stale }
            return .refused
        } catch {
            return .refused
        }
    }

    private static func notifyLedgerChange(facade: PennyWiseSharedFacade) {
        if facade.isCurrentProfileScope && facade.profileId == LocalProfilesStore.shared.activeProfile.id {
            NotificationCenter.default.post(name: .transactionsDidPost, object: nil)
        }
    }

    private static func budgetState(_ state: SharedReviewedBudgetState) -> AIRelayBudgetReviewState {
        AIRelayBudgetReviewState(
            id: state.id?.int64Value, name: state.name, currency: state.currency, kind: state.kind,
            limitMinor: state.limitMinor, period: state.period,
            weekStartDay: state.weekStartDay.map { Int($0.int32Value) },
            monthStartDay: state.monthStartDay.map { Int($0.int32Value) },
            startDate: state.startDate, endDate: state.endDate, rollover: state.rollover,
            categories: state.categories.map { .init(name: $0.name, limitMinor: $0.limitMinor, matchType: $0.matchType) }
        )
    }

    private static func goalState(_ state: SharedReviewedGoalState) -> AIRelayGoalReviewState {
        AIRelayGoalReviewState(
            id: state.id?.int64Value, name: state.name, currency: state.currency, targetMinor: state.targetMinor,
            alreadySavedMinor: state.alreadySavedMinor, savedMinor: state.savedMinor, dueDate: state.dueDate,
            contributionCount: Int(state.contributionCount), linkedTransactionCount: Int(state.linkedTransactionCount),
            isArchived: state.isArchived
        )
    }

    static func eraseProfile(_ profileID: String) throws {
        clients.removeValue(forKey: profileID)?.suspend()
        try AIRelayKeychain(profileID: profileID).erase()
    }

    @Published private var registration: AIRelayRegistration?
    @Published private(set) var connections: [AIRelayConnection] = []
    @Published private(set) var pairing: AIRelayPairing?
    @Published private(set) var pairingExpires: Date?
    @Published private(set) var sessionEnds: Date?
    @Published private(set) var online = false
    @Published private(set) var reviewOwner: UUID?
    @Published private(set) var reviewReady = false
    @Published private(set) var reviewVersion: AIRelayReviewedVersion?
    @Published private(set) var reviewPrompt: AIRelayReviewPrompt?
    @Published private(set) var reviewApplying = false
    @Published private(set) var busy = false
    @Published var problem: String?

    private let facade: PennyWiseSharedFacade
    private let vault: AIRelayKeychain
    private var socket: URLSessionWebSocketTask?
    private var socketSession: URLSession?
    private var sessionTasks: [Task<Void, Never>] = []
    private var sessionDeadline: TimeInterval?
    private var reviewedSession: AIRelayReviewedSession?
    private var approvalTask: Task<Void, Never>?
    private let prepareReview: AIRelayReviewedSession.Prepare
    private var reviewWatches: Set<AnyCancellable> = []
    private var reviewNotifications: [NSObjectProtocol] = []
    private var management: Task<Void, Never>?
    private var managementID: UUID?
    var server: AIRelayServer? { registration?.endpoint }

    private init(facade: PennyWiseSharedFacade, prepareReview: @escaping AIRelayReviewedSession.Prepare) {
        self.facade = facade
        self.prepareReview = prepareReview
        vault = AIRelayKeychain(profileID: facade.profileId)
    }

    private var active: Bool {
        AIRelayAccess.isAvailable && facade.isCurrentProfileScope &&
            !AppLockManager.shared.isLocked && UIApplication.shared.isProtectedDataAvailable &&
            UIApplication.shared.applicationState == .active &&
            LocalProfilesStore.shared.activeProfile.id == facade.profileId &&
            LocalProfilesStore.shared.pendingErase?.profileID != facade.profileId
    }

    func loadRegistration() {
        guard active else { return }
        do { registration = try vault.load() }
        catch { problem = AIRelayFailure.credentials.localizedDescription }
    }

    func register(address: String) {
        guard let endpoint = AIRelayServer(address: address) else {
            problem = AIRelayFailure.invalidServer.localizedDescription
            return
        }
        manage {
            guard self.registration == nil else { return }
            let data = try await self.request(endpoint, path: ["device"], method: "POST")
            let credentials = try JSONDecoder().decode(AIRelayCredentials.self, from: data)
            guard credentials.isValid else { throw AIRelayFailure.invalidResponse }
            let registration = AIRelayRegistration(endpoint: endpoint, credentials: credentials)
            try self.vault.save(registration)
            self.registration = registration
        }
    }

    func issuePairingCode() {
        manage {
            let data = try await self.request(path: ["device", "pair"], method: "POST")
            let pairing = try JSONDecoder().decode(AIRelayPairing.self, from: data)
            guard pairing.code.range(of: "^[0-9]{6}$", options: .regularExpression) != nil,
                  (1...300).contains(pairing.expiresIn) else { throw AIRelayFailure.invalidResponse }
            self.pairing = pairing
            self.pairingExpires = Date().addingTimeInterval(TimeInterval(pairing.expiresIn))
        }
    }

    func reloadConnections() {
        manage { try await self.readConnections() }
    }

    func disconnect(_ id: String) {
        guard connections.contains(where: { $0.id == id && $0.isValid }) else { return }
        if reviewedSession != nil { stop() }
        manage {
            _ = try await self.request(path: ["device", "connections", id], method: "DELETE")
            self.connections.removeAll { $0.id == id }
        }
    }

    func removeRegistration() {
        stop()
        manage {
            if self.registration != nil {
                do { _ = try await self.request(path: ["device"], method: "DELETE") }
                catch AIRelayFailure.registrationExpired {
                    // The server already discarded the identity.
                }
            }
            try self.vault.erase()
            self.registration = nil
            self.connections = []
            self.pairing = nil
            self.pairingExpires = nil
        }
    }

    func start(minutes: Int) { start(minutes: minutes, reviewedOwner: nil, version: nil) }

    func startReviewed(minutes: Int, owner: UUID, version: AIRelayReviewedVersion) {
        guard AIRelayAccess.reviewedWritesAvailable else { return }
        start(minutes: minutes, reviewedOwner: owner, version: version)
    }

    private func start(minutes: Int, reviewedOwner: UUID?, version: AIRelayReviewedVersion?) {
        guard active, !busy, socket == nil, [15, 30, 60].contains(minutes), let registration else { return }
        problem = nil
        do {
            var request = try registration.endpoint.request(["device", "connect"], method: "GET",
                                                            credentials: registration.credentials, socket: true)
            if let version { request.setValue(String(version.rawValue), forHTTPHeaderField: "X-PennyWise-Reviewed-Writes") }
            let delegate = AIRelayDelegate { [weak self] task in
                Task { @MainActor in
                    guard let self, self.socket === task, self.active else { return }
                    self.online = true
                }
            }
            let session = URLSession(configuration: Self.configuration(), delegate: delegate, delegateQueue: nil)
            let socket = session.webSocketTask(with: request)
            socket.maximumMessageSize = version?.messageSizeLimit ?? 64 * 1024
            socketSession = session
            self.socket = socket
            let duration = TimeInterval(minutes * 60)
            let deadline = ProcessInfo.processInfo.systemUptime + duration
            sessionDeadline = deadline
            sessionEnds = Date().addingTimeInterval(duration)
            if let reviewedOwner, let version {
                let review = AIRelayReviewedSession(version: version, deadline: deadline,
                                                   now: { ProcessInfo.processInfo.systemUptime }, prepare: prepareReview)
                reviewedSession = review
                reviewOwner = reviewedOwner
                reviewVersion = version
                observeReviewLifecycle(review)
            }
            socket.resume()
            sessionTasks = [
                Task { [weak self] in await self?.receive(socket) },
                Task { [weak self] in await self?.keepAlive(socket) },
                Task { [weak self] in
                    do { try await Task.sleep(for: .seconds(minutes * 60)) }
                    catch { return }
                    if self?.socket === socket { self?.stop() }
                },
            ]
            if let review = reviewedSession {
                sessionTasks.append(Task { [weak self, weak review] in
                    do { try await Task.sleep(for: .seconds(12)) }
                    catch { return }
                    guard let self, let review, self.reviewedSession === review, !review.isNegotiated else { return }
                    self.problem = Self.reviewUnavailableMessage
                    self.stop()
                })
                sessionTasks.append(Task { [weak self, weak review] in
                    while let self, let review, self.reviewedSession === review {
                        do { try await Task.sleep(for: .seconds(1)) }
                        catch { return }
                        guard self.reviewedSession === review else { return }
                        review.expire()
                        self.reviewPrompt = review.prompt
                    }
                })
            }
        } catch {
            problem = AIRelayFailure.connection.localizedDescription
        }
    }

    func stop() {
        reviewedSession?.close()
        reviewedSession = nil
        reviewOwner = nil
        reviewReady = false
        reviewVersion = nil
        reviewPrompt = nil
        reviewApplying = false
        approvalTask?.cancel()
        approvalTask = nil
        reviewWatches.removeAll()
        for observer in reviewNotifications { NotificationCenter.default.removeObserver(observer) }
        reviewNotifications.removeAll()
        sessionDeadline = nil
        socket?.cancel(with: .goingAway, reason: nil)
        socketSession?.invalidateAndCancel()
        socket = nil
        socketSession = nil
        for task in sessionTasks { task.cancel() }
        sessionTasks = []
        online = false
        sessionEnds = nil
    }

    func suspend() {
        stop()
        management?.cancel()
        management = nil
        managementID = nil
        busy = false
        registration = nil
        connections = []
        pairing = nil
        pairingExpires = nil
        problem = nil
    }

    private func replyAllowed(_ task: URLSessionWebSocketTask) -> Bool {
        socket === task && active && !Task.isCancelled && (sessionDeadline ?? 0) > ProcessInfo.processInfo.systemUptime &&
            (reviewedSession?.lifecyclePermit.isValid ?? true)
    }

    private func receive(_ socket: URLSessionWebSocketTask) async {
        do {
            while replyAllowed(socket) {
                let message = try await socket.receive()
                guard replyAllowed(socket) else { break }
                guard case .string(let text) = message else { continue }
                if let review = reviewedSession, let frame = AIRelayReviewedFrame(text) {
                    try await handleReviewed(frame, review: review, socket: socket)
                    continue
                }
                if let review = reviewedSession, !review.isNegotiated { continue }
                guard let call = AIRelayCall(text) else { continue }
                let result = await LedgerRelayTools.result(name: call.name, arguments: call.arguments, facade: facade)
                guard replyAllowed(socket) else { break }
                try await socket.send(.string(try call.reply(result)))
            }
        } catch {
            if replyAllowed(socket) {
                problem = reviewedSession != nil && !reviewReady
                    ? Self.reviewUnavailableMessage
                    : AIRelayFailure.connection.localizedDescription
            }
        }
        if self.socket === socket { stop() }
    }

    private static var reviewUnavailableMessage: String {
        String(localized: "Couldn’t start a reviewed session. Check relay support or start a read-only session.")
    }

    private func handleReviewed(_ frame: AIRelayReviewedFrame, review: AIRelayReviewedSession, socket: URLSessionWebSocketTask) async throws {
        guard replyAllowed(socket), reviewedSession === review else { return }
        switch frame {
        case let .ready(session, version):
            review.negotiate(session: session, version: version)
            reviewReady = review.isNegotiated
        case let .propose(route, grant, key, proposal):
            guard review.matches(route) else { return }
            let reply = await review.stage(route: route, grant: grant, key: key, proposal: proposal)
            guard replyAllowed(socket), reviewedSession === review, review.matches(route) else { return }
            try await socket.send(.string(try reply.packet(for: route, staging: true)))
            reviewPrompt = review.prompt
        case let .acknowledge(route, operation):
            review.acknowledge(route: route, operation: operation)
            reviewPrompt = review.prompt
        case let .status(route, grant, operation):
            guard review.matches(route) else { return }
            let reply = review.status(route: route, grant: grant, operation: operation)
            try await socket.send(.string(try reply.packet(for: route, staging: false)))
            reviewPrompt = review.prompt
        }
    }

    func stopReviewed(owner: UUID) {
        if reviewOwner == owner { stop() }
    }

    func rejectReview(_ id: String, owner: UUID) {
        guard reviewOwner == owner, let socket, replyAllowed(socket), let review = reviewedSession else { return }
        review.reject(operation: id)
        reviewPrompt = review.prompt
    }

    func approveReview(_ id: String, owner: UUID, confirmedDeletion: Bool = false) {
        guard reviewOwner == owner, approvalTask == nil, let socket, replyAllowed(socket),
              let review = reviewedSession, let prompt = review.prompt, prompt.id == id,
              prompt.details.isFullyVisible(hidingAmounts: AmountPrivacy.isHidden),
              !prompt.details.requiresDestructiveConfirmation || confirmedDeletion else { return }
        approvalTask = Task { [weak self, weak review] in
            guard let self, let review, self.reviewedSession === review else { return }
            defer {
                if self.reviewedSession === review {
                    self.reviewApplying = false
                    self.approvalTask = nil
                    self.reviewPrompt = review.prompt
                }
            }
            guard self.replyAllowed(socket), let prompt = review.prompt, prompt.id == id,
                  prompt.details.isFullyVisible(hidingAmounts: AmountPrivacy.isHidden) else { return }
            await review.approve(operation: id, confirmedDeletion: confirmedDeletion) {
                self.reviewApplying = true
                self.reviewPrompt = nil
            }
        }
    }

    private func observeReviewLifecycle(_ review: AIRelayReviewedSession) {
        let permit = review.lifecyclePermit
        let invalidate: @Sendable () -> Void = { [weak self, weak review] in
            permit.revoke()
            Task { @MainActor in
                guard let self, let review, self.reviewedSession === review else { return }
                self.stop()
            }
        }
        for name in [UIApplication.willResignActiveNotification, UIApplication.protectedDataWillBecomeUnavailableNotification,
                     UIScene.willDeactivateNotification, UIScene.didDisconnectNotification] {
            let observer = NotificationCenter.default.addObserver(forName: name, object: nil, queue: nil) { _ in invalidate() }
            reviewNotifications.append(observer)
        }
        let profile = facade.profileId
        LocalProfilesStore.shared.$catalog.sink { if $0.active.id != profile { invalidate() } }.store(in: &reviewWatches)
        LocalProfilesStore.shared.$pendingErase.sink { if $0?.profileID == profile { invalidate() } }.store(in: &reviewWatches)
        AppLockManager.shared.$isLocked.sink { if $0 { invalidate() } }.store(in: &reviewWatches)
    }

    private func keepAlive(_ socket: URLSessionWebSocketTask) async {
        do {
            while replyAllowed(socket) {
                try await Task.sleep(for: .seconds(20))
                guard replyAllowed(socket) else { break }
                try await socket.send(.string("ping"))
            }
        } catch {
            if replyAllowed(socket) { problem = AIRelayFailure.connection.localizedDescription }
        }
        if self.socket === socket { stop() }
    }

    private func manage(_ operation: @escaping @MainActor () async throws -> Void) {
        guard active, !busy else { return }
        busy = true
        problem = nil
        let id = UUID()
        managementID = id
        management = Task { [weak self] in
            guard let self else { return }
            defer {
                if self.managementID == id {
                    self.busy = false
                    self.managementID = nil
                    self.management = nil
                }
            }
            do { try await operation() }
            catch {
                if self.active, self.managementID == id, !Task.isCancelled {
                    self.problem = (error as? AIRelayFailure ?? .connection).localizedDescription
                }
            }
        }
    }

    private func readConnections() async throws {
        let data = try await request(path: ["device", "connections"], method: "GET")
        let list = try JSONDecoder().decode(AIRelayConnections.self, from: data).connections
        guard list.allSatisfy(\.isValid), Set(list.map(\.id)).count == list.count else { throw AIRelayFailure.invalidResponse }
        connections = list
    }

    private func request(path: [String], method: String) async throws -> Data {
        guard let registration else { throw AIRelayFailure.registrationExpired }
        return try await request(registration.endpoint, path: path, method: method, credentials: registration.credentials)
    }

    private func request(_ endpoint: AIRelayServer, path: [String], method: String, credentials: AIRelayCredentials? = nil) async throws -> Data {
        guard active, !Task.isCancelled else { throw AIRelayFailure.unavailable }
        let request = try endpoint.request(path, method: method, credentials: credentials)
        let session = URLSession(configuration: Self.configuration(), delegate: AIRelayDelegate { _ in }, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse else { throw AIRelayFailure.invalidResponse }
        switch http.statusCode {
        case 200...299: break
        case 401: throw AIRelayFailure.registrationExpired
        case 429: throw AIRelayFailure.rateLimited
        default: throw AIRelayFailure.connection
        }
        var data = Data()
        for try await byte in bytes {
            guard data.count < 128 * 1024 else { throw AIRelayFailure.invalidResponse }
            data.append(byte)
        }
        guard active, !Task.isCancelled else { throw AIRelayFailure.unavailable }
        return data
    }

    private static func configuration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 65 * 60
        return configuration
    }
}

extension AIRelayReviewDetails {
    func isFullyVisible(hidingAmounts: Bool) -> Bool {
        guard hidingAmounts else { return true }
        switch self {
        case .category: return true
        case .transactions, .budget, .goal: return false
        case let .rule(review):
            return review.historicalChanges.isEmpty && [review.before, review.after].compactMap { $0 }.allSatisfy { state in
                !state.conditions.contains { $0.field == "AMOUNT" } && state.visibleLabels.allSatisfy(Self.unmasked)
            }
        case let .merchantCategories(items):
            return items.allSatisfy { $0.pastTransactions.isEmpty && $0.visibleLabels.allSatisfy(Self.unmasked) }
        case let .merchantAliases(items):
            return items.allSatisfy { item in
                [item.merchant, item.previousAlias, item.alias].compactMap { $0 }.allSatisfy { name in
                    Self.unmasked(name)
                }
            }
        }
    }

    private static func unmasked(_ value: String) -> Bool {
        AmountPrivacy.maskAmounts(in: value, hidden: true) == value
    }
}

struct AIRelayLifecycle: ViewModifier {
    let facade: PennyWiseSharedFacade
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var lock = AppLockManager.shared

    func body(content: Content) -> some View {
        content
            .onChange(of: phase) { if $0 != .active { suspend() } }
            .onChange(of: lock.isLocked) { if $0 { suspend() } }
            .onDisappear { suspend() }
    }

    private func suspend() {
        if AIRelayAccess.isAvailable { AIRelayClient.forLedger(facade).suspend() }
    }
}
