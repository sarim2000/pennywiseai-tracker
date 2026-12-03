import CoreFoundation
import Foundation

struct AIRelayCategoryProposal: Equatable, Sendable {
    let name: String
    let isIncome: Bool

    init?(arguments: [String: Any]) {
        guard Set(arguments.keys).isSubset(of: ["name", "is_income"]),
              let raw = arguments["name"] as? String, raw.utf8.count <= 120,
              raw.unicodeScalars.allSatisfy(AIRelayReviewText.allowed) else { return nil }
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping
        guard (1...120).contains(name.utf8.count) else { return nil }
        let isIncome: Bool
        if let rawKind = arguments["is_income"] {
            guard let kind = rawKind as? NSNumber, CFGetTypeID(kind) == CFBooleanGetTypeID() else { return nil }
            isIncome = kind.boolValue
        } else {
            isIncome = false
        }
        self.name = name
        self.isIncome = isIncome
    }

}

enum AIRelayReviewText {
    static func allowed(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .control, .format, .lineSeparator, .paragraphSeparator: false
        default: true
        }
    }
}

struct AIRelayMerchantAliasChange: Equatable, Sendable {
    let merchant: String
    let alias: String

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.merchant.utf8.elementsEqual(rhs.merchant.utf8) && lhs.alias.utf8.elementsEqual(rhs.alias.utf8)
    }
}

struct AIRelayMerchantAliasReviewItem: Equatable {
    let merchant: String
    let previousAlias: String?
    let alias: String?

    func matches(_ requested: AIRelayMerchantAliasChange) -> Bool {
        merchant.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().utf8.elementsEqual(requested.merchant.lowercased().utf8) &&
            (alias ?? "").utf8.elementsEqual(requested.alias.utf8) &&
            merchant.unicodeScalars.allSatisfy(AIRelayReviewText.allowed) &&
            (previousAlias ?? "").unicodeScalars.allSatisfy(AIRelayReviewText.allowed)
    }
}

enum AIRelayReviewedVersion: Int {
    case categories = 2
    case categoriesAndAliases = 3
}

enum AIRelayReviewedProposal: Equatable, Sendable {
    case category(AIRelayCategoryProposal)
    case merchantAliases([AIRelayMerchantAliasChange])

    init?(name: String, arguments: [String: Any], version: AIRelayReviewedVersion) {
        switch name {
        case "create_category":
            guard let proposal = AIRelayCategoryProposal(arguments: arguments) else { return nil }
            self = .category(proposal)
        case "set_merchant_aliases" where version == .categoriesAndAliases:
            guard Set(arguments.keys) == ["aliases"], let rows = arguments["aliases"] as? [[String: Any]],
                  (1...20).contains(rows.count) else { return nil }
            var changes: [AIRelayMerchantAliasChange] = []
            var seen = Set<Data>()
            for row in rows {
                guard Set(row.keys) == ["merchant", "alias"],
                      let rawMerchant = row["merchant"] as? String, let rawAlias = row["alias"] as? String,
                      rawMerchant.utf16.count <= 100, rawAlias.utf16.count <= 100,
                      rawMerchant.unicodeScalars.allSatisfy(AIRelayReviewText.allowed),
                      rawAlias.unicodeScalars.allSatisfy(AIRelayReviewText.allowed) else { return nil }
                let merchant = rawMerchant.trimmingCharacters(in: .whitespacesAndNewlines)
                let alias = rawAlias.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !merchant.isEmpty, rawAlias.isEmpty || !alias.isEmpty,
                      seen.insert(Data(merchant.lowercased().utf8)).inserted else { return nil }
                changes.append(AIRelayMerchantAliasChange(merchant: merchant, alias: alias))
            }
            self = .merchantAliases(changes)
        default:
            return nil
        }
    }

    func isSupported(in version: AIRelayReviewedVersion) -> Bool {
        switch self {
        case .category: true
        case .merchantAliases: version == .categoriesAndAliases
        }
    }
}

