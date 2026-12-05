import Shared
import XCTest
@testable import iosApp

final class WebhookDeliveryTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_785_000_000)

    func testRejectsCredentialURLsAndUnsafeOrDuplicateHeaderNames() {
        XCTAssertNotNil(WebhookDestination.validatedURL("https://example.test/hooks"))
        XCTAssertNil(WebhookDestination.validatedURL("https://user:secret@example.test/hooks"))
        XCTAssertNil(WebhookDestination.validatedURL("http://example.test/hooks"))
        XCTAssertNil(WebhookDestination.validatedURL("https://example.test/hooks#data"))
        XCTAssertTrue(WebhookHeaderValue.validate([WebhookHeaderValue(name: "Authorization", value: "Bearer synthetic")]))
        XCTAssertFalse(WebhookHeaderValue.validate([WebhookHeaderValue(name: "Host", value: "example.test")]))
        XCTAssertFalse(WebhookHeaderValue.validate([WebhookHeaderValue(name: "X-Token", value: "one\r\nx-two")]))
        XCTAssertFalse(WebhookHeaderValue.validate([
            WebhookHeaderValue(name: "X-Token", value: "one"), WebhookHeaderValue(name: "x-token", value: "two")
        ]))
    }

    func testRedirectsPreservePostOnlyInSameOriginAndExchangeAppsScriptResponseWithoutHeaders() throws {
        var request = URLRequest(url: try XCTUnwrap(URL(string: "https://example.test/a")))
        request.httpMethod = "POST"
        request.httpBody = Data("synthetic".utf8)
        request.setValue("synthetic-token", forHTTPHeaderField: "Authorization")
        let sameOrigin = URLRequest(url: try XCTUnwrap(URL(string: "https://example.test/b")))
        let crossOrigin = URLRequest(url: try XCTUnwrap(URL(string: "https://example.net/b")))
        XCTAssertNil(WebhookRedirectRules.redirect(original: request, current: request, proposed: sameOrigin, status: 303, hops: 1))
        XCTAssertNil(WebhookRedirectRules.redirect(original: request, current: request, proposed: crossOrigin, status: 307, hops: 1))
        let retained = WebhookRedirectRules.redirect(original: request, current: request, proposed: sameOrigin, status: 307, hops: 1)
        XCTAssertEqual(retained?.httpMethod, "POST")
        XCTAssertEqual(retained?.httpBody, request.httpBody)
        XCTAssertEqual(retained?.value(forHTTPHeaderField: "Authorization"), "synthetic-token")
        request.url = URL(string: "https://script.google.com/macros/s/synthetic/exec")
        let response = URLRequest(url: try XCTUnwrap(URL(string: "https://script.googleusercontent.com/macros/echo")))
        let fetch = WebhookRedirectRules.redirect(original: request, current: request, proposed: response, status: 302, hops: 1)
        XCTAssertEqual(fetch?.httpMethod, "GET")
        XCTAssertNil(fetch?.httpBody)
        XCTAssertNil(fetch?.value(forHTTPHeaderField: "Authorization"))
        XCTAssertNil(WebhookRedirectRules.redirect(original: request, current: request, proposed: response, status: 302, hops: 2))
    }

    func testIncrementalRowsAndDeletionKeepStableIdsAndExactDecimals() throws {
        let destination = makeDestination(sections: [.transactions, .summary])
        let first = ledger([row(21, account: "SYNTHETIC4807")])
        let initial = try plan(destination, ledger: first, previous: [:])
        let payload = try decode(initial.batches[0].body)
        XCTAssertEqual(payload["schema_version"] as? String, "1.0")
        let transaction = try XCTUnwrap((payload["transactions"] as? [[String: Any]])?.first)
        XCTAssertEqual(transaction["id"] as? String, "txn_21")
        XCTAssertEqual(transaction["amount"] as? String, "8.125")
        XCTAssertEqual(transaction["account_last4"] as? String, "4807")
        XCTAssertNil(transaction["description"])
        XCTAssertEqual((payload["summary"] as? [String: Any])?["total_expense"] as? String, "8.125")
        let fingerprint = try XCTUnwrap(initial.batches[0].transactions.first?.fingerprint)
        XCTAssertTrue(try plan(destination, ledger: first, previous: ["txn_21": fingerprint]).batches[0].transactions.isEmpty)
        let removed = try plan(destination, ledger: ledger([]), previous: ["txn_21": fingerprint])
        let deletion = try XCTUnwrap((try decode(removed.batches[0].body)["transactions"] as? [[String: Any]])?.first)
        XCTAssertEqual(Set(deletion.keys), ["id", "action", "updated_at"])
        XCTAssertEqual(deletion["action"] as? String, "delete")
    }

    func testBatchesKeepSummaryInTheFirstPageAndHonorTheUTF8Limit() throws {
        let destination = makeDestination(sections: [.transactions, .summary])
        let largeMerchant = String(repeating: "é", count: 4_000)
        let rows = (1...255).map { row(Int64($0), merchant: largeMerchant) }
        let batches = try plan(destination, ledger: ledger(rows)).batches
        XCTAssertGreaterThan(batches.count, 2)
        XCTAssertTrue(batches.allSatisfy { $0.body.count <= 1024 * 1024 && $0.transactions.count <= 250 })
        let decoded = try batches.map { try decode($0.body) }
        XCTAssertNotNil(decoded.first?["summary"])
        XCTAssertTrue(decoded.dropFirst().allSatisfy { $0["summary"] == nil })
        let identifiers = try decoded.map { body in
            try XCTUnwrap((body["batch"] as? [String: Any])?["id"] as? String)
        }
        XCTAssertEqual(Set(identifiers).count, 1)
        XCTAssertEqual(batches.flatMap(\.transactions).count, rows.count)
    }

    func testBackwardClockReplaysRetainedRowsAndKeepsKnownDeletions() throws {
        let destination = makeDestination(sections: [.transactions])
        let first = ledger([row(21)])
        let acknowledged = try XCTUnwrap(try plan(destination, ledger: first).batches[0].transactions.first?.fingerprint)
        let range = destination.range.dates(now: now, calendar: .current, from: now, through: now,
                                            lastSuccess: now.addingTimeInterval(300))
        XCTAssertEqual(range.0, .distantPast)
        XCTAssertEqual(range.1, now)
        let replay = try WebhookPayloadPlan.make(destination: destination, ledger: first,
                                                previous: ["txn_21": acknowledged, "txn_13": "removed"],
                                                dateRange: range, now: now, test: false, appVersion: "1", replayingRetainedRows: true)
        XCTAssertEqual(replay.batches.flatMap(\.transactions).map(\.id), ["txn_13", "txn_21"])
    }

    func testSyntheticDeliveryNeverReadsTheLedgerOrChangesPreviousTracking() throws {
        let destination = makeDestination(sections: [.transactions, .accounts, .budgets, .subscriptions, .summary])
        let plan = try WebhookPayloadPlan.make(destination: destination, ledger: ledger([row(9)]), previous: ["txn_3": "old"],
                                               dateRange: (now, now), now: now, test: true, appVersion: "1")
        let payload = try decode(plan.batches[0].body)
        let transactions = try XCTUnwrap(payload["transactions"] as? [[String: Any]])
        XCTAssertEqual(transactions.compactMap { $0["id"] as? String }, ["test_txn_1"])
        XCTAssertEqual(((payload["accounts"] as? [[String: Any]])?.first)?["bank_name"] as? String, "Sample Bank")
        XCTAssertNil(plan.batches[0].transactions[0].fingerprint)
    }

    func testRetriesTransientFailuresAndStopsAfterAuthorizationIsRevoked() async throws {
        let request = URLRequest(url: try XCTUnwrap(URL(string: "https://example.test/hooks")))
        let receiver = SampleReceiver(statuses: [503, 202])
        let client = WebhookHTTPClient { _ in await receiver.next() }
        let status = try await client.deliver(request, canSend: { true })
        XCTAssertEqual(status, 202)
        let attempts = await receiver.attempts
        XCTAssertEqual(attempts, 2)
        do {
            _ = try await client.deliver(request, canSend: { false })
            XCTFail("No request is allowed outside the approved scope.")
        } catch let error as WebhookDeliveryFailure {
            guard case .unavailable = error else { return XCTFail("Unexpected error") }
        }
        let after = await receiver.attempts
        XCTAssertEqual(after, 2)
    }

    private func makeDestination(sections: Set<WebhookSection>) -> WebhookDestination {
        WebhookDestination(id: UUID(), name: "Sample Receiver", endpoint: URL(string: "https://example.test/hooks")!,
                           currency: "JOD", sections: sections, range: .incremental, customStart: now, customEnd: now,
                           automaticHours: nil)
    }

    private func row(_ id: Int64, merchant: String = "Sample Merchant", account: String? = nil) -> SharedWebhookTransaction {
        let row = SharedRecentTransactionItem(
            transactionId: id, merchantName: merchant, category: "Food", amountMinor: 8_125, currency: "JOD",
            transactionType: "EXPENSE", occurredAtEpochMillis: now.epochMillis, note: "Synthetic private note",
            bankName: nil, accountLast4: account, isRefund: false, excludedFromAnalytics: false, splits: [],
            transferPairId: nil, isTransferIn: false, reimbursementStatus: nil, billShareMinor: 0, billRepaymentMinor: 0
        )
        return SharedWebhookTransaction(item: row, updatedAtEpochMillis: now.epochMillis)
    }

    private func ledger(_ rows: [SharedWebhookTransaction]) -> SharedWebhookLedger {
        SharedWebhookLedger(transactions: rows, budgets: [], accounts: [], subscriptions: [],
                            liveTransactionIds: rows.map { KotlinLong(value: $0.item.transactionId) })
    }

    private func plan(_ destination: WebhookDestination, ledger: SharedWebhookLedger,
                      previous: [String: String] = [:]) throws -> WebhookPayloadPlan {
        try WebhookPayloadPlan.make(destination: destination, ledger: ledger, previous: previous,
                                   dateRange: (now, now), now: now, test: false, appVersion: "1")
    }

    private func decode(_ data: Data) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    private actor SampleReceiver {
        let statuses: [Int]
        private(set) var attempts = 0
        init(statuses: [Int]) { self.statuses = statuses }
        func next() -> WebhookHTTPClient.Response {
            let status = statuses[min(attempts, statuses.count - 1)]
            attempts += 1
            return WebhookHTTPClient.Response(status: status, retryAfter: 0.01)
        }
    }
}
