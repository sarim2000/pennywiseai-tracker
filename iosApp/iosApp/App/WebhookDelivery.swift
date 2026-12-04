import Foundation
import Security
import Shared
import SwiftUI

enum WebhookAccess {
    /// Store builds require an explicit release setting after the integration policy is approved.
    static var isAvailable: Bool {
        #if DEBUG
        true
        #else
        (Bundle.main.object(forInfoDictionaryKey: "PennyWiseWebhookDeliveryEnabled") as? String)?.uppercased() == "YES"
        #endif
    }
}

enum WebhookDeliveryFailure: LocalizedError {
    case unavailable, invalidConfiguration, couldNotSave, credentials, requestFailed, http(Int)

    var errorDescription: String? {
        switch self {
        case .unavailable: String(localized: "Open and unlock this profile before sending.")
        case .invalidConfiguration: String(localized: "Check the URL, date range, and headers.")
        case .couldNotSave: String(localized: "PennyWise couldn’t save the webhook settings.")
        case .credentials: String(localized: "PennyWise couldn’t access the saved headers.")
        case .requestFailed: String(localized: "PennyWise couldn’t reach the receiver.")
        case let .http(code): String(localized: "The receiver returned HTTP \(code).")
        }
    }
}

/// Ephemeral foreground requests with no cookies or caching and explicit redirect rules.
struct WebhookHTTPClient: Sendable {
    struct Response: Sendable {
        let status: Int
        let retryAfter: TimeInterval?
    }

    let send: @Sendable (URLRequest) async throws -> Response

    static let live = Self { request in
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 15
        configuration.timeoutIntervalForResource = 30
        let session = URLSession(configuration: configuration, delegate: WebhookRedirectRules(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (_, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse else { throw WebhookDeliveryFailure.requestFailed }
        return Response(status: http.statusCode, retryAfter: http.value(forHTTPHeaderField: "Retry-After").flatMap(Double.init))
    }

    func deliver(_ request: URLRequest, canSend: @Sendable () async -> Bool) async throws -> Int {
        for attempt in 0...3 {
            try Task.checkCancellation()
            guard await canSend() else { throw WebhookDeliveryFailure.unavailable }
            let response: Response
            do {
                response = try await send(request)
            } catch {
                try Task.checkCancellation()
                guard attempt < 3 else { throw WebhookDeliveryFailure.requestFailed }
                try await Task.sleep(for: .seconds(1 << attempt))
                continue
            }
            if (200...299).contains(response.status) { return response.status }
            guard attempt < 3, response.status == 429 || (500...599).contains(response.status) else {
                throw WebhookDeliveryFailure.http(response.status)
            }
            let wait = response.retryAfter.flatMap { $0.isFinite && $0 > 0 ? min($0, 30) : nil } ?? Double(1 << attempt)
            try await Task.sleep(for: .seconds(wait))
        }
        throw WebhookDeliveryFailure.requestFailed
    }
}

final class WebhookRedirectRules: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private var hops = 0 // URLSession supplies a serial delegate queue for this single request.

    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        hops += 1
        guard let original = task.originalRequest, let current = task.currentRequest, hops <= 5 else {
            completionHandler(nil)
            return
        }
        completionHandler(Self.redirect(original: original, current: current, proposed: request, status: response.statusCode, hops: hops))
    }

    static func redirect(original: URLRequest, current: URLRequest, proposed: URLRequest, status: Int, hops: Int) -> URLRequest? {
        guard hops <= 5, current.httpMethod == "POST", let source = current.url, let target = proposed.url,
              WebhookDestination.validatedURL(target.absoluteString) == target else { return nil }
        if [301, 307, 308].contains(status), sameOrigin(source, target) {
            var retained = original
            retained.url = target
            return retained
        }
        if [302, 303].contains(status), hops == 1, source.scheme == "https", target.scheme == "https",
           source.host == "script.google.com", target.host == "script.googleusercontent.com",
           (source.port == nil || source.port == 443), (target.port == nil || target.port == 443),
           source.pathComponents.count == 5, source.path.hasPrefix("/macros/s/"), source.path.hasSuffix("/exec"),
           target.path == "/macros/echo" {
            // Apps Script delivers its result from this endpoint. Never forward the POST or custom headers.
            return URLRequest(url: target, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
        }
        return nil
    }

    private static func sameOrigin(_ left: URL, _ right: URL) -> Bool {
        func port(_ url: URL) -> Int { url.port ?? (url.scheme == "https" ? 443 : 80) }
        return left.scheme?.lowercased() == right.scheme?.lowercased() &&
            left.host?.lowercased() == right.host?.lowercased() && port(left) == port(right)
    }
}

struct WebhookStatus: Identifiable, Codable {
    var id = UUID()
    let destinationId: UUID
    let date: Date
    let test: Bool
    let success: Bool
    let message: String
    var httpStatus: Int?
}

private struct WebhookProgress: Codable {
    // A nil acknowledgement is stored as an empty string after a send starts. An interrupted send can be replayed.
    var transactions: [String: String] = [:]
    var lastSuccess: Date?
    var lastAttempt: Date?
}

private struct WebhookState: Codable {
    var destinations: [WebhookDestination] = []
    var history: [WebhookStatus] = []
    var progress: [String: WebhookProgress] = [:]
}

private struct WebhookVault {
    let profileID: String

    private var service: String { "\(Bundle.main.bundleIdentifier ?? "PennyWise").webhooks.\(profileID)" }
    private func key(_ id: UUID) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: id.uuidString]
    }

