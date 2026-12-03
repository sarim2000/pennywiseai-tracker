import Foundation
import Shared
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
        guard case let .propose(route, _, _, .category(proposal))? = frame(arguments: #"{"name":" Test Category ","is_income":true}"#) else {
            return XCTFail("Expected a reviewed category frame")
        }
        XCTAssertEqual(route.call, call)
        XCTAssertEqual(proposal.name, "Test Category")
        XCTAssertEqual(proposal.isIncome, true)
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
            self.reviewPreparedCategory(proposal) { permit in
                guard permit.isValid else { return .refused }
                writes += 1
                return .applied
            }
        }
        let route = reviewRoute()
        let category = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let proposal = AIRelayReviewedProposal.category(category)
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
        XCTAssertEqual(session.prompt?.details, .category(category, alreadyExists: false))
        let otherGrant = String(repeating: "b", count: 32)
        XCTAssertEqual(session.status(route: route, grant: otherGrant, operation: staged.operation).status, .refused)

        await session.approve(operation: staged.operation)
        await session.approve(operation: staged.operation)
        XCTAssertEqual(writes, 1)
        XCTAssertNil(session.prompt)
        let replay = await session.stage(route: reviewRoute(session: route.session), grant: grant, key: key.lowercased(), proposal: proposal)
        XCTAssertEqual(replay, AIRelayReviewReply(operation: staged.operation, status: .applied))
        let changed = AIRelayCategoryProposal(arguments: ["name": "Different category"])
        let conflict = await session.stage(route: route, grant: grant, key: key, proposal: changed.map(AIRelayReviewedProposal.category))
        XCTAssertEqual(conflict.status, .refused)
        let packet = try replay.packet(for: route, staging: false)
        XCTAssertFalse(packet.contains(category.name))
    }

    @MainActor
    func testUnacknowledgedProposalExpiresWithoutBecomingActionable() async throws {
        let clock = ReviewTestClock()
        let session = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            self.reviewPreparedCategory(proposal) { _ in
                XCTFail("An expired proposal must never invoke the writer")
                return .refused
            }
        }
        let route = reviewRoute()
        session.negotiate(session: route.session)
        let key = UUID().uuidString
        let grant = String(repeating: "a", count: 32)
        let category = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let proposal = AIRelayReviewedProposal.category(category)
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
            self.reviewPreparedCategory(proposal) { permit in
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
        let category = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let proposal = AIRelayReviewedProposal.category(category)
        let staged = await oldSession.stage(route: route, grant: grant, key: key, proposal: proposal)
        oldSession.acknowledge(route: route, operation: staged.operation)
        let writing = Task { await oldSession.approve(operation: staged.operation) }
        for await _ in ready { break }
        oldSession.lifecyclePermit.revoke()
        oldSession.close()

        let newSession = AIRelayReviewedSession(deadline: 180, now: { clock.now }) { proposal in
            self.reviewPreparedCategory(proposal) { _ in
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
            self.reviewPreparedCategory(proposal) { _ in
                XCTFail("Declining must never invoke the writer")
                return .refused
            }
        }
        let route = reviewRoute()
        session.negotiate(session: route.session)
        let grant = String(repeating: "a", count: 32)
        let key = UUID().uuidString
        let category = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let proposal = AIRelayReviewedProposal.category(category)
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
            self.reviewPreparedCategory(proposal) { permit in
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
        let category = try XCTUnwrap(AIRelayCategoryProposal(arguments: ["name": "Test Category"]))
        let proposal = AIRelayReviewedProposal.category(category)
        let staged = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        session.acknowledge(route: route, operation: staged.operation)
        await session.approve(operation: staged.operation)
        let replay = await session.stage(route: reviewRoute(session: route.session), grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(replay, AIRelayReviewReply(operation: staged.operation, status: .applied))
        XCTAssertEqual(writes, 1)
    }

    private func reviewPreparedCategory(
        _ proposal: AIRelayReviewedProposal, apply: @escaping @MainActor (AIRelayApprovalPermit) async -> AIRelayReviewStatus
    ) -> AIRelayPreparedReview {
        guard case let .category(category) = proposal else { preconditionFailure("Expected a category proposal") }
        return AIRelayPreparedReview(proposal: proposal, details: .category(category, alreadyExists: false), apply: apply)
    }

    private func reviewRoute(session: String = UUID().uuidString, version: AIRelayReviewedVersion = .categories) -> AIRelayReviewedFrame.Route {
        AIRelayReviewedFrame.Route(session: session, call: UUID().uuidString, version: version)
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

extension AIRelayProtocolTests {
    func testReviewedTransactionEditsRequireV4AndPreserveEmptyTagsAndFalse() throws {
        let updates: [[String: Any]] = [
            ["id": String(Int64.max), "category": "Groceries", "tags": [], "excluded_from_analytics": false]
        ]
        let arguments: [String: Any] = ["updates": updates]
        XCTAssertNil(AIRelayReviewedProposal(name: "update_transactions", arguments: arguments, version: .categoriesAndAliases))
        guard case let .transactions(changes)? = AIRelayReviewedProposal(
            name: "update_transactions", arguments: arguments, version: .includingTransactions
        ) else { return XCTFail("Expected the reviewed transaction edit") }
        XCTAssertEqual(changes.first?.id, Int64.max)
        XCTAssertEqual(changes.first?.category, "Groceries")
        XCTAssertEqual(changes.first?.tags, [])
        XCTAssertEqual(changes.first?.excludedFromAnalytics, false)
        let invalid: [[[String: Any]]] = [
            [["id": "01", "tags": []]], [["id": "1", "excluded_from_analytics": 0]],
            [["id": "1", "amount": 99]], [["id": "1", "tags": ["\u{202E}Vendor"]]],
            [["id": "1", "tags": []], ["id": "1", "category": "Groceries"]],
            [["id": "1", "tags": NSNull()]]
        ]
        for rows in invalid {
            XCTAssertNil(AIRelayReviewedProposal(
                name: "update_transactions", arguments: ["updates": rows], version: .includingTransactions
            ))
        }
    }

    func testLargestReviewedEditFrameAndAmountPrivacyAreSupported() throws {
        let tag = String(repeating: "東", count: 39)
        let rows = (1...100).map { id -> [String: Any] in
            ["id": String(id), "tags": (0...9).map { tag + String($0) }, "category": "Groceries"]
        }
        let packet: [String: Any] = [
            "type": "reviewed_propose", "version": 4, "sessionId": UUID().uuidString, "id": UUID().uuidString,
            "grantId": String(repeating: "a", count: 32), "idempotencyKey": UUID().uuidString,
            "name": "update_transactions", "arguments": ["updates": rows]
        ]
        let data = try JSONSerialization.data(withJSONObject: packet)
        XCTAssertGreaterThan(data.count, AIRelayReviewedVersion.categoriesAndAliases.messageSizeLimit)
        guard case let .propose(_, _, _, .transactions(changes))? = AIRelayReviewedFrame(String(decoding: data, as: UTF8.self)) else {
            return XCTFail("Expected the negotiated batch")
        }
        XCTAssertEqual(changes.count, 100)
        let item = AIRelayTransactionReviewItem(
            id: 1, merchant: "Fixture merchant", amountMinor: 4250, currency: "JOD",
            date: Date(timeIntervalSince1970: 1), beforeCategory: "Others", category: "Groceries",
            beforeTags: [], tags: ["Field work"], beforeExcluded: false, excludedFromAnalytics: nil
        )
        let review = AIRelayReviewDetails.transactions([item])
        XCTAssertTrue(review.isFullyVisible(hidingAmounts: false))
        XCTAssertFalse(review.isFullyVisible(hidingAmounts: true))
    }

    func testReviewedAliasesRequireV3AndValidateAllRowsInUTF16() throws {
        let merchant = "Test Merchant"
        let fullLengthAlias = String(repeating: "😀", count: 50)
        let valid = [["merchant": merchant, "alias": fullLengthAlias], ["merchant": "Test Second", "alias": ""]]
        let session = UUID().uuidString
        let call = UUID().uuidString

        func frame(_ rows: [[String: Any]], version: Int = 3) throws -> AIRelayReviewedFrame? {
            let packet: [String: Any] = [
                "type": "reviewed_propose", "version": version, "sessionId": session, "id": call,
                "grantId": String(repeating: "a", count: 32), "idempotencyKey": UUID().uuidString,
                "name": "set_merchant_aliases", "arguments": ["aliases": rows],
            ]
            return AIRelayReviewedFrame(String(decoding: try JSONSerialization.data(withJSONObject: packet), as: UTF8.self))
        }
        guard case let .propose(route, _, _, .merchantAliases(changes))? = try frame(valid) else {
            return XCTFail("Expected the negotiated alias operation")
        }
        XCTAssertEqual(route.version, .categoriesAndAliases)
        XCTAssertEqual(changes.map(\.alias), [fullLengthAlias, ""])
        guard case .propose(_, _, _, nil)? = try frame(valid, version: 2) else {
            return XCTFail("Version 2 must refuse alias proposals")
        }
        let invalid: [[[String: Any]]] = [
            [],
            (0..<21).map { ["merchant": "Merchant \($0)", "alias": "Test"] },
            [["merchant": merchant, "alias": fullLengthAlias + "a"]],
            [["merchant": String(repeating: "😀", count: 51), "alias": "Test"]],
            [["merchant": "   ", "alias": "Test"]],
            [["merchant": merchant, "alias": "  "]],
            [["merchant": merchant, "alias": "Test", "before": "Unexpected"]],
            [["merchant": merchant, "alias": 1]],
            [["merchant": merchant, "alias": "Bad\u{202E}Alias"]],
            [["merchant": merchant, "alias": "One"], ["merchant": "test merchant", "alias": "Two"]],
        ]
        for rows in invalid {
            guard case .propose(_, _, _, nil)? = try frame(rows) else {
                return XCTFail("Invalid batch was not refused")
            }
        }
    }

    @MainActor
    func testAliasBatchShowsExactBeforeAfterOnlyAfterMatchingVersionAckAndAppliesOnce() async throws {
        let clock = ReviewTestClock()
        let requests = [
            AIRelayMerchantAliasChange(merchant: "Test Cafe", alias: "Reviewed Cafe"),
            AIRelayMerchantAliasChange(merchant: "Test Shop", alias: ""),
        ]
        let proposal = AIRelayReviewedProposal.merchantAliases(requests)
        let items = [
            AIRelayMerchantAliasReviewItem(merchant: "Test Cafe", previousAlias: "Old Cafe", alias: "Reviewed Cafe"),
            AIRelayMerchantAliasReviewItem(merchant: "Test Shop", previousAlias: "Old Shop", alias: nil),
        ]
        var applied = 0
        let session = AIRelayReviewedSession(version: .categoriesAndAliases, deadline: 180, now: { clock.now }) { command in
            XCTAssertEqual(command, proposal)
            return AIRelayPreparedReview(proposal: command, details: .merchantAliases(items)) { permit in
                guard permit.isValid else { return .refused }
                applied += 1
                return .applied
            }
        }
        let route = reviewRoute(version: .categoriesAndAliases)
        let v2Route = AIRelayReviewedFrame.Route(session: route.session, call: route.call)
        let key = UUID().uuidString
        let grant = String(repeating: "a", count: 32)
        session.negotiate(session: route.session, version: .categories)
        XCTAssertFalse(session.isNegotiated)
        session.negotiate(session: route.session, version: .categoriesAndAliases)
        let refused = await session.stage(route: v2Route, grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(refused.status, .refused)
        let staged = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(staged.status, .pending)
        session.acknowledge(route: v2Route, operation: staged.operation)
        XCTAssertNil(session.prompt)
        await session.approve(operation: staged.operation)
        XCTAssertEqual(applied, 0)
        session.acknowledge(route: route, operation: staged.operation)
        XCTAssertEqual(session.prompt?.details, .merchantAliases(items))
        await session.approve(operation: staged.operation)
        await session.approve(operation: staged.operation)
        XCTAssertEqual(applied, 1)
        let replay = await session.stage(route: route, grant: grant, key: key, proposal: proposal)
        XCTAssertEqual(replay.status, .applied)
        XCTAssertEqual(replay.operation, staged.operation)
        let packet = try replay.packet(for: route, staging: false)
        XCTAssertFalse(packet.contains("Reviewed Cafe"))
        XCTAssertFalse(packet.contains("Old Shop"))
        let result = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(packet.utf8)) as? [String: Any])
        XCTAssertEqual(result["version"] as? Int, 3)
    }

    @MainActor
    func testAliasDraftWithADifferentRequestedNameCannotBeApproved() async throws {
        let clock = ReviewTestClock()
        let route = reviewRoute(version: .categoriesAndAliases)
        let session = AIRelayReviewedSession(version: .categoriesAndAliases, deadline: 180, now: { clock.now }) { command in
            let mismatched = AIRelayMerchantAliasReviewItem(merchant: "Test Merchant", previousAlias: "Old", alias: "Other")
            return AIRelayPreparedReview(proposal: command, details: .merchantAliases([mismatched])) { _ in
                XCTFail("An unfaithful preview cannot write")
                return .refused
            }
        }
        session.negotiate(session: route.session, version: .categoriesAndAliases)
        let command = AIRelayReviewedProposal.merchantAliases([AIRelayMerchantAliasChange(merchant: "Test Merchant", alias: "Requested")])
        let staged = await session.stage(route: route, grant: String(repeating: "a", count: 32), key: UUID().uuidString, proposal: command)
        XCTAssertEqual(staged.status, .refused)
        session.acknowledge(route: route, operation: staged.operation)
        XCTAssertNil(session.prompt)
    }

    func testMaskedMerchantNamesCannotBeApproved() {
        let item = AIRelayMerchantAliasReviewItem(merchant: "Test Cafe", previousAlias: "Old Cafe", alias: "Cafe 42.50")
        let details = AIRelayReviewDetails.merchantAliases([item])
        XCTAssertFalse(details.isFullyVisible(hidingAmounts: true))
        XCTAssertTrue(details.isFullyVisible(hidingAmounts: false))
    }
}

extension AIRelayProtocolTests {
    func testV5PlanningAcceptsAndroidShapesAndKeepsOlderModesExplicit() throws {
        let createBudget: [String: Any] = [
            "name": "Test budget", "limit": "25.125", "period": "weekly", "currency": "JOD",
            "week_start_day": 1, "rollover": true,
            "categories": [["name": "Food", "limit": "12.005"], ["name": "Transportation"]],
        ]
        let updateBudget: [String: Any] = ["id": "20", "categories": [], "month_start_day": 31]
        let createGoal: [String: Any] = [
            "name": "Test goal", "target_amount": "25.125", "currency": "JOD",
            "already_saved": "0", "deadline": "2028-02-29",
        ]
        let scenarios: [(String, [String: Any])] = [
            ("create_budget", createBudget), ("update_budget", updateBudget), ("delete_budget", ["id": "20"]),
            ("create_goal", createGoal), ("update_goal", ["id": "30", "currency": "USD"]), ("delete_goal", ["id": "30"]),
        ]
        for (name, arguments) in scenarios {
            guard case let .planning(command)? = AIRelayReviewedProposal(name: name, arguments: arguments, version: .includingPlanning) else {
                return XCTFail("Expected a version 5 planning proposal for \(name)")
            }
            XCTAssertEqual(command.operation.rawValue, name)
            let preserved = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(command.argumentsJSON.utf8)) as? NSDictionary)
            XCTAssertEqual(preserved, arguments as NSDictionary)
            for version: AIRelayReviewedVersion in [.categories, .categoriesAndAliases, .includingTransactions] {
                XCTAssertNil(AIRelayReviewedProposal(name: name, arguments: arguments, version: version))
            }
        }
        XCTAssertNotNil(AIRelayReviewedProposal(name: "create_category", arguments: ["name": "Test"], version: .includingPlanning))
        XCTAssertNotNil(AIRelayReviewedProposal(name: "set_merchant_aliases", arguments: ["aliases": [
            ["merchant": "Test merchant", "alias": "Display name"]
        ]], version: .includingPlanning))
        XCTAssertNotNil(AIRelayReviewedProposal(name: "update_transactions", arguments: ["updates": [
            ["id": "9", "tags": ["Test tag"]]
        ]], version: .includingPlanning))

        var wrong = createBudget
        wrong["limit"] = 25.125
        XCTAssertNil(AIRelayPlanningProposal(operation: .createBudget, arguments: wrong))
        wrong = createBudget
        wrong["week_start_day"] = true
        XCTAssertNil(AIRelayPlanningProposal(operation: .createBudget, arguments: wrong))
        XCTAssertNil(AIRelayPlanningProposal(operation: .updateBudget, arguments: ["id": "20", "currency": "USD"]))
        XCTAssertNil(AIRelayPlanningProposal(operation: .updateGoal, arguments: ["id": "30", "already_saved": "10"]))
        XCTAssertNil(AIRelayPlanningProposal(operation: .deleteGoal, arguments: ["id": 30]))
        XCTAssertNil(AIRelayPlanningProposal(operation: .deleteGoal, arguments: ["id": "30", "name": "Test"]))
        XCTAssertNil(AIRelayPlanningProposal(operation: .updateGoal, arguments: ["id": "30", "deadline": "2027-02-29"]))
    }

    @MainActor
    func testPlanningDeletionCannotApplyWithoutExplicitConfirmation() async throws {
        let clock = ReviewTestClock()
        let before = AIRelayGoalReviewState(
            id: 8, name: "Test goal", currency: "JOD", targetMinor: 20_000, alreadySavedMinor: 2_500,
            savedMinor: 6_500, dueDate: "2027-11-25", contributionCount: 2, linkedTransactionCount: 1, isArchived: false
        )
        let preview = AIRelayGoalReview(operation: .deleteGoal, before: before, after: nil)
        let sessionID = UUID().uuidString
        let route = AIRelayReviewedFrame.Route(session: sessionID, call: UUID().uuidString, version: .includingPlanning)
        let command = try XCTUnwrap(AIRelayPlanningProposal(operation: .deleteGoal, arguments: ["id": "8"]))
        var writes = 0
        let session = AIRelayReviewedSession(version: .includingPlanning, deadline: 500, now: { clock.now }) { proposal in
            AIRelayPreparedReview(proposal: proposal, details: .goal(preview)) { permit in
                guard permit.isValid else { return .refused }
                writes += 1
                return .applied
            }
        }
        session.negotiate(session: sessionID, version: .includingPlanning)
        let response = await session.stage(route: route, grant: String(repeating: "f", count: 32),
                                           key: UUID().uuidString, proposal: .planning(command))
        XCTAssertEqual(response.status, .pending)
        session.acknowledge(route: route, operation: response.operation)
        XCTAssertEqual(session.prompt?.details, .goal(preview))
        XCTAssertEqual(session.prompt?.details.requiresDestructiveConfirmation, true)
        await session.approve(operation: response.operation)
        XCTAssertEqual(writes, 0)
        XCTAssertNotNil(session.prompt)
        await session.approve(operation: response.operation, confirmedDeletion: true)
        await session.approve(operation: response.operation, confirmedDeletion: true)
        XCTAssertEqual(writes, 1)
        XCTAssertNil(session.prompt)
    }

    func testPlanningReviewVerifiesSnapshotIdentityAndCurrencyBeforeApproval() throws {
        let request = try XCTUnwrap(AIRelayPlanningProposal(operation: .createBudget, arguments: [
            "name": "Test budget", "limit": "25.125", "currency": "JOD",
        ]))
        func budget(_ currency: String) -> AIRelayBudgetReviewState {
            AIRelayBudgetReviewState(
                id: nil, name: "Test budget", currency: currency, kind: "limit", limitMinor: 25_125,
                period: "monthly", weekStartDay: nil, monthStartDay: 1, startDate: nil, endDate: nil,
                rollover: false, categories: []
            )
        }
        let good = AIRelayBudgetReview(operation: .createBudget, before: nil, after: budget("JOD"),
                                       deletedCategoryCount: 0, deletedHistoryCount: 0, resetsRollover: false)
        let bad = AIRelayBudgetReview(operation: .createBudget, before: nil, after: budget("USD"),
                                      deletedCategoryCount: 0, deletedHistoryCount: 0, resetsRollover: false)
        XCTAssertTrue(good.matches(request))
        XCTAssertFalse(bad.matches(request))

        let deletion = try XCTUnwrap(AIRelayPlanningProposal(operation: .deleteGoal, arguments: ["id": "2"]))
        let wrongGoal = AIRelayGoalReviewState(id: 1, name: "Test goal", currency: "JOD", targetMinor: 50_005,
            alreadySavedMinor: 1_000, savedMinor: 2_000, dueDate: "2028-02-29",
            contributionCount: 1, linkedTransactionCount: 0, isArchived: false)
        XCTAssertFalse(AIRelayGoalReview(operation: .deleteGoal, before: wrongGoal, after: nil).matches(deletion))
    }

    func testPlanningPreviewsRequireVisibleAmounts() {
        let state = AIRelayGoalReviewState(id: nil, name: "Test goal", currency: "JOD", targetMinor: 20_000,
            alreadySavedMinor: 2_500, savedMinor: 2_500, dueDate: "2027-11-25",
            contributionCount: 0, linkedTransactionCount: 0, isArchived: false)
        let details = AIRelayReviewDetails.goal(AIRelayGoalReview(operation: .createGoal, before: nil, after: state))
        XCTAssertFalse(details.isFullyVisible(hidingAmounts: true))
        XCTAssertTrue(details.isFullyVisible(hidingAmounts: false))
    }
}

extension AIRelayProtocolTests {
    @MainActor
    func testV6RulePreviewUsesTheRealSharedDraft() async throws {
        let name = "Fixture Rule \(UUID().uuidString)"
        let change = try XCTUnwrap(AIRelayRuleProposal(operation: .create, arguments: [
            "name": name,
            "conditions": [["field": "MERCHANT", "operator": "EQUALS", "value": "Fixture Store"]],
            "actions": [["field": "TYPE", "actionType": "SET", "value": "EXPENSE"]],
        ]))
        let proposal = AIRelayReviewedProposal.rule(change)
        let facade = PennyWiseSharedFacade.companion.shared
        let prepared = try await AIRelayClient.prepareRuleReview(change, proposal: proposal, facade: facade)
        XCTAssertTrue(prepared.matches(proposal))
        guard case let .rule(review) = prepared.details else { return XCTFail("Expected a staged rule.") }
        XCTAssertEqual(review.after?.name, name)
        XCTAssertEqual(review.after?.actions.first?.value, "EXPENSE")
        XCTAssertFalse(facade.getAllRules().contains { $0.name == name })
    }

    func testV6RuleAndMerchantWireRejectUnsupportedPrivateFieldsAndOlderVersions() throws {
        let create: [String: Any] = [
            "name": "Test Rule", "priority": 20,
            "conditions": [["field": "MERCHANT", "operator": "CONTAINS", "value": "Test Cafe"]],
            "actions": [["field": "CATEGORY", "actionType": "SET", "value": "Food"]],
            "apply_to_past": "uncategorized",
        ]
        let update: [String: Any] = ["id": "test-rule-id", "name": "Updated Test Rule"]
        let delete: [String: Any] = ["id": "test-rule-id"]
        for (name, fields) in [("create_rule", create), ("update_rule", update), ("delete_rule", delete)] {
            guard case let .rule(proposal)? = AIRelayReviewedProposal(name: name, arguments: fields, version: .includingRules) else {
                return XCTFail("Expected accepted v6 rule proposal")
            }
            XCTAssertEqual(proposal.operation.rawValue, name)
            let result = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(proposal.argumentsJSON.utf8)) as? NSDictionary)
            XCTAssertEqual(result, fields as NSDictionary)
            XCTAssertNil(AIRelayReviewedProposal(name: name, arguments: fields, version: .includingPlanning))
        }
        var rejected = create
        rejected["description"] = "Private note"
        XCTAssertNil(AIRelayRuleProposal(operation: .create, arguments: rejected))
        rejected = create
        rejected["conditions"] = [["field": "SMS_TEXT", "operator": "CONTAINS", "value": "Private text"]]
        XCTAssertNil(AIRelayRuleProposal(operation: .create, arguments: rejected))
        rejected = create
        rejected["actions"] = [["field": "TYPE", "actionType": "SET", "value": "EXPENSE"]]
        XCTAssertNil(AIRelayRuleProposal(operation: .create, arguments: rejected))
        rejected = create
        rejected["priority"] = true
        XCTAssertNil(AIRelayRuleProposal(operation: .create, arguments: rejected))
        XCTAssertNil(AIRelayRuleProposal(operation: .delete, arguments: ["id": "test-rule-id", "apply_to_past": "all"]))

        let mappings = ["mappings": [["merchant": "Test Cafe", "category": "Food", "from_category": "Dining"]]]
        guard case let .merchantCategories(changes)? =
            AIRelayReviewedProposal(name: "categorize_merchants", arguments: mappings, version: .includingRules) else {
            return XCTFail("Expected explicit Android source category")
        }
        XCTAssertEqual(changes.first?.fromCategory, "Dining")
        XCTAssertNil(AIRelayReviewedProposal(name: "categorize_merchants", arguments: mappings, version: .includingPlanning))
        XCTAssertNil(AIRelayReviewedProposal(name: "categorize_merchants", arguments: [
            "mappings": [["merchant": "Test Cafe", "category": "Food"], ["merchant": "test cafe", "category": "Dining"]]
        ], version: .includingRules))
        XCTAssertNotNil(AIRelayReviewedProposal(name: "categorize_merchants", arguments: [
            "mappings": [["merchant": "Test CAFÉ", "category": "Food"], ["merchant": "Test Café", "category": "Dining"]]
        ], version: .includingRules))
        XCTAssertNotNil(AIRelayReviewedProposal(name: "delete_goal", arguments: ["id": "1"], version: .includingRules))
        XCTAssertNotNil(AIRelayReviewedProposal(name: "update_transactions", arguments: [
            "updates": [["id": "9", "tags": ["Test"]]]
        ], version: .includingRules))
    }

    @MainActor
    func testV6RuleDeletionRequiresCurrentVersionAcknowledgmentAndExplicitConfirmation() async throws {
        let clock = ReviewTestClock()
        let before = AIRelayRuleReviewState(
            id: "fixture-rule", name: "Test Rule", priority: 1, isEnabled: true,
            conditions: [AIRelayRuleConditionReview(field: "MERCHANT", operatorName: "EQUALS", value: "Test Cafe", logicalOperator: "AND")],
            actions: [AIRelayRuleActionReview(field: "CATEGORY", actionType: "SET", value: "Food")]
        )
        let state = AIRelayRuleReview(
            operation: .delete, before: before, after: nil, applyToPast: "none", historicalChanges: [], deletedHistoryCount: 2
        )
        let command = try XCTUnwrap(AIRelayRuleProposal(operation: .delete, arguments: ["id": "fixture-rule"]))
        var writes = 0
        let session = AIRelayReviewedSession(version: .includingRules, deadline: 100, now: { clock.now }) { proposal in
            AIRelayPreparedReview(proposal: proposal, details: .rule(state)) { permit in
                guard permit.isValid else { return .refused }
                writes += 1
                return .applied
            }
        }
        let sessionID = UUID().uuidString
        let call = UUID().uuidString
        let route = AIRelayReviewedFrame.Route(session: sessionID, call: call, version: .includingRules)
        session.negotiate(session: sessionID, version: .includingRules)
        let staged = await session.stage(route: route, grant: String(repeating: "a", count: 32),
                                         key: UUID().uuidString, proposal: .rule(command))
        XCTAssertEqual(staged.status, .pending)
        session.acknowledge(route: .init(session: sessionID, call: call, version: .includingPlanning), operation: staged.operation)
        XCTAssertNil(session.prompt)
        session.acknowledge(route: route, operation: staged.operation)
        XCTAssertEqual(session.prompt?.details, .rule(state))
        await session.approve(operation: staged.operation)
        XCTAssertEqual(writes, 0)
        XCTAssertNotNil(session.prompt)
        await session.approve(operation: staged.operation, confirmedDeletion: true)
        await session.approve(operation: staged.operation, confirmedDeletion: true)
        XCTAssertEqual(writes, 1)
        XCTAssertNil(session.prompt)
    }

    func testV6HistoricalChangesStayLocalAndBlockHiddenAmountApprovals() throws {
        let row = AIRelayClassificationHistoryItem(id: 42, merchant: "Test Cafe", amountMinor: 2_250, currency: "JOD",
                                                    date: Date(timeIntervalSince1970: 1), beforeCategory: "Others", afterCategory: "Food")
        let mapped = AIRelayMerchantCategoryReviewItem(
            merchant: "Test Cafe", previousCategory: "Shopping", category: "Food", fromCategory: "Others",
            pastTransactionCount: 1, pastTransactions: [row]
        )
        let command = try XCTUnwrap(AIRelayMerchantCategoryChange(wire: ["merchant": "Test Cafe", "category": "Food"]))
        XCTAssertTrue(mapped.matches(command))
        let wrongSource = try XCTUnwrap(AIRelayMerchantCategoryChange(wire: [
            "merchant": "Test Cafe", "category": "Food", "from_category": "Rent",
        ]))
        XCTAssertFalse(mapped.matches(wrongSource))
        let accented = AIRelayMerchantCategoryReviewItem(
            merchant: "Test CAFÉ", previousCategory: nil, category: "Food", fromCategory: "Others",
            pastTransactionCount: 0, pastTransactions: []
        )
        XCTAssertFalse(accented.matches(try XCTUnwrap(AIRelayMerchantCategoryChange(wire: [
            "merchant": "Test Café", "category": "Food",
        ]))))
        let details = AIRelayReviewDetails.merchantCategories([mapped])
        XCTAssertFalse(details.isFullyVisible(hidingAmounts: true))
        XCTAssertTrue(details.isFullyVisible(hidingAmounts: false))

        let ordinaryRule = AIRelayRuleReviewState(
            id: nil, name: "Test Rule", priority: 1, isEnabled: true,
            conditions: [AIRelayRuleConditionReview(field: "MERCHANT", operatorName: "EQUALS", value: "Test Cafe", logicalOperator: "AND")],
            actions: [AIRelayRuleActionReview(field: "CATEGORY", actionType: "SET", value: "Food")]
        )
        let futureOnly = AIRelayReviewDetails.rule(.init(
            operation: .create, before: nil, after: ordinaryRule, applyToPast: "none", historicalChanges: [], deletedHistoryCount: 0
        ))
        XCTAssertTrue(futureOnly.isFullyVisible(hidingAmounts: true))
        let historical = AIRelayReviewDetails.rule(.init(
            operation: .create, before: nil, after: ordinaryRule, applyToPast: "all", historicalChanges: [row], deletedHistoryCount: 0
        ))
        XCTAssertFalse(historical.isFullyVisible(hidingAmounts: true))
    }
}