enum AIRelayReviewStatus: String, Equatable, Sendable {
    case pending = "pending_confirmation"
    case applied, unchanged, refused, cancelled, expired, stale
}

enum AIRelayReviewDetails: Equatable {
    case category(AIRelayCategoryProposal, alreadyExists: Bool)
    case merchantAliases([AIRelayMerchantAliasReviewItem])
}

struct AIRelayPreparedReview {
    let proposal: AIRelayReviewedProposal
    let details: AIRelayReviewDetails
    let apply: @MainActor (AIRelayApprovalPermit) async -> AIRelayReviewStatus

    func matches(_ requested: AIRelayReviewedProposal) -> Bool {
        guard proposal == requested else { return false }
        switch (requested, details) {
        case let (.category(requested), .category(prepared, _)):
            return requested == prepared
        case let (.merchantAliases(requested), .merchantAliases(prepared)):
            return prepared.count == requested.count && zip(prepared, requested).allSatisfy { $0.matches($1) }
        default:
            return false
        }
    }
}

struct AIRelayReviewPrompt: Identifiable {
    let id: String
    let details: AIRelayReviewDetails
}

/// Read synchronously by the ledger writer at its transaction boundary.
final class AIRelayApprovalPermit: @unchecked Sendable {
    private let lock = NSLock()
    private var revoked = false
    private let deadline: TimeInterval
    private let now: @Sendable () -> TimeInterval
    private let parent: AIRelayApprovalPermit?

    init(deadline: TimeInterval, now: @escaping @Sendable () -> TimeInterval, parent: AIRelayApprovalPermit? = nil) {
        self.deadline = deadline
        self.now = now
        self.parent = parent
    }

    var isValid: Bool {
        lock.lock()
        defer { lock.unlock() }
        return !revoked && now() < deadline && (parent?.isValid ?? true)
    }

    func revoke() {
        lock.lock()
        revoked = true
        lock.unlock()
    }
}

enum AIRelayReviewedFrame {
    struct Route {
        let session: String
        let call: String
        let version: AIRelayReviewedVersion

        init(session: String, call: String, version: AIRelayReviewedVersion = .categories) {
            self.session = session
            self.call = call
            self.version = version
        }
    }

    case ready(String, version: AIRelayReviewedVersion)
    case propose(Route, grant: String, key: String, proposal: AIRelayReviewedProposal?)
    case acknowledge(Route, operation: String)
    case status(Route, grant: String, operation: String)

    init?(_ text: String) {
        guard text.utf8.count <= 64 * 1_024,
              let fields = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              let rawVersion = fields["version"] as? Int, let version = AIRelayReviewedVersion(rawValue: rawVersion),
              let type = fields["type"] as? String,
              let session = fields["sessionId"] as? String, Self.uuid(session) else { return nil }
        if type == "reviewed_ready" {
            guard Set(fields.keys) == ["type", "version", "sessionId"] else { return nil }
            self = .ready(session, version: version)
            return
        }
        guard let call = fields["id"] as? String, Self.uuid(call) else { return nil }
        let route = Route(session: session, call: call, version: version)
        switch type {
        case "reviewed_propose":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "grantId", "idempotencyKey", "name", "arguments"],
                  let grant = fields["grantId"] as? String, Self.grant(grant),
                  let key = fields["idempotencyKey"] as? String, Self.uuid(key) else { return nil }
            let proposal: AIRelayReviewedProposal?
            if let name = fields["name"] as? String, let arguments = fields["arguments"] as? [String: Any] {
                proposal = AIRelayReviewedProposal(name: name, arguments: arguments, version: version)
            } else {
                proposal = nil
            }
            self = .propose(route, grant: grant, key: key, proposal: proposal)
        case "reviewed_ack":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "operationId"],
                  let operation = fields["operationId"] as? String, Self.uuid(operation) else { return nil }
            self = .acknowledge(route, operation: operation)
        case "reviewed_status":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "grantId", "operationId"],
                  let grant = fields["grantId"] as? String, Self.grant(grant),
                  let operation = fields["operationId"] as? String, Self.uuid(operation) else { return nil }
            self = .status(route, grant: grant, operation: operation)
        default:
            return nil
        }
    }

    private static func uuid(_ value: String) -> Bool {
        value.utf8.count == 36 && UUID(uuidString: value) != nil
    }

    private static func grant(_ value: String) -> Bool {
        value.utf8.count == 32 && value.utf8.allSatisfy { $0 >= 48 && $0 <= 57 || $0 >= 97 && $0 <= 102 }
    }
}