    func read(_ id: UUID) throws -> [WebhookHeaderValue] {
        var query = key(id)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var output: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &output)
        guard status != errSecItemNotFound else { return [] }
        guard status == errSecSuccess, let data = output as? Data,
              let headers = try? JSONDecoder().decode([WebhookHeaderValue].self, from: data),
              WebhookHeaderValue.validate(headers) else { throw WebhookDeliveryFailure.credentials }
        return headers
    }

    func write(_ headers: [WebhookHeaderValue], id: UUID) throws {
        let query = key(id)
        let value = try JSONEncoder().encode(headers)
        let status = SecItemUpdate(query as CFDictionary, [kSecValueData as String: value] as CFDictionary)
        if status == errSecSuccess { return }
        if status == errSecItemNotFound {
            var item = query
            item[kSecValueData as String] = value
            item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            if SecItemAdd(item as CFDictionary, nil) == errSecSuccess { return }
        }
        throw WebhookDeliveryFailure.credentials
    }

    func erase(_ id: UUID? = nil) throws {
        let query: [String: Any] = id.map(key) ?? [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw WebhookDeliveryFailure.credentials }
    }
}

@MainActor
final class WebhookDelivery: ObservableObject {
    private static var services: [String: WebhookDelivery] = [:]

    static func forLedger(_ facade: PennyWiseSharedFacade) -> WebhookDelivery {
        if let service = services[facade.profileId], service.facade === facade { return service }
        let service = Self(facade: facade)
        services[facade.profileId] = service
        return service
    }