extension AIRelayProtocolTests {
    func testV7BudgetWireKeepsSameNameBucketsAndExactDecimals() throws {
        let categories = [
            ["name": "Investments", "limit": "7.125"],
            ["name": "Investments", "limit": "9.005", "match_type": "INVESTMENT"],
        ]
        let arguments: [String: Any] = ["name": "Test Budget", "limit": "30.005", "currency": "JOD", "categories": categories]
        let sessionID = UUID().uuidString
        let frame: [String: Any] = [
            "type": "reviewed_propose", "version": 7, "sessionId": sessionID, "id": UUID().uuidString,
            "grantId": String(repeating: "e", count: 32), "idempotencyKey": UUID().uuidString,
            "name": "create_budget", "arguments": arguments,
        ]
        let body = try JSONSerialization.data(withJSONObject: frame)
        guard case let .propose(route, _, _, .planning(proposal))? = AIRelayReviewedFrame(String(decoding: body, as: UTF8.self)) else {
            return XCTFail("Expected a v7 budget proposal")
        }
        XCTAssertEqual(route.version, .includingInvestmentBudgets)
        XCTAssertEqual(route.session, sessionID)
        XCTAssertEqual(proposal.operation, .createBudget)
        XCTAssertTrue(proposal.allowsInvestmentBuckets)
        XCTAssertEqual(proposal.requestedInvestmentBucket, true)
        XCTAssertEqual(try JSONSerialization.jsonObject(with: Data(proposal.argumentsJSON.utf8)) as? NSDictionary, arguments as NSDictionary)
        for version: AIRelayReviewedVersion in [.includingPlanning, .includingRules] {
            XCTAssertNil(AIRelayReviewedProposal(name: "create_budget", arguments: arguments, version: version))
        }
        XCTAssertFalse(AIRelayReviewedProposal.planning(proposal).isSupported(in: .includingRules))
        XCTAssertTrue(AIRelayReviewedProposal.planning(proposal).isSupported(in: .includingInvestmentBudgets))

        for rows: [[String: Any]] in [
            [categories[1], ["name": "Another label", "match_type": "INVESTMENT"]],
            [["name": "Investments", "match_type": "EXPENSE"]],
            [["name": "Investments", "match_type": NSNull()]],
            [["name": "Investments", "match_type": "INVESTMENT", "limit": 9.005]],
        ] {
            var edited = arguments
            edited["categories"] = rows
            XCTAssertNil(AIRelayReviewedProposal(name: "create_budget", arguments: edited, version: .includingInvestmentBudgets))
        }
    }

