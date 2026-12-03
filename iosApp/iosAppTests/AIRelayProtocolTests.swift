import Foundation
import XCTest
@testable import iosApp

final class AIRelayProtocolTests: XCTestCase {
    func testServerRequiresAnOriginAndBuildsAuthenticatedWebSocket() throws {
        XCTAssertNil(AIRelayServer(address: "http://fixture.example"))
        XCTAssertNil(AIRelayServer(address: "https://fixture.example/mcp"))
        XCTAssertNil(AIRelayServer(address: "https://fixture.example/?code=123"))
        XCTAssertNil(AIRelayServer(address: "https://tag@fixture.example"))
        let endpoint = try XCTUnwrap(AIRelayServer(address: "https://FIXTURE.example:8443/"))
        XCTAssertEqual(endpoint.connector.absoluteString, "https://fixture.example:8443/mcp")
        let credentials = AIRelayCredentials(deviceId: String(repeating: "a", count: 32),
                                             secret: String(repeating: "B", count: 43))
        XCTAssertTrue(credentials.isValid)
        XCTAssertFalse(AIRelayCredentials(deviceId: "unsafe", secret: "\r\n").isValid)
        let request = try endpoint.request(["device", "connect"], method: "GET", credentials: credentials, socket: true)
        XCTAssertEqual(request.url?.absoluteString, "wss://fixture.example:8443/device/connect")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Device \(credentials.deviceId).\(credentials.secret)")
    }

    func testCallRequiresAnObjectAndCorrelatesTheReply() throws {
        let id = UUID().uuidString
        XCTAssertNil(AIRelayCall("pong"))
        XCTAssertNil(AIRelayCall("""
        {"type":"call","id":"invalid","name":"get_accounts","arguments":{}}
        """))
        XCTAssertNil(AIRelayCall("""
        {"type":"call","id":"\(id)","name":"get_accounts","arguments":[]}
        """))
        let call = try XCTUnwrap(AIRelayCall("""
        {"type":"call","id":"\(id)","name":"get_accounts","arguments":{}}
        """))
        let wire = try call.reply(["content": [["type": "text", "text": "[]"]], "isError": false])
        let reply = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(wire.utf8)) as? [String: Any])
        XCTAssertEqual(reply["type"] as? String, "result")
        XCTAssertEqual(reply["id"] as? String, id)
        XCTAssertEqual((reply["result"] as? [String: Any])?["isError"] as? Bool, false)
    }

    func testOversizeReplyReturnsAnErrorWithoutReturningTheValue() throws {
        let id = UUID().uuidString
        let call = try XCTUnwrap(AIRelayCall("""
        {"type":"call","id":"\(id)","name":"get_accounts","arguments":{}}
        """))
        let wire = try call.reply(["content": [["type": "text", "text": String(repeating: "x", count: 524_288)]]])
        XCTAssertLessThan(wire.utf8.count, 512)
        let reply = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(wire.utf8)) as? [String: Any])
        XCTAssertEqual((reply["result"] as? [String: Any])?["isError"] as? Bool, true)
    }
}