struct AIRelayReviewReply: Equatable {
    let operation: String
    let status: AIRelayReviewStatus

    func packet(for route: AIRelayReviewedFrame.Route, staging: Bool) throws -> String {
        let data = try JSONSerialization.data(withJSONObject: [
            "type": staging ? "reviewed_staged" : "reviewed_status_result",
            "version": route.version.rawValue, "sessionId": route.session, "id": route.call,
            "operationId": operation, "status": status.rawValue,
        ])
        return String(decoding: data, as: UTF8.self)
    }
}

/// One live proposal and a bounded outcome cache for a single foreground relay socket.
@MainActor
final class AIRelayReviewedSession {
    typealias Prepare = @MainActor (AIRelayReviewedProposal) async throws -> AIRelayPreparedReview

    private struct Key: Hashable {
        let grant: String
        let idempotency: String
    }

    private enum Phase {
        case preparing
        case awaitingAck(call: String, expires: TimeInterval)
        case ready
        case applying(AIRelayApprovalPermit)
        case terminal(AIRelayReviewStatus)
    }

    private struct Record {
        let id: String
        let proposal: AIRelayReviewedProposal
        let expires: TimeInterval
        var phase: Phase
        var prepared: AIRelayPreparedReview?

        var reply: AIRelayReviewReply {
            if case let .terminal(status) = phase { return AIRelayReviewReply(operation: id, status: status) }
            return AIRelayReviewReply(operation: id, status: .pending)
        }
    }

    private let capacity = 32
    private let version: AIRelayReviewedVersion
    private let sessionPermit: AIRelayApprovalPermit
    private let deadline: TimeInterval
    private let now: @Sendable () -> TimeInterval
    private let prepare: Prepare
    private var sessionID: String?
    private var records: [Key: Record] = [:]
    private var current: Key?

    init(version: AIRelayReviewedVersion = .categories, deadline: TimeInterval,
         now: @escaping @Sendable () -> TimeInterval, prepare: @escaping Prepare) {
        self.version = version
        self.deadline = deadline
        self.now = now
        self.prepare = prepare
        sessionPermit = AIRelayApprovalPermit(deadline: deadline, now: now)
    }

    var lifecyclePermit: AIRelayApprovalPermit { sessionPermit }
    var isNegotiated: Bool { sessionPermit.isValid && sessionID != nil }

    var prompt: AIRelayReviewPrompt? {
        guard sessionPermit.isValid, let current, let row = records[current],
              row.expires > now(), case .ready = row.phase, let draft = row.prepared else { return nil }
        return AIRelayReviewPrompt(id: row.id, details: draft.details)
    }

    func negotiate(session: String, version: AIRelayReviewedVersion = .categories) {
        guard sessionPermit.isValid, sessionID == nil, self.version == version else { return }
        sessionID = session
    }

    func matches(_ route: AIRelayReviewedFrame.Route) -> Bool {
        sessionPermit.isValid && sessionID == route.session && version == route.version
    }

    func close() {
        sessionPermit.revoke()
        if let current, case let .applying(permit)? = records[current]?.phase { permit.revoke() }
        current = nil
        records.removeAll()
        sessionID = nil
    }