    func testV7InheritsV6ProposalCapabilities() {
        let proposals: [(String, [String: Any])] = [
            ("create_category", ["name": "Test Category"]),
            ("set_merchant_aliases", ["aliases": [["merchant": "Test Cafe", "alias": "Test Label"]]]),
            ("update_transactions", ["updates": [["id": "9", "tags": ["Test tag"]]]]),
            ("categorize_merchants", ["mappings": [["merchant": "Test Cafe", "category": "Food"]]]),
            ("create_rule", [
                "name": "Test rule", "conditions": [["field": "MERCHANT", "operator": "CONTAINS", "value": "Test Cafe"]],
                "actions": [["field": "CATEGORY", "actionType": "SET", "value": "Food"]],
                "apply_to_past": "uncategorized",
            ]),
            ("update_rule", ["id": "test-rule", "name": "Test Updated Rule"]),
            ("delete_rule", ["id": "test-rule"]),
            ("update_goal", ["id": "1", "name": "Test Goal"]),
            ("update_budget", ["id": "1", "categories": [["name": "Investments"]]]),
        ]
        for (name, arguments) in proposals {
            for version: AIRelayReviewedVersion in [.includingRules, .includingInvestmentBudgets] {
                XCTAssertTrue(AIRelayReviewedProposal(name: name, arguments: arguments, version: version)?
                    .isSupported(in: version) == true, name)
            }
        }
    }