    static func eraseProfile(_ facade: PennyWiseSharedFacade) throws {
        services.removeValue(forKey: facade.profileId)?.cancel()
        try WebhookVault(profileID: facade.profileId).erase()
        let directory = directory(for: facade.profileId)
        if FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.removeItem(at: directory)
        }
    }

    @Published private var state: WebhookState
    @Published private(set) var sending: UUID?
    @Published var feedback: String?
    private let facade: PennyWiseSharedFacade
    private let vault: WebhookVault
    private let url: URL
    private var delivery: Task<Void, Never>?

    var destinations: [WebhookDestination] { state.destinations }
    var history: [WebhookStatus] { state.history }

    private init(facade: PennyWiseSharedFacade) {
        self.facade = facade
        self.vault = WebhookVault(profileID: facade.profileId)
        self.url = Self.directory(for: facade.profileId).appendingPathComponent("state.json")
        if let data = try? Data(contentsOf: url), let saved = try? JSONDecoder().decode(WebhookState.self, from: data) {
            state = saved
        } else {
            state = WebhookState()
        }
    }

    private static func directory(for profileID: String) -> URL {
        URL.applicationSupportDirectory.appendingPathComponent("WebhookDestinations", isDirectory: true)
            .appendingPathComponent(profileID, isDirectory: true)
    }

    func headers(for destination: UUID) throws -> [WebhookHeaderValue] {
        guard canSend else { throw WebhookDeliveryFailure.unavailable }
        return try vault.read(destination)
    }

    func save(_ destination: WebhookDestination, headers: [WebhookHeaderValue]) throws {
        guard canSend, sending == nil, destination.isValid, WebhookHeaderValue.validate(headers) else {
            throw WebhookDeliveryFailure.invalidConfiguration
        }
        let old = try vault.read(destination.id)
        try vault.write(headers, id: destination.id)
        var next = state
        let key = destination.id.uuidString
        if let index = next.destinations.firstIndex(where: { $0.id == destination.id }) {
            let previous = next.destinations[index]
            if previous.endpoint != destination.endpoint || previous.currency != destination.currency {
                next.progress.removeValue(forKey: key)
            } else if previous.range != destination.range || previous.sections != destination.sections {
                next.progress[key]?.lastSuccess = nil
            }
            next.destinations[index] = destination
        } else {
            next.destinations.append(destination)
        }
        do { try persist(next) } catch {
            try? vault.write(old, id: destination.id)
            throw error
        }
    }

    func remove(_ destination: UUID) throws {
        guard canSend, sending == nil else { throw WebhookDeliveryFailure.unavailable }
        var next = state
        next.destinations.removeAll { $0.id == destination }
        next.history.removeAll { $0.destinationId == destination }
        next.progress.removeValue(forKey: destination.uuidString)
        try persist(next)
        try vault.erase(destination)
    }

    func start(_ destination: WebhookDestination, synthetic: Bool) {
        guard delivery == nil, canSend, state.destinations.contains(destination), destination.isValid else { return }
        sending = destination.id
        feedback = nil
        delivery = Task { await perform(destination, synthetic: synthetic) }
    }

    func cancel() { delivery?.cancel() }

    func catchUp() {
        guard delivery == nil, canSend else { return }
        let now = Date.now
        if let due = state.destinations.first(where: { item in
            guard let hours = item.automaticHours else { return false }
            guard let attempted = state.progress[item.id.uuidString]?.lastAttempt else { return true }
            return attempted > now || now.timeIntervalSince(attempted) >= Double(hours) * 3_600
        }) {
            start(due, synthetic: false)
        }
    }

    private var canSend: Bool {
        WebhookAccess.isAvailable && facade.isCurrentProfileScope &&
            !LocalProfilePreferences.isErasePending(facade.profileId) &&
            PennyWiseSharedFacade.companion.shared.profileId == facade.profileId &&
            UIApplication.shared.applicationState == .active && UIApplication.shared.isProtectedDataAvailable &&
            !AppLockManager.shared.isLocked
    }

    private func perform(_ destination: WebhookDestination, synthetic: Bool) async {
        defer {
            delivery = nil
            sending = nil
        }
        let now = Date.now
        let key = destination.id.uuidString
        let previous = state.progress[key] ?? WebhookProgress()
        let range = destination.range.dates(
            now: now, calendar: .current, from: destination.customStart, through: destination.customEnd, lastSuccess: previous.lastSuccess
        )
        var http: Int?
        do {
            if !synthetic {
                var next = state
                next.progress[key, default: WebhookProgress()].lastAttempt = now
                try persist(next)
            }
            let headers = try vault.read(destination.id)
            let needsTransactions = destination.sections.contains(.transactions) || destination.sections.contains(.summary)
            let ledger: SharedWebhookLedger?
            if synthetic {
                ledger = nil
            } else {
                ledger = try await facade.captureWebhookLedger(
                    currency: destination.currency,
                    from: destination.range == .incremental ? Date.distantPast.epochMillis : range.0.epochMillis,
                    through: range.1.epochMillis, capturedAt: now.epochMillis, needsTransactions: needsTransactions,
                    needsBudgets: destination.sections.contains(.budgets), needsAccounts: destination.sections.contains(.accounts),
                    needsSubscriptions: destination.sections.contains(.subscriptions)
                )
            }
            guard canSend, !Task.isCancelled else { throw CancellationError() }
            let appVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
            let plan = try WebhookPayloadPlan.make(destination: destination, ledger: ledger, previous: previous.transactions,
                                                  dateRange: range, now: now, test: synthetic, appVersion: appVersion,
                                                  replayingRetainedRows: destination.range == .incremental && range.0 == .distantPast)
            for batch in plan.batches {
                try Task.checkCancellation()
                guard canSend else { throw CancellationError() }
                if !synthetic {
                    var next = state
                    for transaction in batch.transactions where transaction.fingerprint != nil {
                        if next.progress[key]?.transactions[transaction.id] == nil {
                            next.progress[key, default: WebhookProgress()].transactions[transaction.id] = ""
                        }
                    }
                    try persist(next)
                }
                var request = URLRequest(url: destination.endpoint)
                request.httpMethod = "POST"
                request.httpBody = batch.body
                request.setValue("application/json", forHTTPHeaderField: "Content-Type")
                headers.forEach { request.setValue($0.value, forHTTPHeaderField: $0.name) }
                http = try await WebhookHTTPClient.live.deliver(request) { [weak self] in await self?.canSend == true }
                guard canSend, !Task.isCancelled else { throw CancellationError() }
                if !synthetic {
                    var next = state
                    for transaction in batch.transactions {
                        next.progress[key, default: WebhookProgress()].transactions[transaction.id] = transaction.fingerprint
                    }
                    try persist(next)
                }
            }
            var next = state
            if !synthetic { next.progress[key, default: WebhookProgress()].lastSuccess = now }
            let message = plan.batches.count == 1 ? String(localized: "Delivered one batch.") :
                String(localized: "Delivered \(plan.batches.count) batches.")
            append(WebhookStatus(destinationId: destination.id, date: now, test: synthetic, success: true, message: message,
                                 httpStatus: http), to: &next)
            try persist(next)
        } catch is CancellationError {
            return
        } catch {
            guard canSend, !Task.isCancelled else { return }
            var next = state
            let fallback = String(localized: "PennyWise couldn’t prepare the data for delivery.")
            let message = (error as? WebhookDeliveryFailure)?.errorDescription ??
                ((error as? WebhookPayloadFailure) == .overLimit ? String(localized: "A webhook record exceeds the receiver’s size limit.") : fallback)
            let status: Int?
            if case let WebhookDeliveryFailure.http(code) = error { status = code } else { status = http }
            append(WebhookStatus(destinationId: destination.id, date: now, test: synthetic, success: false, message: message,
                                 httpStatus: status), to: &next)
            do { try persist(next) } catch { feedback = message }
        }
    }

    private func append(_ item: WebhookStatus, to next: inout WebhookState) {
        next.history = Array(([item] + next.history).prefix(100))
    }

    private func persist(_ next: WebhookState) throws {
        do {
            var folder = url.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var attributes = URLResourceValues()
            attributes.isExcludedFromBackup = true
            try folder.setResourceValues(attributes)
            try JSONEncoder().encode(next).write(to: url, options: [.atomic, .completeFileProtection])
            state = next
        } catch {
            throw WebhookDeliveryFailure.couldNotSave
        }
    }
}

struct WebhookLifecycle: ViewModifier {
    let facade: PennyWiseSharedFacade
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var lock = AppLockManager.shared
    @AppStorage("hasCompletedOnboarding") private var onboarded = false

    func body(content: Content) -> some View {
        let active = WebhookAccess.isAvailable && onboarded && phase == .active && !lock.isLocked
        content
            .task(id: active) {
                guard active else { return }
                let delivery = WebhookDelivery.forLedger(facade)
                while !Task.isCancelled {
                    delivery.catchUp()
                    try? await Task.sleep(for: .seconds(60))
                }
            }
            .onChange(of: active) { if !$0 { WebhookDelivery.forLedger(facade).cancel() } }
            .onDisappear { WebhookDelivery.forLedger(facade).cancel() }
    }
}