extension AIRelayProtocolTests {
    func testReviewedWireRequiresVersionGrantUUIDsAndStrictCategoryFields() throws {
        let session = UUID().uuidString
        let call = UUID().uuidString
        let key = UUID().uuidString
        let grant = String(repeating: "a", count: 32)
        func frame(arguments: String, version: Int = 2) -> AIRelayReviewedFrame? {
            AIRelayReviewedFrame("""
            {"type":"reviewed_propose","version":\(version),"sessionId":"\(session)","id":"\(call)",
             "grantId":"\(grant)","idempotencyKey":"\(key)","name":"create_category","arguments":\(arguments)}
            """)
        }
        guard case let .propose(route, _, _, proposal)? = frame(arguments: #"{"name":" Test Category ","is_income":true}"#) else {
            return XCTFail("Expected a reviewed category frame")
        }
        XCTAssertEqual(route.call, call)
        XCTAssertEqual(proposal?.name, "Test Category")
        XCTAssertEqual(proposal?.isIncome, true)
        XCTAssertNil(frame(arguments: #"{"name":"Test Category"}"#, version: 1))
        for invalid in [
            #"{"name":"Test Category","is_income":1}"#,
            #"{"name":"Test Category","grantId":"override"}"#,
            #"{"name":"Unsafe\u202eName"}"#,
            #"{"name":"Unsafe\nName"}"#,
        ] {
            guard case .propose(_, _, _, nil)? = frame(arguments: invalid) else { return XCTFail("Expected refusal") }
        }
    }

    @MainActor
    func testReviewedCategoryRequiresAnAckAndCanBeApprovedOnlyOnce() async throws {
        let clock = ReviewTestClock()
        var writes = 0
        let session = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            AIRelayPreparedCategory(proposal: proposal, alreadyExists: false) { permit in
                guard permit.isValid else { return .refused }
                writes += 1
                return .applied
            }
        }
        let route = reviewRoute()
        let proposal = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let key = UUID().uuidString
        let grant = String(repeating: "a", count: 32)
        let notNegotiated = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(notNegotiated.status, .refused)
        session.negotiate(session: route.session)
        let staged = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(staged.status, .pending)
        XCTAssertNil(session.prompt)
        await session.approve(operation: staged.operation)
        XCTAssertEqual(writes, 0)
        session.acknowledge(route: reviewRoute(session: route.session), operation: staged.operation)
        XCTAssertNil(session.prompt)
        session.acknowledge(route: route, operation: UUID().uuidString)
        XCTAssertNil(session.prompt)
        session.acknowledge(route: route, operation: staged.operation)
        XCTAssertEqual(session.prompt?.proposal, proposal)
        let otherGrant = String(repeating: "b", count: 32)
        XCTAssertEqual(session.status(route: route, grant: otherGrant, operation: staged.operation).status, .refused)

        await session.approve(operation: staged.operation)
        await session.approve(operation: staged.operation)
        XCTAssertEqual(writes, 1)
        XCTAssertNil(session.prompt)
        let replay = await session.stage(route: reviewRoute(session: route.session), grant: grant, key: key.lowercased(), proposal: proposal)
        XCTAssertEqual(replay, AIRelayReviewReply(operation: staged.operation, status: .applied))
        let changed = AIRelayCategoryProposal(arguments: ["name": "Different category"])
        let conflict = await session.stage(route: route, grant: grant, key: key, proposal: changed)
        XCTAssertEqual(conflict.status, .refused)
        let packet = try replay.packet(for: route, staging: false)
        XCTAssertFalse(packet.contains(proposal.name))
    }

    @MainActor
    func testUnacknowledgedProposalExpiresWithoutBecomingActionable() async throws {
        let clock = ReviewTestClock()
        let session = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            AIRelayPreparedCategory(proposal: proposal, alreadyExists: false) { _ in
                XCTFail("An expired proposal must never invoke the writer")
                return .refused
            }
        }
        let route = reviewRoute()
        session.negotiate(session: route.session)
        let key = UUID().uuidString
        let grant = String(repeating: "a", count: 32)
        let proposal = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let staged = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        clock.advance(by: 6)
        session.acknowledge(route: route, operation: staged.operation)
        await session.approve(operation: staged.operation)
        XCTAssertNil(session.prompt)
        let status = session.status(route: route, grant: grant, operation: staged.operation)
        XCTAssertEqual(status.status, .expired)
        let replay = await session.stage(route: reviewRoute(session: route.session), grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(replay, status)
    }

    @MainActor
    func testAtoBtoARevokesASuspendedApprovalAndKeepsOldSelectionOutOfNewSession() async throws {
        let clock = ReviewTestClock()
        let (ready, reportReady) = AsyncStream<Void>.makeStream()
        let (continueWrite, unblock) = AsyncStream<Void>.makeStream()
        var writes = 0
        let oldSession = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            AIRelayPreparedCategory(proposal: proposal, alreadyExists: false) { permit in
                reportReady.yield(())
                reportReady.finish()
                for await _ in continueWrite { break }
                guard permit.isValid else { return .refused }
                writes += 1
                return .applied
            }
        }
        let route = reviewRoute()
        oldSession.negotiate(session: route.session)
        let key = UUID().uuidString
        let grant = String(repeating: "a", count: 32)
        let proposal = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let staged = await oldSession.stage(route: route, grant: grant, key: key, proposal: proposal)
        oldSession.acknowledge(route: route, operation: staged.operation)
        let writing = Task { await oldSession.approve(operation: staged.operation) }
        for await _ in ready { break }
        oldSession.lifecyclePermit.revoke()
        oldSession.close()

        let newSession = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            AIRelayPreparedCategory(proposal: proposal, alreadyExists: false) { _ in
                XCTFail("An old operation cannot be approved on the new socket")
                return .refused
            }
        }
        let newRoute = reviewRoute()
        newSession.negotiate(session: newRoute.session)
        let next = await newSession.stage(route: newRoute, grant: grant, key: key, proposal: proposal)
        newSession.acknowledge(route: route, operation: next.operation)
        await newSession.approve(operation: staged.operation)
        XCTAssertNil(newSession.prompt)
        unblock.yield(())
        unblock.finish()
        await writing.value
        XCTAssertEqual(writes, 0)
    }

    @MainActor
    func testDeniedOperationRemainsCancelledOnReplay() async throws {
        let clock = ReviewTestClock()
        let session = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            AIRelayPreparedCategory(proposal: proposal, alreadyExists: false) { _ in
                XCTFail("Declining must never invoke the writer")
                return .refused
            }
        }
        let route = reviewRoute()
        session.negotiate(session: route.session)
        let grant = String(repeating: "a", count: 32)
        let key = UUID().uuidString
        let proposal = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let staged = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        session.acknowledge(route: route, operation: staged.operation)
        session.reject(operation: staged.operation)
        XCTAssertNil(session.prompt)
        await session.approve(operation: staged.operation)
        let replay = await session.stage(route: reviewRoute(session: route.session), grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(replay.status, .cancelled)
        XCTAssertEqual(replay.operation, staged.operation)
    }

    @MainActor
    func testCommittedOutcomeRemainsAvailableWhenTheReplyIsLate() async throws {
        let clock = ReviewTestClock()
        var writes = 0
        let session = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            AIRelayPreparedCategory(proposal: proposal, alreadyExists: false) { permit in
                guard permit.isValid else { return .refused }
                writes += 1
                clock.advance(by: 61)
                return .applied
            }
        }
        let route = reviewRoute()
        session.negotiate(session: route.session)
        let grant = String(repeating: "a", count: 32)
        let key = UUID().uuidString
        let proposal = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let staged = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        session.acknowledge(route: route, operation: staged.operation)
        await session.approve(operation: staged.operation)
        let replay = await session.stage(route: reviewRoute(session: route.session), grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(replay, AIRelayReviewReply(operation: staged.operation, status: .applied))
        XCTAssertEqual(writes, 1)
    }

    private func reviewRoute(session: String = UUID().uuidString) -> AIRelayReviewedFrame.Route {
        AIRelayReviewedFrame.Route(session: session, call: UUID().uuidString)
    }
}

private final class ReviewTestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var current: TimeInterval = 0

    var now: TimeInterval {
        lock.lock()
        defer { lock.unlock() }
        return current
    }

    func advance(by value: TimeInterval) {
        lock.lock()
        defer { lock.unlock() }
        current += value
    }
}