    func testV7BudgetReviewDistinguishesTypedBucketAndFencesOlderMetadataAndDeletion() throws {
        let literal = AIRelayBudgetReviewState.Category(name: "Investments", limitMinor: 7_125, matchType: nil)
        let typed = AIRelayBudgetReviewState.Category(name: "Investments", limitMinor: 9_005, matchType: "INVESTMENT")
        XCTAssertEqual(literal.name, typed.name)
        XCTAssertFalse(literal.isInvestment)
        XCTAssertTrue(typed.isInvestment)
        XCTAssertNotEqual(literal, typed)
        func state(_ categories: [AIRelayBudgetReviewState.Category]) -> AIRelayBudgetReviewState {
            AIRelayBudgetReviewState(
                id: 20, name: "Test Budget", currency: "JOD", kind: "limit", limitMinor: 30_005,
                period: "monthly", weekStartDay: nil, monthStartDay: 1, startDate: nil, endDate: nil,
                rollover: false, categories: categories
            )
        }
        let before = state([literal, typed])
        let edited = AIRelayBudgetReview(operation: .updateBudget, before: before, after: before,
                                        deletedCategoryCount: 0, deletedHistoryCount: 0, resetsRollover: false)
        let deletion = AIRelayBudgetReview(operation: .deleteBudget, before: before, after: nil,
                                          deletedCategoryCount: 2, deletedHistoryCount: 0, resetsRollover: false)
        for review in [edited, deletion] {
            let arguments = review.operation.deletes ? ["id": "20"] : ["id": "20", "name": "Test Budget"]
            let legacy = try XCTUnwrap(AIRelayPlanningProposal(operation: review.operation, arguments: arguments))
            let current = try XCTUnwrap(AIRelayPlanningProposal(
                operation: review.operation, arguments: arguments, allowsInvestmentBuckets: true
            ))
            XCTAssertFalse(review.matches(legacy))
            XCTAssertTrue(review.matches(current))
            XCTAssertFalse(AIRelayReviewDetails.budget(review).isFullyVisible(hidingAmounts: true))
        }
        XCTAssertTrue(AIRelayReviewDetails.budget(deletion).requiresDestructiveConfirmation)

        let requested = try XCTUnwrap(AIRelayPlanningProposal(operation: .updateBudget, arguments: [
            "id": "20", "categories": [["name": "Investments", "match_type": "INVESTMENT"]],
        ], allowsInvestmentBuckets: true))
        let missingTypedBucket = AIRelayBudgetReview(operation: .updateBudget, before: before, after: state([literal]),
                                                    deletedCategoryCount: 0, deletedHistoryCount: 0, resetsRollover: false)
        XCTAssertFalse(missingTypedBucket.matches(requested))
        XCTAssertFalse(state([typed, typed]).canPresent)
        XCTAssertFalse(state([.init(name: "Fallback", limitMinor: 1, matchType: "EXPENSE")]).canPresent)
    }
}