    func stage(
        route: AIRelayReviewedFrame.Route, grant: String, key: String, proposal: AIRelayReviewedProposal?
    ) async -> AIRelayReviewReply {
        expire()
        guard !Task.isCancelled, matches(route), let proposal, proposal.isSupported(in: version) else { return Self.refused() }
        let address = Key(grant: grant, idempotency: key.lowercased())
        if var existing = records[address] {
            guard proposal == existing.proposal else { return Self.refused() }
            if case .preparing = existing.phase { return Self.refused() }
            if case let .awaitingAck(_, expires) = existing.phase {
                existing.phase = .awaitingAck(call: route.call, expires: expires)
                records[address] = existing
            }
            return existing.reply
        }
        guard records.count < capacity, current == nil else { return Self.refused() }

        let id = UUID().uuidString.lowercased()
        let started = now()
        let expires = min(deadline, started + 60)
        var record = Record(id: id, proposal: proposal, expires: expires, phase: .preparing)
        records[address] = record
        current = address
        let draft = try? await prepare(proposal)
        expire()
        guard matches(route), current == address,
              records[address]?.id == id, case .preparing? = records[address]?.phase else {
            return records[address]?.reply ?? Self.refused(operation: id)
        }
        guard !Task.isCancelled, now() < started + 15, let draft, draft.matches(proposal) else {
            let status: AIRelayReviewStatus = Task.isCancelled ? .cancelled : (now() >= started + 15 ? .expired : .refused)
            finish(address, status: status)
            return records[address]?.reply ?? Self.refused(operation: id)
        }
        record.phase = .awaitingAck(call: route.call, expires: min(expires, now() + 5))
        record.prepared = draft
        records[address] = record
        return record.reply
    }

    func acknowledge(route: AIRelayReviewedFrame.Route, operation: String) {
        expire()
        guard matches(route), let current, var record = records[current],
              record.id == operation, case let .awaitingAck(call, _) = record.phase, call == route.call else { return }
        record.phase = .ready
        records[current] = record
    }

    func status(route: AIRelayReviewedFrame.Route, grant: String, operation: String) -> AIRelayReviewReply {
        expire()
        guard matches(route),
              let record = records.first(where: { $0.key.grant == grant && $0.value.id == operation })?.value else {
            return Self.refused(operation: operation)
        }
        return record.reply
    }

    func reject(operation: String) {
        expire()
        guard let current, let record = records[current], record.id == operation, case .ready = record.phase else { return }
        finish(current, status: .cancelled)
    }

    func approve(operation: String, onClaim: @MainActor () -> Void = {}) async {
        expire()
        guard !Task.isCancelled, sessionPermit.isValid, let current, var record = records[current], record.id == operation,
              case .ready = record.phase, let draft = record.prepared else { return }
        let permit = AIRelayApprovalPermit(deadline: record.expires, now: now, parent: sessionPermit)
        record.phase = .applying(permit)
        record.prepared = nil
        records[current] = record
        onClaim()
        let result: AIRelayReviewStatus = await withTaskCancellationHandler {
            if !permit.isValid { return .cancelled }
            return await draft.apply(permit)
        } onCancel: {
            permit.revoke()
        }
        let stillAuthorized = permit.isValid
        permit.revoke()
        guard self.current == current, records[current]?.id == operation else { return }
        let status: AIRelayReviewStatus
        switch result {
        case .applied, .unchanged: status = result // The transaction already crossed its authorization boundary.
        case .pending: status = .refused
        default: status = now() >= record.expires ? .expired : (stillAuthorized ? result : .cancelled)
        }
        finish(current, status: status)
    }

    func expire() {
        if !sessionPermit.isValid {
            close()
            return
        }
        guard let current, let record = records[current] else { return }
        switch record.phase {
        case let .awaitingAck(_, expires) where now() >= expires:
            finish(current, status: .expired)
        case let .applying(permit) where now() >= record.expires:
            permit.revoke()
        case .preparing, .ready:
            if now() >= record.expires { finish(current, status: .expired) }
        default:
            break
        }
    }

    private func finish(_ key: Key, status: AIRelayReviewStatus) {
        records[key]?.phase = .terminal(status)
        records[key]?.prepared = nil
        if current == key { current = nil }
    }

    private static func refused(operation: String = UUID().uuidString.lowercased()) -> AIRelayReviewReply {
        AIRelayReviewReply(operation: operation, status: .refused)
    }
}
