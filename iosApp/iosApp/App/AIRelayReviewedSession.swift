import CoreFoundation
import Foundation

struct AIRelayCategoryProposal: Equatable, Sendable {
    let name: String
    let isIncome: Bool

    init?(arguments: [String: Any]) {
        guard Set(arguments.keys).isSubset(of: ["name", "is_income"]),
              let raw = arguments["name"] as? String, raw.utf8.count <= 120,
              raw.unicodeScalars.allSatisfy(Self.allowed) else { return nil }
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

    private static func allowed(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .control, .format, .lineSeparator, .paragraphSeparator: false
        default: true
        }
    }
}

enum AIRelayReviewStatus: String, Equatable, Sendable {
    case pending = "pending_confirmation"
    case applied, unchanged, refused, cancelled, expired, stale
}

struct AIRelayPreparedCategory {
    let proposal: AIRelayCategoryProposal
    let alreadyExists: Bool
    let apply: @MainActor (AIRelayApprovalPermit) async -> AIRelayReviewStatus
}

struct AIRelayCategoryReview: Equatable, Identifiable {
    let id: String
    let proposal: AIRelayCategoryProposal
    let alreadyExists: Bool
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
    }

    case ready(String)
    case propose(Route, grant: String, key: String, proposal: AIRelayCategoryProposal?)
    case acknowledge(Route, operation: String)
    case status(Route, grant: String, operation: String)

    init?(_ text: String) {
        guard text.utf8.count <= 64 * 1_024,
              let fields = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              fields["version"] as? Int == 2,
              let type = fields["type"] as? String,
              let session = fields["sessionId"] as? String, Self.uuid(session) else { return nil }
        if type == "reviewed_ready" {
            guard Set(fields.keys) == ["type", "version", "sessionId"] else { return nil }
            self = .ready(session)
            return
        }
        guard let call = fields["id"] as? String, Self.uuid(call) else { return nil }
        let route = Route(session: session, call: call)
        switch type {
        case "reviewed_propose":
            guard Set(fields.keys) == ["type", "version", "sessionId", "id", "grantId", "idempotencyKey", "name", "arguments"],
                  let grant = fields["grantId"] as? String, Self.grant(grant),
                  let key = fields["idempotencyKey"] as? String, Self.uuid(key) else { return nil }
            let proposal = (fields["name"] as? String == "create_category")
                ? (fields["arguments"] as? [String: Any]).flatMap(AIRelayCategoryProposal.init(arguments:))
                : nil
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
            "version": 2, "sessionId": route.session, "id": route.call,
            "operationId": operation, "status": status.rawValue,
        ])
        return String(decoding: data, as: UTF8.self)
    }
}

/// One live proposal and a bounded outcome cache for a single foreground relay socket.
@MainActor
final class AIRelayReviewedSession {
    typealias Prepare = @MainActor (AIRelayCategoryProposal) async throws -> AIRelayPreparedCategory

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
        let proposal: AIRelayCategoryProposal
        let expires: TimeInterval
        var phase: Phase
        var prepared: AIRelayPreparedCategory?

        var reply: AIRelayReviewReply {
            if case let .terminal(status) = phase { return AIRelayReviewReply(operation: id, status: status) }
            return AIRelayReviewReply(operation: id, status: .pending)
        }
    }

    private let capacity = 32
    private let sessionPermit: AIRelayApprovalPermit
    private let deadline: TimeInterval
    private let now: @Sendable () -> TimeInterval
    private let prepare: Prepare
    private var sessionID: String?
    private var records: [Key: Record] = [:]
    private var current: Key?

    init(deadline: TimeInterval, now: @escaping @Sendable () -> TimeInterval, prepare: @escaping Prepare) {
        self.deadline = deadline
        self.now = now
        self.prepare = prepare
        sessionPermit = AIRelayApprovalPermit(deadline: deadline, now: now)
    }

    var lifecyclePermit: AIRelayApprovalPermit { sessionPermit }
    var isNegotiated: Bool { sessionPermit.isValid && sessionID != nil }

    var prompt: AIRelayCategoryReview? {
        guard sessionPermit.isValid, let current, let row = records[current],
              row.expires > now(), case .ready = row.phase, let draft = row.prepared else { return nil }
        return AIRelayCategoryReview(id: row.id, proposal: draft.proposal, alreadyExists: draft.alreadyExists)
    }

    func negotiate(session: String) {
        guard sessionPermit.isValid, sessionID == nil else { return }
        sessionID = session
    }

    func matches(session: String) -> Bool {
        sessionPermit.isValid && sessionID == session
    }

    func close() {
        sessionPermit.revoke()
        if let current, case let .applying(permit)? = records[current]?.phase { permit.revoke() }
        current = nil
        records.removeAll()
        sessionID = nil
    }

    func stage(
        route: AIRelayReviewedFrame.Route, grant: String, key: String, proposal: AIRelayCategoryProposal?
    ) async -> AIRelayReviewReply {
        expire()
        guard !Task.isCancelled, matches(session: route.session), let proposal else { return Self.refused() }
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
        guard matches(session: route.session), current == address,
              records[address]?.id == id, case .preparing? = records[address]?.phase else {
            return records[address]?.reply ?? Self.refused(operation: id)
        }
        guard !Task.isCancelled, now() < started + 15, let draft, draft.proposal == proposal else {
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
        guard matches(session: route.session), let current, var record = records[current],
              record.id == operation, case let .awaitingAck(call, _) = record.phase, call == route.call else { return }
        record.phase = .ready
        records[current] = record
    }

    func status(route: AIRelayReviewedFrame.Route, grant: String, operation: String) -> AIRelayReviewReply {
        expire()
        guard matches(session: route.session),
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
