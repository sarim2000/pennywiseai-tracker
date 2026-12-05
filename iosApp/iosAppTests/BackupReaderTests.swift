import Shared
import UIKit
import XCTest
@testable import iosApp

/// Which picked files restore and which are refused before anything is written. Every value is made up.
final class BackupReaderTests: XCTestCase {
    func testSavedMerchantCategoryArchiveDistinguishesAbsentEmptyAndPresentMappings() throws {
        func archive(_ extras: String) -> Data {
            Data("""
            {
              "version": 20, "exportDate": "2026-06-15T00:00:00Z",
              "transactions": [], "budgets": [], "categories": [], "accounts": [],
              "extras": \(extras)
            }
            """.utf8)
        }
        let row = #"{"merchantName":"Test Cafe","category":"Food","createdAtEpochMillis":1000,"updatedAtEpochMillis":2000}"#
        let older = try BackupReader.read(archive("{}")).get().snapshot().get()
        XCTAssertNil(older.extras?.merchantMappings)
        let empty = try BackupReader.read(archive(#"{"merchantMappings":[]}"#)).get().snapshot().get()
        XCTAssertEqual(empty.extras?.merchantMappings?.count, 0)
        let restored = try BackupReader.read(archive(#"{"merchantMappings":[\#(row)]}"#)).get().snapshot().get()
        let mapping = try XCTUnwrap(restored.extras?.merchantMappings?.first)
        XCTAssertEqual(mapping.merchantName, "Test Cafe")
        XCTAssertEqual(mapping.category, "Food")
        XCTAssertEqual(mapping.updatedAtEpochMillis, 2000)
        XCTAssertThrowsError(try BackupReader.read(archive(#"{"merchantMappings":[\#(row),\#(row)]}"#)).get().snapshot().get())
    }

    func testNativeCaptureRoutesRequireTheExpectedLiveAccountAndVersion() throws {
        func archive(version: Int, last4: String = "2002", isCreditCard: Bool = false) -> Data {
            Data("""
            {
              "version": \(version), "exportDate": "2026-06-15T00:00:00Z",
              "transactions": [], "budgets": [], "categories": [],
              "accounts": [{"bankName": "Test Destination", "accountLast4": "2002", "currency": "INR", "balanceMinor": 31, "isCreditCard": \(isCreditCard)}],
              "extras": {"accountCaptureAliases": [{
                "sourceBank": "test source", "sourceLast4": "1001", "currency": "INR",
                "targetBank": "Test Destination", "targetLast4": "\(last4)"
              }]}
            }
            """.utf8)
        }
        let current = try BackupReader.read(archive(version: 16)).get().snapshot().get()
        XCTAssertEqual(current.extras?.accountCaptureAliases?.first?.targetLast4, "2002")
        let older = try BackupReader.read(archive(version: 15)).get().snapshot().get()
        XCTAssertNil(older.extras?.accountCaptureAliases)
        XCTAssertThrowsError(try BackupReader.read(archive(version: 16, last4: "9999")).get())
        XCTAssertThrowsError(try BackupReader.read(archive(version: 16, isCreditCard: true)).get())
    }

    func testNativeHierarchyRestoresParentsOnlyInTheNewArchiveVersion() throws {
        func categoryBackup(version: Int, childIncome: Bool = false) -> Data {
            Data("""
            {
              "version": \(version), "exportDate": "2026-06-15T00:00:00Z",
              "transactions": [], "budgets": [], "accounts": [],
              "categories": [
                {"name": "Test Cafe", "colorHex": "#335599", "isIncome": \(childIncome), "isSystem": false, "displayOrder": 1000, "parentName": "Test Food"},
                {"name": "Test Food", "colorHex": "#335599", "isIncome": false, "isSystem": true, "displayOrder": 2}
              ]
            }
            """.utf8)
        }
        let current = try BackupReader.read(categoryBackup(version: 14)).get().snapshot().get()
        XCTAssertEqual(current.categories.first?.parentName, "Test Food")
        let older = try BackupReader.read(categoryBackup(version: 13)).get().snapshot().get()
        XCTAssertNil(older.categories.first?.parentName)
        XCTAssertThrowsError(try BackupReader.read(categoryBackup(version: 14, childIncome: true)).get())
    }

    func testPWENCWriterRoundTripsMultipleFramesAndRejectsACorruptedFinalTag() throws {
        let plain = Data((0..<150_000).map { UInt8(truncatingIfNeeded: $0) })
        let passphrase = "synthetic café passphrase"
        var encrypted = try AndroidBackupReader.encrypt(plain, passphrase: passphrase)
        XCTAssertTrue(encrypted.starts(with: Data("PWENC".utf8)))
        try AndroidBackupReader.validateEnvelope(encrypted)
        XCTAssertEqual(try AndroidBackupReader.decrypt(encrypted, passphrase: passphrase.decomposedStringWithCanonicalMapping), plain)
        XCTAssertNotEqual(try AndroidBackupReader.encrypt(plain, passphrase: passphrase), encrypted)
        encrypted[encrypted.index(before: encrypted.endIndex)] ^= 1
        XCTAssertThrowsError(try AndroidBackupReader.decrypt(encrypted, passphrase: passphrase))
    }

    private func json(version: Int, amountMinor: Int64 = 1250, currency: String = "JOD", filled: Bool = false) -> Data {
        // `filled` adds one row to every other section, so a refusal is shown to stop all four writes.
        let categories = filled
            ? ##"[{"name": "Test Category", "colorHex": "#336699", "isIncome": false, "isSystem": false, "displayOrder": 0}]"##
            : "[]"
        let budgets = filled
            ? #"[{"name": "Test Budget", "limitMinor": 5000, "periodType": "monthly", "groupType": "LIMIT", "currency": "JOD", "isActive": true, "categoryBreakdowns": []}]"#
            : "[]"
        let accounts = filled
            ? #"[{"bankName": "Test Bank", "accountLast4": "0000", "balanceMinor": 1000, "currency": "JOD", "accountType": "SAVINGS", "isCreditCard": false}]"#
            : "[]"
        return Data("""
        {
          "version": \(version),
          "exportDate": "2026-01-01T00:00:00Z",
          "transactions": [{
            "merchantName": "Test Merchant",
            "category": "Food",
            "amountMinor": \(amountMinor),
            "currency": "\(currency)",
            "transactionType": "EXPENSE",
            "occurredAtEpochMillis": 1767225600000
          }],
          "categories": \(categories),
          "budgets": \(budgets),
          "accounts": \(accounts)
        }
        """.utf8)
    }

    func testAVersionOneBackupReadsAndKeepsItsHundredfoldScaling() throws {
        let payload = try BackupReader.read(json(version: 1, amountMinor: 1250)).get()
        XCTAssertEqual(payload.version, 1)
        let tx = try XCTUnwrap(payload.transactions.first)
        // v1 stored 12.50 JOD as 1250; JOD minor units are thousandths.
        XCTAssertEqual(BackupPayload.minorUnits(tx.amountMinor, currency: tx.currency, version: payload.version), 12_500)
    }

    func testAVersionTwoBackupReadsAsIs() throws {
        let payload = try BackupReader.read(json(version: 2, amountMinor: 10_005)).get()
        XCTAssertEqual(payload.transactions.count, 1)
        let tx = try XCTUnwrap(payload.transactions.first)
        XCTAssertEqual(BackupPayload.minorUnits(tx.amountMinor, currency: tx.currency, version: payload.version), 10_005)
    }

    func testAnOlderBackupHasNoRefundsAndCountsEveryRow() throws {
        let snapshot = try BackupReader.read(json(version: 2)).get().snapshot().get()
        let tx = try XCTUnwrap(snapshot.transactions.first)
        XCTAssertFalse(tx.isRefund)
        XCTAssertFalse(tx.excludedFromAnalytics)
        XCTAssertNil(tx.ruleLocalTimestamp)
    }

    func testARefundAndAnExcludedRowSurviveExportAndRead() throws {
        func row(_ hash: String, _ type: String, refund: Bool, excluded: Bool) -> SharedBackupTransaction {
            SharedBackupTransaction(
                merchantName: "Test Shop", category: "Shopping", amountMinor: 10_005, currency: "JOD",
                transactionType: type, occurredAtEpochMillis: 1_781_481_600_000, note: nil,
                bankName: nil, accountLast4: nil, transactionHash: hash, reference: nil, balanceAfterMinor: nil,
                isRefund: refund, excludedFromAnalytics: excluded, splits: [],
                transferPairId: nil, isTransferIn: false, tags: [], tripUid: nil, reimbursementStatus: nil, ruleLocalTimestamp: nil
            )
        }
        let exported = SharedBackupSnapshot(
            categories: [], accounts: [], budgets: [],
            transactions: [row("h-1", "INCOME", refund: true, excluded: false), row("h-2", "EXPENSE", refund: false, excluded: true)],
            goals: nil, loans: nil, trips: nil, extras: nil
        )
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let payload = try BackupReader.read(data).get()
        XCTAssertEqual(payload.version, BackupPayload.currentVersion)
        let read = try payload.snapshot().get().transactions
        XCTAssertEqual(read.map(\.isRefund), [true, false])
        XCTAssertEqual(read.map(\.excludedFromAnalytics), [false, true])
    }

    func testNativeArchiveRoundTripsKnownRuleClockAndDateOnlyEvidence() throws {
        func row(_ suffix: String, localTimestamp: String) -> SharedBackupTransaction {
            SharedBackupTransaction(
                merchantName: "Fixture shop", category: "Others", amountMinor: 1250, currency: "JOD",
                transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
                bankName: nil, accountLast4: nil, transactionHash: "fixture-\(suffix)", reference: nil,
                balanceAfterMinor: nil, isRefund: false, excludedFromAnalytics: false, splits: [],
                transferPairId: nil, isTransferIn: false, tags: [], tripUid: nil, reimbursementStatus: nil,
                ruleLocalTimestamp: localTimestamp
            )
        }
        let snapshot = SharedBackupSnapshot(
            categories: [], accounts: [], budgets: [],
            transactions: [row("with-clock", localTimestamp: "2026-06-15T00:30"), row("date-only", localTimestamp: "2026-06-15")],
            goals: nil, loans: nil, trips: nil, extras: nil
        )
        let data = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: Date()))
        let restored = try BackupReader.read(data).get().snapshot().get().transactions
        XCTAssertEqual(restored.map(\.ruleLocalTimestamp), ["2026-06-15T00:30", "2026-06-15"])
        XCTAssertEqual(restored.map(\.occurredAtEpochMillis), snapshot.transactions.map(\.occurredAtEpochMillis))
    }

    func testInvalidRuleClockRefusesNativeBackupPreviewWithoutCardPayments() throws {
        let base = try XCTUnwrap(JSONSerialization.jsonObject(with: json(version: 22, filled: true)) as? [String: Any])
        let original = try XCTUnwrap(base["transactions"] as? [[String: Any]])
        for evidence in ["2026-06-15T24:00", "2026-02-30", "2026-06-15T00:30Z"] {
            var archive = base
            var rows = original
            rows[0]["ruleLocalTimestamp"] = evidence
            archive["transactions"] = rows
            let payload = try BackupReader.read(JSONSerialization.data(withJSONObject: archive)).get()
            XCTAssertNil(payload.extras?.cardStatementPayments)
            XCTAssertThrowsError(try payload.snapshot().get()) {
                XCTAssertEqual($0 as? BackupReader.Refusal, .unreadable)
            }
        }
    }

    func testASplitSurvivesExportAndReadInThreeDecimals() throws {
        let parts = [
            SharedTransactionSplit(category: "Groceries", amountMinor: 3_001),
            SharedTransactionSplit(category: "Household", amountMinor: 7_004),
        ]
        let split = SharedBackupTransaction(
            merchantName: "Test Market", category: "Shopping", amountMinor: 10_005, currency: "JOD",
            transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
            bankName: nil, accountLast4: nil, transactionHash: "h-1", reference: nil, balanceAfterMinor: nil,
            isRefund: false, excludedFromAnalytics: false, splits: parts,
            transferPairId: nil, isTransferIn: false, tags: [], tripUid: nil, reimbursementStatus: nil, ruleLocalTimestamp: nil
        )
        let exported = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [split], goals: nil, loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let read = try XCTUnwrap(BackupReader.read(data).get().snapshot().get().transactions.first)
        XCTAssertEqual(read.splits, parts)
    }

    func testATransferKeepsBothSidesLinkedThroughExportAndRead() throws {
        func leg(_ merchant: String, _ bank: String, isIn: Bool) -> SharedBackupTransaction {
            SharedBackupTransaction(
                merchantName: merchant, category: "Transfer", amountMinor: 10_000, currency: "JOD",
                transactionType: "TRANSFER", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
                bankName: bank, accountLast4: nil, transactionHash: nil, reference: nil, balanceAfterMinor: nil,
                isRefund: false, excludedFromAnalytics: false, splits: [],
                transferPairId: "pair-1", isTransferIn: isIn, tags: [], tripUid: nil, reimbursementStatus: nil, ruleLocalTimestamp: nil
            )
        }
        let exported = SharedBackupSnapshot(
            categories: [], accounts: [], budgets: [],
            transactions: [leg("Transfer to Test Savings", "Test Wallet", isIn: false), leg("Transfer from Test Wallet", "Test Savings", isIn: true)],
            goals: nil, loans: nil, trips: nil, extras: nil
        )
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let read = try BackupReader.read(data).get().snapshot().get().transactions
        XCTAssertEqual(read.map(\.transferPairId), ["pair-1", "pair-1"])
        XCTAssertEqual(read.map(\.isTransferIn), [false, true])
    }

    func testAnOlderBackupHasNoTransferPairs() throws {
        let tx = try XCTUnwrap(BackupReader.read(json(version: 4)).get().snapshot().get().transactions.first)
        XCTAssertNil(tx.transferPairId)
        XCTAssertFalse(tx.isTransferIn)
    }

    func testAnOlderBackupHasNoSplits() throws {
        let tx = try XCTUnwrap(BackupReader.read(json(version: 3)).get().snapshot().get().transactions.first)
        XCTAssertTrue(tx.splits.isEmpty)
    }

    func testATransactionsTagsSurviveExportAndRead() throws {
        let tagged = SharedBackupTransaction(
            merchantName: "Test Hotel", category: "Travel", amountMinor: 10_005, currency: "JOD",
            transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
            bankName: nil, accountLast4: nil, transactionHash: nil, reference: nil, balanceAfterMinor: nil,
            isRefund: false, excludedFromAnalytics: false, splits: [],
            transferPairId: nil, isTransferIn: false, tags: ["Trip", "Work"], tripUid: nil, reimbursementStatus: nil, ruleLocalTimestamp: nil
        )
        let exported = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [tagged], goals: nil, loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let read = try XCTUnwrap(BackupReader.read(data).get().snapshot().get().transactions.first)
        XCTAssertEqual(read.tags, ["Trip", "Work"])
    }

    func testAnOlderBackupHasNoTags() throws {
        let tx = try XCTUnwrap(BackupReader.read(json(version: 7)).get().snapshot().get().transactions.first)
        XCTAssertTrue(tx.tags.isEmpty)
    }

    func testATripAndTheRowsInItSurviveExportAndRead() throws {
        let trip = SharedBackupTrip(
            uid: "trip-1", name: "Test Trip", note: "Test note",
            startEpochMillis: KotlinLong(value: 1_781_481_600_000), endEpochMillis: KotlinLong(value: 1_781_740_800_000),
            createdAtEpochMillis: 1_781_481_600_000, automaticAssignment: true,
            exclusions: [SharedBackupTripExclusion(transactionHash: "test-excluded-hash", sourceTransactionIndex: nil)]
        )
        let undated = SharedBackupTrip(
            uid: "trip-2", name: "Test Undated Trip", note: nil, startEpochMillis: nil, endEpochMillis: nil,
            createdAtEpochMillis: 1_781_481_600_000, automaticAssignment: false, exclusions: []
        )
        let hotel = SharedBackupTransaction(
            merchantName: "Test Hotel", category: "Travel", amountMinor: 10_005, currency: "JOD",
            transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
            bankName: nil, accountLast4: nil, transactionHash: nil, reference: nil, balanceAfterMinor: nil,
            isRefund: false, excludedFromAnalytics: false, splits: [],
            transferPairId: nil, isTransferIn: false, tags: [], tripUid: "trip-1", reimbursementStatus: nil, ruleLocalTimestamp: nil
        )
        let exported = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [hotel], goals: [], loans: [], trips: [trip, undated], extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let read = try BackupReader.read(data).get().snapshot().get()
        XCTAssertEqual(read.trips, [trip, undated])
        XCTAssertEqual(read.transactions.first?.tripUid, "trip-1")
        let pending = ExportImportManager.PendingRestore(snapshot: read)
        XCTAssertTrue(pending.summary.contains("2 trips"), pending.summary)
        XCTAssertFalse(pending.message.contains("without their transactions"), pending.message)
    }

    func testAReimbursementStatusSurvivesExportAndRead() throws {
        func row(_ hash: String, _ status: String?) -> SharedBackupTransaction {
            SharedBackupTransaction(
                merchantName: "Test Hotel", category: "Travel", amountMinor: 10_005, currency: "JOD",
                transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
                bankName: nil, accountLast4: nil, transactionHash: hash, reference: nil, balanceAfterMinor: nil,
                isRefund: false, excludedFromAnalytics: false, splits: [],
                transferPairId: nil, isTransferIn: false, tags: [], tripUid: nil, reimbursementStatus: status, ruleLocalTimestamp: nil
            )
        }
        let exported = SharedBackupSnapshot(
            categories: [], accounts: [], budgets: [],
            transactions: [row("h-1", "PENDING"), row("h-2", "REIMBURSED"), row("h-3", nil)],
            goals: nil, loans: nil, trips: nil, extras: nil
        )
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let payload = try BackupReader.read(data).get()
        XCTAssertEqual(payload.version, BackupPayload.currentVersion)
        XCTAssertEqual(try payload.snapshot().get().transactions.map(\.reimbursementStatus), ["PENDING", "REIMBURSED", nil])
    }

    func testAnOlderBackupHasNoReimbursementStatus() throws {
        let snapshot = try BackupReader.read(json(version: 9)).get().snapshot().get()
        XCTAssertNil(snapshot.transactions.first?.reimbursementStatus)
    }

    func testAnOlderBackupHasNoTripsAndSaysTheTripsHereLoseTheirRows() throws {
        let snapshot = try BackupReader.read(json(version: 8)).get().snapshot().get()
        XCTAssertNil(snapshot.trips)
        XCTAssertNil(snapshot.transactions.first?.tripUid)
        let pending = ExportImportManager.PendingRestore(snapshot: snapshot)
        XCTAssertFalse(pending.summary.contains("trip"), pending.summary)
        XCTAssertTrue(pending.message.contains("Trips stay, without their transactions."), pending.message)
    }

    func testASavingsGoalSurvivesExportAndReadInThreeDecimals() throws {
        let goal = SharedBackupGoal(
            uid: "goal-1", name: "Test Goal", targetMinor: 500_000, currency: "JOD", alreadySavedMinor: 10_005,
            dueEpochMillis: KotlinLong(value: 1_790_000_000_000), isArchived: true, createdAtEpochMillis: 1_781_481_600_000,
            contributions: [
                SharedBackupGoalContribution(uid: "c-1", amountMinor: 3_001, occurredAtEpochMillis: 1_781_481_600_000, note: "Test note", sourceTransactionIndex: nil),
                SharedBackupGoalContribution(uid: "c-2", amountMinor: -1_000, occurredAtEpochMillis: 1_781_568_000_000, note: nil, sourceTransactionIndex: nil),
            ]
        )
        let exported = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [], goals: [goal], loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let read = try XCTUnwrap(BackupReader.read(data).get().snapshot().get().goals)
        XCTAssertEqual(read, [goal])
    }

    func testAnOlderBackupLeavesTheGoalsOnThisIPhoneAlone() throws {
        let pending = ExportImportManager.PendingRestore(snapshot: try BackupReader.read(json(version: 5)).get().snapshot().get())
        XCTAssertNil(pending.snapshot.goals)
        XCTAssertFalse(pending.summary.contains("goal"), pending.summary)
        XCTAssertTrue(
            pending.message.contains("recurring templates, saved merchant categories, manual exchange rates, savings goals and loans stay as they are"),
            pending.message
        )
    }

    func testABackupWithGoalsSaysItReplacesThem() throws {
        let exported = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [], goals: [], loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))
        let pending = ExportImportManager.PendingRestore(snapshot: try BackupReader.read(data).get().snapshot().get())
        XCTAssertTrue(pending.summary.contains("0 savings goals"), pending.summary)
        XCTAssertTrue(pending.message.contains("accounts, savings goals, loans and trips on this iPhone"), pending.message)
        XCTAssertTrue(
            pending.message.contains("Subscriptions, rules, cards, recurring templates, saved merchant categories and manual exchange rates stay as they are."),
            pending.message
        )
    }

    func testALoanSurvivesExportAndReadInThreeDecimals() throws {
        let loan = SharedBackupLoan(
            uid: "loan-1", personName: "Test Person", direction: "LENT", amountMinor: 50_005, currency: "JOD",
            note: "Test note", occurredAtEpochMillis: 1_781_481_600_000, createdAtEpochMillis: 1_781_481_600_000,
            payments: [
                SharedBackupLoanPayment(uid: "p-1", amountMinor: 20_001, occurredAtEpochMillis: 1_781_568_000_000, note: nil, sourceTransactionIndex: nil),
            ],
            isArchived: false
        )
        let exported = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [], goals: [], loans: [loan], trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: exported, exportDate: Date()))

        let read = try XCTUnwrap(BackupReader.read(data).get().snapshot().get().loans)
        XCTAssertEqual(read, [loan])
        let pending = ExportImportManager.PendingRestore(snapshot: try BackupReader.read(data).get().snapshot().get())
        XCTAssertTrue(pending.summary.contains("1 loan"), pending.summary)
    }

    func testABackupMadeBeforeLoansLeavesTheLoansOnThisIPhoneAlone() throws {
        let pending = ExportImportManager.PendingRestore(snapshot: try BackupReader.read(json(version: 6)).get().snapshot().get())
        XCTAssertNil(pending.snapshot.loans)
        XCTAssertFalse(pending.summary.contains("loan"), pending.summary)
        XCTAssertTrue(pending.message.contains("savings goals and loans stay as they are"), pending.message)
    }

    func testThisBuildReadsWhatItWrites() throws {
        XCTAssertEqual(try BackupReader.read(json(version: BackupPayload.currentVersion)).get().version, BackupPayload.currentVersion)
    }

    func testVersionElevenPreservesSubscriptionsRulesAndCards() throws {
        let data = Data("""
        {
          "version": 11, "exportDate": "2026-06-15T00:00:00Z",
          "transactions": [], "categories": [], "budgets": [], "accounts": [],
          "extras": {
            "subscriptions": [
              {"merchantName": "Test Stream", "amountMinor": 1005, "currency": "JOD", "state": "PAUSED",
               "nextPaymentEpochMillis": 1781481600000, "createdAtEpochMillis": 0, "updatedAtEpochMillis": 0}
            ],
            "rules": [
              {"id": "test-rule", "name": "Test Rule", "priority": 1, "conditionsJson": "{}", "actionsJson": "{}",
               "isActive": true, "isSystemTemplate": false, "createdAtEpochMillis": 0, "updatedAtEpochMillis": 0}
            ],
            "cards": [
              {"cardLast4": "0002", "cardType": "DEBIT", "bankName": "Test Bank", "accountLast4": "0001",
               "isActive": true, "lastBalanceMinor": 2005, "currency": "JOD",
               "createdAtEpochMillis": 0, "updatedAtEpochMillis": 0}
            ]
          }
        }
        """.utf8)
        let parsed = try BackupReader.read(data).get().snapshot().get()
        let extras = try XCTUnwrap(parsed.extras)
        XCTAssertEqual(extras.subscriptions?.first?.amountMinor, 1005)
        XCTAssertNil(extras.subscriptions?.first?.billingCadence)
        XCTAssertEqual(extras.subscriptions?.first?.automaticallyMatch, false)
        XCTAssertEqual(extras.rules?.first?.id, "test-rule")
        XCTAssertEqual(extras.cards?.first?.accountLast4, "0001")
        let written = try JSONEncoder().encode(BackupPayload(exporting: parsed, exportDate: Date()))
        XCTAssertEqual(try BackupReader.read(written).get().snapshot().get().extras, extras)
        XCTAssertNil(try BackupReader.read(json(version: 10, filled: true)).get().snapshot().get().extras)
    }

    func testVersionSixteenKeepsSubscriptionSchedulesAndReplayFence() throws {
        let content = """
        {
          "version": 16, "exportDate": "2026-06-15T00:00:00Z",
          "transactions": [], "categories": [], "budgets": [], "accounts": [],
          "extras": {"subscriptions": [
            {"merchantName":"Test Bill","amountMinor":1005,"currency":"JOD","state":"ACTIVE",
             "bankName":"Test Bank","accountLast4":"4242","createdAtEpochMillis":0,"updatedAtEpochMillis":1781481600000,
             "nextPaymentEpochMillis":1784073600000,"billingCadence":"MONTHLY","billingAnchorDay":31,
             "automaticallyMatch":true,"lastPaidAtEpochMillis":1781481600000}
          ]}
        }
        """
        let snapshot = try BackupReader.read(Data(content.utf8)).get().snapshot().get()
        let row = try XCTUnwrap(snapshot.extras?.subscriptions?.first)
        XCTAssertEqual(row.direction, "EXPENSE")
        XCTAssertEqual(row.billingCadence, "MONTHLY")
        XCTAssertEqual(row.billingAnchorDay?.int32Value, 31)
        XCTAssertTrue(row.automaticallyMatch)
        XCTAssertEqual(row.lastPaidAtEpochMillis?.int64Value, 1_781_481_600_000)
        XCTAssertEqual(row.accountLast4, "4242")
        let written = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: Date()))
        XCTAssertEqual(try BackupReader.read(written).get().snapshot().get().extras?.subscriptions?.first, row)
    }

    func testVersionEighteenRoundTripsScheduledIncome() throws {
        let content = """
        {
          "version": 18, "exportDate": "2026-06-15T00:00:00Z",
          "transactions": [], "categories": [], "budgets": [], "accounts": [],
          "extras": {"subscriptions": [
            {"merchantName":"Test Pay","amountMinor":120005,"currency":"JOD","state":"ACTIVE","direction":"INCOME",
             "createdAtEpochMillis":0,"updatedAtEpochMillis":1781481600000,
             "nextPaymentEpochMillis":1784073600000,"billingCadence":"WEEKLY"}
          ]}
        }
        """
        let snapshot = try BackupReader.read(Data(content.utf8)).get().snapshot().get()
        let schedule = try XCTUnwrap(snapshot.extras?.subscriptions?.first)
        XCTAssertEqual(schedule.direction, "INCOME")
        XCTAssertEqual(schedule.state, "ACTIVE")
        XCTAssertEqual(schedule.amountMinor, 120_005)
        let written = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: Date()))
        XCTAssertEqual(try BackupReader.read(written).get().snapshot().get().extras?.subscriptions?.first, schedule)
        let invalid = Data(content.replacingOccurrences(of: "\"INCOME\"", with: "\"TRANSFER\"").utf8)
        XCTAssertThrowsError(try BackupReader.read(invalid).get().snapshot().get()) {
            XCTAssertEqual($0 as? BackupReader.Refusal, .unreadable)
        }
    }

    func testVersionThirteenIncludesMerchantAliasesAndOlderPayloadsLeaveThemAlone() throws {
        let content = """
        {
          "version": 13, "exportDate": "2026-06-15T00:00:00Z",
          "transactions": [], "categories": [], "budgets": [], "accounts": [],
          "extras": {"merchantAliases": [
            {"merchantName":" TEST STORE ","alias":" Test Display ","updatedAtEpochMillis":1781481600000}
          ]}
        }
        """
        let source = Data(content.utf8)
        let snapshot = try BackupReader.read(source).get().snapshot().get()
        let alias = try XCTUnwrap(snapshot.extras?.merchantAliases?.first)
        XCTAssertEqual(alias.merchantKey, "test store")
        XCTAssertEqual(alias.alias, "Test Display")
        let written = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: Date()))
        XCTAssertEqual(try BackupReader.read(written).get().snapshot().get().extras?.merchantAliases, [alias])

        let legacy = Data(content.replacingOccurrences(of: "\"version\": 13", with: "\"version\": 12").utf8)
        XCTAssertNil(try BackupReader.read(legacy).get().snapshot().get().extras?.merchantAliases)
        let oversized = Data(content.replacingOccurrences(of: " Test Display ", with: String(repeating: "N", count: 81)).utf8)
        XCTAssertThrowsError(try BackupReader.read(oversized).get().snapshot().get())
    }

    @MainActor
    func testReceiptBackupRemapsPDFAndPhotoToNewTransactionIDs() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: root) }

        let bounds = CGRect(x: 0, y: 0, width: 160, height: 120)
        let pdf = UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
            context.beginPage()
            UIColor.blue.setFill()
            context.cgContext.fill(bounds.insetBy(dx: 15, dy: 15))
        }
        let photo = try XCTUnwrap(UIGraphicsImageRenderer(bounds: bounds).image { context in
            UIColor.green.setFill()
            context.cgContext.fill(bounds)
        }.pngData())
        let pdfURL = root.appendingPathComponent("synthetic.pdf")
        try pdf.write(to: pdfURL)

        let store = TransactionReceiptStore(directory: root.appendingPathComponent("Private"))
        try await store.savePDF(at: pdfURL, to: 7)
        try await store.savePhoto(photo, to: 8)
        let previous = await store.storedIDs()
        let archive = await store.archive(transactionIDs: [8, 7])
        XCTAssertEqual(archive.items.map(\.transactionIndex), [0, 1])
        XCTAssertEqual(archive.omitted, 0)
        XCTAssertThrowsError(try TransactionReceiptStore.validateArchive(archive.items + [archive.items[0]], transactionCount: 2))
        XCTAssertThrowsError(try TransactionReceiptStore.validateArchive([ReceiptArchiveItem(transactionIndex: -1, data: pdf)], transactionCount: 2))
        XCTAssertThrowsError(try TransactionReceiptStore.validateArchive([ReceiptArchiveItem(transactionIndex: 0, data: Data("invalid".utf8))], transactionCount: 2))
        let snapshot = try BackupReader.read(json(version: 11)).get().snapshot().get()
        let validBackup = BackupPayload(exporting: snapshot, exportDate: Date(), receipts: [archive.items[0]])
        let data = try JSONEncoder().encode(validBackup)
        XCTAssertEqual(try BackupReader.read(data).get().receipts?.first?.data, archive.items[0].data)
        let brokenBackup = BackupPayload(exporting: snapshot, exportDate: Date(), receipts: archive.items)
        XCTAssertEqual(refusal(try JSONEncoder().encode(brokenBackup)), .invalidReceipts)

        let count = await store.restore(archive.items, transactionIDs: [31, 32], removing: previous)
        let mine = try await store.load(31)
        let restoredPDF = try await store.load(32)
        XCTAssertEqual(count, 0)
        XCTAssertEqual(mine.kind, .photo)
        XCTAssertEqual(restoredPDF.kind, .pdf)
        XCTAssertEqual(restoredPDF.data, pdf)
        let ids = await store.storedIDs()
        XCTAssertEqual(ids, [31, 32])
    }

    func testANewerBackupIsRefusedRatherThanPartlyImported() {
        // A future build may add sections (goals, splits…) that this one would silently drop.
        let future = BackupPayload.currentVersion + 1
        XCTAssertEqual(refusal(json(version: future)), .newerVersion(future))
    }

    @MainActor
    func testAndroidReceiptMergeValidatesFilesAndPreservesExistingAttachments() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let bounds = CGRect(x: 0, y: 0, width: 12, height: 12)
        let pdf = UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
            context.beginPage()
            context.cgContext.fill(bounds)
        }
        let photo = try XCTUnwrap(UIGraphicsImageRenderer(bounds: bounds).image { context in
            UIColor.red.setFill()
            context.cgContext.fill(bounds)
        }.jpegData(compressionQuality: 0.85))
        let archive = TransactionReceiptStore.androidArchive([
            SharedAndroidBackupReceipt(transactionIndex: 0, dataBase64: pdf.base64EncodedString()),
            SharedAndroidBackupReceipt(transactionIndex: 1, dataBase64: photo.base64EncodedString()),
            SharedAndroidBackupReceipt(transactionIndex: 2, dataBase64: "JVBERi0=")
        ])
        XCTAssertEqual(archive.items.map(\.transactionIndex), [0, 1])
        XCTAssertEqual(archive.omitted, 1)
        let store = TransactionReceiptStore(directory: root)
        let initial = await store.merge(archive.items, transactionIDs: [0: 3])
        XCTAssertEqual(initial.added, 1)
        XCTAssertEqual(initial.skipped, 1)
        let retry = await store.merge(archive.items, transactionIDs: [0: 3, 1: 3])
        XCTAssertEqual(retry.existing, 2)
        let saved = try await store.load(3)
        XCTAssertEqual(saved.kind, .pdf)
        XCTAssertEqual(saved.data, pdf)
    }

    @MainActor
    func testAndroidBackupManagerAttachesAReceiptToAnExistingLiveTransaction() async throws {
        let facade = isolatedRestoreLedger()
        let receiptDirectory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = TransactionReceiptStore(directory: receiptDirectory)
        defer { try? FileManager.default.removeItem(at: receiptDirectory) }
        let reference = "synthetic-receipt-\(UUID().uuidString)"
        let merchant = "Receipt QA \(reference)"
        let pdf = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 16, height: 16)).pdfData { page in
            page.beginPage()
        }
        let backup = Data("""
        {"_format":"PennyWise Backup v1.3","database":{"transactions":[
          {"id":1,"dateTime":"2025-12-08T09:30:00","transactionHash":"\(reference)",
           "merchantName":"\(merchant)","amount":"2.125","currency":"JOD","transactionType":"EXPENSE",
           "category":"Food","receiptPath":"receipts/synthetic.pdf"}
         ]},"receipts":[{"path":"receipts/synthetic.pdf","data_base64":"\(pdf.base64EncodedString())"}]}
        """.utf8)
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("\(reference).pennywisebackup")
        try backup.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let manager = ExportImportManager(facade: facade, receiptStore: store)
        await manager.importBackup(from: file).value
        XCTAssertEqual(manager.pendingRestore?.receipts.count, 1)
        XCTAssertFalse(facade.getAllTransactions().contains { $0.merchantName == merchant })
        await manager.confirmRestore().value
        let row = try XCTUnwrap(facade.getAllTransactions().first { $0.merchantName == merchant })
        let first = try await store.load(row.transactionId)
        XCTAssertEqual(first.data, pdf)
        XCTAssertTrue(manager.statusMessage?.contains("Receipts added: 1") == true)

        await manager.importBackup(from: file).value
        await manager.confirmRestore().value
        XCTAssertEqual(facade.getAllTransactions().filter { $0.merchantName == merchant }.count, 1)
        XCTAssertTrue(manager.statusMessage?.contains("Kept existing: 1") == true)
    }

    func testAnAndroidBackupIsRecognisedByItsFormatHeader() {
        let android = Data("""
        {"_format": "PennyWise Backup v1.3", "_warning": "Synthetic", "metadata": {}, "database": {"transactions": []}}
        """.utf8)
        XCTAssertEqual(refusal(android), .android)
    }

    func testAnEncryptedAndroidBackupIsRecognisedByItsMagic() {
        var encrypted = Data("PWENC".utf8)
        encrypted.append(contentsOf: [1, 1, 0, 4, 0xBA, 0xF0] + Array(repeating: UInt8(7), count: 40))
        XCTAssertEqual(refusal(encrypted), .encryptedAndroid)
    }

    func testAndroidEnvelopeAuthenticatesEachFrameUsingTheAndroidPassphraseEncoding() throws {
        // Fixture generated with Java's PBKDF2WithHmacSHA256 and AES/GCM/NoPadding.
        let fixture = "UFdFTkMBAQABhqAAAQIDBAUGBwgJCgsMDQ4PEBESExQVFhcAAAAAM/x9XQygV+OASkujxU+ABTqqIOC+WlaTbJbwRh4q8/i4l6LkSryhvnVmdC11UgQXh3+RFwEAAAAvgVhcBKmqbde1Cyes12XbBjAvmCkJ5Vq8KfFkzOmtOlOyMCJxFLLMQkr9Uk8zN1U="
        let data = try XCTUnwrap(Data(base64Encoded: fixture))
        let passphrase = "Synthetic cafe\u{301} test"
        try AndroidBackupReader.validateEnvelope(data)
        let plain = try AndroidBackupReader.decrypt(data, passphrase: passphrase)
        XCTAssertEqual(String(decoding: plain, as: UTF8.self), #"{"_format":"PennyWise Backup v1.3","database":{"transactions":[]}}"#)
        XCTAssertThrowsError(try AndroidBackupReader.decrypt(data, passphrase: "Different synthetic phrase"))
        XCTAssertThrowsError(try AndroidBackupReader.validateEnvelope(data.dropLast()))
        XCTAssertThrowsError(try AndroidBackupReader.validateEnvelope(data + Data([0])))
        var modified = data
        modified[modified.count - 1] ^= 1
        XCTAssertThrowsError(try AndroidBackupReader.decrypt(modified, passphrase: passphrase))
    }

    @MainActor
    func testMixedAndroidBackupRequiresSourceChoiceAndPreviewsOnlySelectedRows() async throws {
        let facade = PennyWiseSharedFacade.companion.shared
        let before = try XCTUnwrap(facade.exportBackupSnapshot())
        let data = Data("""
        {"_format":"PennyWise Backup v1.3","database":{
          "profiles":[{"id":1,"name":"Fixture Personal","sortOrder":0},{"id":42,"name":"Fixture Work","sortOrder":1}],
          "transactions":[
            {"id":1,"dateTime":"2026-07-01T10:00:00","transactionHash":"fixture-personal",
             "merchantName":"Test Personal Shop","amount":"1.25","currency":"USD","transactionType":"EXPENSE","profileId":1},
            {"id":2,"dateTime":"2026-07-01T10:00:00","transactionHash":"fixture-work",
             "merchantName":"Test Work Shop","amount":"2.675","currency":"JOD","transactionType":"EXPENSE","profileId":42}
          ]}}
        """.utf8)
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("profile-merge-\(UUID().uuidString).pennywisebackup")
        try data.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }

        let manager = ExportImportManager(facade: facade)
        await manager.importBackup(from: file).value
        XCTAssertEqual(manager.pendingAndroidSource?.source.profiles.map(\.id), [1, 42])
        XCTAssertNil(manager.pendingRestore)
        await manager.confirmRestore().value
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), before)

        await manager.chooseAndroidProfile(42, includeShared: false).value
        XCTAssertNil(manager.pendingAndroidSource)
        let preview = try XCTUnwrap(manager.pendingRestore?.androidPreview)
        XCTAssertEqual(preview.sourceProfile?.name, "Fixture Work")
        XCTAssertEqual(preview.snapshot?.transactions.map(\.transactionHash), ["fixture-work"])
        XCTAssertEqual(preview.snapshot?.transactions.first?.amountMinor, 2_675)
        XCTAssertEqual(preview.snapshot?.transactions.first?.currency, "JOD")
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), before)
    }

    @MainActor
    func testAndroidBackupPreflightDoesNotWriteAndConfirmedMergeIsIdempotent() async throws {
        let facade = isolatedRestoreLedger()
        let before = try XCTUnwrap(facade.exportBackupSnapshot())
        let hash = "test-android-merge-\(UUID().uuidString)"
        let data = Data("""
        {
          "_format": "PennyWise Backup v1.3",
          "database": {
            "transactions": [
              {"id": 1, "amount": "10.005", "currency": "JOD", "merchantName": "Test Shop",
               "category": "Food", "transactionType": "EXPENSE", "transactionHash": "\(hash)",
               "dateTime": "2026-07-04T12:30:00", "groupId": 2}
            ],
            "transaction_groups": [
              {"id": 2, "name": "Test Trip \(hash)", "tripStart": "2026-07-01T00:00", "tripEnd": "2026-07-08T23:59:59"}
            ],
            "transaction_splits": [
              {"transactionId": 1, "category": "Food", "amount": "3.001"},
              {"transactionId": 1, "category": "Travel", "amount": "7.004"}
            ],
            "tags": [{"id": 3, "name": "Test Tag"}],
            "transaction_tag_cross_refs": [{"transactionId": 1, "tagId": 3}],
            "recurring_transactions": [{"id": 4}]
          }
        }
        """.utf8)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("merge-test-\(UUID().uuidString).pennywisebackup")
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        let manager = ExportImportManager(facade: facade)
        await manager.importBackup(from: url).value
        XCTAssertNil(manager.importRefusal)
        XCTAssertEqual(manager.pendingRestore?.isMerge, true)
        XCTAssertEqual(manager.pendingRestore?.androidPreview?.skippedRows, 1)
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), before)

        await manager.confirmRestore().value
        let once = try XCTUnwrap(facade.exportBackupSnapshot())
        let imported = try XCTUnwrap(once.transactions.first { $0.transactionHash == hash })
        XCTAssertEqual(imported.amountMinor, 10_005)
        XCTAssertEqual(imported.splits.map(\.amountMinor), [3_001, 7_004])
        XCTAssertEqual(imported.tags, ["Test Tag"])
        XCTAssertEqual(imported.tripUid, once.trips?.first { $0.name == "Test Trip \(hash)" }?.uid)
        XCTAssertEqual(once.transactions.count, before.transactions.count + 1)

        await manager.importBackup(from: url).value
        await manager.confirmRestore().value
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), once)
    }

    func testOtherFilesAreRefusedAsUnreadable() {
        XCTAssertEqual(refusal(Data()), .unreadable)
        XCTAssertEqual(refusal(Data("not json".utf8)), .unreadable)
        XCTAssertEqual(refusal(Data(#"{"name": "something else"}"#.utf8)), .unreadable)
        // Another app's JSON with a high `version` is not a newer PennyWise backup.
        XCTAssertEqual(refusal(Data(#"{"version": 3, "name": "something else"}"#.utf8)), .unreadable)
        XCTAssertEqual(refusal(Data(#"{"_format": "Another App Export"}"#.utf8)), .unreadable)
        XCTAssertEqual(refusal(json(version: 0)), .unreadable)
        // The right version but a missing section is damaged, not empty.
        XCTAssertEqual(refusal(Data(#"{"version": 2, "exportDate": "2026-01-01"}"#.utf8)), .unreadable)
    }

    func testEveryRefusalSaysNothingWasImported() {
        let all: [BackupReader.Refusal] = [.encryptedAndroid, .android, .newerVersion(9), .amountTooLarge, .invalidReceipts, .unreadable]
        for refusal in all {
            XCTAssertTrue(refusal.message.contains("Nothing was imported"), refusal.message)
        }
    }

    @MainActor
    func testARefusedImportWritesNothing() async throws {
        let facade = PennyWiseSharedFacade.companion.shared
        // The same rows at a readable version decode in full, so only the refusal keeps them out.
        let readable = try BackupReader.read(json(version: BackupPayload.currentVersion, filled: true)).get()
        XCTAssertEqual([readable.transactions.count, readable.categories.count, readable.budgets.count, readable.accounts.count], [1, 1, 1, 1])

        let before = try XCTUnwrap(facade.exportBackupSnapshot())
        let manager = ExportImportManager()
        let fixtures: [Data] = [
            Data("PWENC".utf8) + Data(repeating: 1, count: 32),
            Data(#"{"_format": "PennyWise Backup v1.3"}"#.utf8),
            json(version: BackupPayload.currentVersion + 1, filled: true),
        ]
        for fixture in fixtures {
            let url = FileManager.default.temporaryDirectory
                .appendingPathComponent("refused-\(UUID().uuidString).json")
            try fixture.write(to: url)
            defer { try? FileManager.default.removeItem(at: url) }
            await manager.importBackup(from: url).value
            XCTAssertNotNil(manager.importRefusal)
            XCTAssertNil(manager.pendingRestore)
            XCTAssertNil(manager.statusMessage)
            XCTAssertFalse(manager.isImporting)
        }
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), before)
    }

    // MARK: - Restore

    private let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }()
    /// 2026-06-15T00:00Z, inside June 2026 (UTC).
    private let midJune = Date(timeIntervalSince1970: 1_781_481_600)

    private func budgetJSON(
        dates: String,
        version: Int = 2,
        buckets: String = #"[{"categoryName": "Food", "limitMinor": 2000}]"#
    ) -> Data {
        Data("""
        {
          "version": \(version),
          "exportDate": "2026-06-15T00:00:00Z",
          "transactions": [],
          "categories": [],
          "budgets": [{"name": "Test Budget", "limitMinor": 5000, "periodType": "monthly", "groupType": "LIMIT",
                       "currency": "JOD", "isActive": true, "categoryBreakdowns": \(buckets)\(dates)}],
          "accounts": []
        }
        """.utf8)
    }

    func testV21RestoresAndWritesTypedAndOrdinaryBucketsWithTheSameName() throws {
        let dates = #", "startEpochMillis": 1772323200000, "endEpochMillis": 1775001600000, "repeatAnchor": 1"#
        let buckets = """
        [{"categoryName":"Investments","limitMinor":2001},
         {"categoryName":"Investments","limitMinor":3002,"matchType":"INVESTMENT"}]
        """
        let data = budgetJSON(dates: dates, version: 21, buckets: buckets)
        let snapshot = try BackupReader.read(data).get().snapshot(now: midJune, calendar: utc).get()
        let exported = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: midJune))
        let payload = try BackupReader.read(exported).get()
        XCTAssertEqual(payload.version, BackupPayload.currentVersion)
        let restored = try XCTUnwrap(payload.snapshot(now: midJune, calendar: utc).get().budgets.first)
        XCTAssertEqual(restored.startEpochMillis, 1_772_323_200_000)
        XCTAssertEqual(restored.endEpochMillis, 1_775_001_600_000)
        XCTAssertEqual(restored.limitMinor, 5_000)
        XCTAssertEqual(restored.currency, "JOD")
        XCTAssertEqual(restored.groupType, "LIMIT")
        XCTAssertEqual(restored.repeatAnchor?.int32Value, 1)
        XCTAssertEqual(restored.categoryLimits.map(\.categoryName), ["Investments", "Investments"])
        XCTAssertEqual(restored.categoryLimits.map(\.limitMinor), [2_001, 3_002])
        XCTAssertEqual(restored.categoryLimits.map(\.matchType), [nil, "INVESTMENT"])
    }

    func testOldBudgetBucketDefaultsAndUnsupportedTypeRefusals() throws {
        for version in 1...20 {
            let payload = try BackupReader.read(budgetJSON(dates: "", version: version)).get()
            let budget = try XCTUnwrap(payload.snapshot(now: midJune, calendar: utc).get().budgets.first)
            XCTAssertNil(budget.categoryLimits.first?.matchType)
        }
        for (version, bucketType) in [(20, "INVESTMENT"), (21, "INCOME"), (21, ""), (21, "investment")] {
            let buckets = """
            [{"categoryName":"Investments","limitMinor":2000,"matchType":"\(bucketType)"}]
            """
            XCTAssertThrowsError(try BackupReader.read(budgetJSON(dates: "", version: version, buckets: buckets)).get()) {
                XCTAssertEqual($0 as? BackupReader.Refusal, .unsupportedBudgetBuckets)
            }
        }
        let duplicateTypes = """
        [{"categoryName":"Investments","limitMinor":2000,"matchType":"INVESTMENT"},
         {"categoryName":"Other Investing","limitMinor":3000,"matchType":"INVESTMENT"}]
        """
        XCTAssertThrowsError(try BackupReader.read(budgetJSON(dates: "", version: 21, buckets: duplicateTypes)).get()) {
            XCTAssertEqual($0 as? BackupReader.Refusal, .unreadable)
        }
    }

    func testABudgetKeepsTheDatesItWasBackedUpWith() throws {
        // March 2026 (UTC): restoring in June must not move it to June, or to all time.
        let data = budgetJSON(dates: #", "startEpochMillis": 1772323200000, "endEpochMillis": 1775001600000"#)
        let budget = try XCTUnwrap(BackupReader.read(data).get().snapshot(now: midJune, calendar: utc).get().budgets.first)
        XCTAssertEqual(budget.startEpochMillis, 1_772_323_200_000)
        XCTAssertEqual(budget.endEpochMillis, 1_775_001_600_000)
        XCTAssertEqual(budget.categoryLimits.map(\.limitMinor), [2000])
    }

    func testABudgetFromAnOlderFileGetsThisMonthNotAllTime() throws {
        let budget = try XCTUnwrap(BackupReader.read(budgetJSON(dates: "")).get().snapshot(now: midJune, calendar: utc).get().budgets.first)
        XCTAssertEqual(budget.startEpochMillis, 1_780_272_000_000) // 2026-06-01T00:00Z
        XCTAssertEqual(budget.endEpochMillis, 1_782_864_000_000) // 2026-07-01T00:00Z, exclusive
    }

    func testABudgetWithAPlaceholderPeriodGetsThisMonthNotAllTime() throws {
        // The 0…Int64.max an older restore stored, and a period the exporter would drop, both read as no dates.
        for dates in [#", "startEpochMillis": 0, "endEpochMillis": 9223372036854775807"#, #", "startEpochMillis": 0, "endEpochMillis": 86400000"#] {
            let budget = try XCTUnwrap(BackupReader.read(budgetJSON(dates: dates)).get().snapshot(now: midJune, calendar: utc).get().budgets.first)
            XCTAssertEqual(budget.startEpochMillis, 1_780_272_000_000, dates) // 2026-06-01T00:00Z
            XCTAssertEqual(budget.endEpochMillis, 1_782_864_000_000, dates)
        }
    }

    func testAnAmountThatCantConvertRefusesTheWholeFile() throws {
        // v1 JOD amounts take × 10; a last row past Int64.max / 10 can't, so nothing is restored.
        let payload = try BackupReader.read(json(version: 1, amountMinor: Int64.max / 5, filled: true)).get()
        guard case .failure(let refusal) = payload.snapshot() else { return XCTFail("restored a row it couldn't convert") }
        XCTAssertEqual(refusal, .amountTooLarge)
    }

    func testANegativeAmountRefusesTheWholeFile() throws {
        for amount: Int64 in [-1250, Int64.min] {
            let payload = try BackupReader.read(json(version: BackupPayload.currentVersion, amountMinor: amount, filled: true)).get()
            guard case .failure(let refusal) = payload.snapshot() else { return XCTFail("restored amount \(amount)") }
            XCTAssertEqual(refusal, .unreadable)
        }
    }

    func testAZeroAmountRestores() throws {
        // A bank SMS can read as zero and is stored as it is; one such row must not refuse the whole file.
        let payload = try BackupReader.read(json(version: BackupPayload.currentVersion, amountMinor: 0, filled: true)).get()
        XCTAssertEqual(try payload.snapshot().get().transactions.map(\.amountMinor), [0])
    }

    func testAnExportedBudgetWithAPlaceholderPeriodIsWrittenWithoutDates() throws {
        let placeholder = SharedBackupBudget(
            name: "Test Budget", limitMinor: 5000, periodType: "monthly", groupType: "LIMIT", currency: "JOD",
            isActive: true, startEpochMillis: 0, endEpochMillis: Int64.max, categoryLimits: [],
            repeatAnchor: nil, rolloverSinceEpochMillis: nil, weekendRegion: ""
        )
        let snapshot = SharedBackupSnapshot(categories: [], accounts: [], budgets: [placeholder], transactions: [], goals: nil, loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: midJune))
        let budget = try XCTUnwrap(BackupReader.read(data).get().budgets.first)
        XCTAssertNil(budget.startEpochMillis)
        XCTAssertNil(budget.endEpochMillis)
    }

    func testATransactionKeepsItsSmsIdentityAndBalanceThroughAFile() throws {
        let tx = SharedBackupTransaction(
            merchantName: "Test Merchant", category: "Food", amountMinor: 10_005, currency: "JOD",
            transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
            bankName: "Test Bank", accountLast4: "0001", transactionHash: "test-hash", reference: "test-ref",
            balanceAfterMinor: KotlinLong(value: 115_000), isRefund: false, excludedFromAnalytics: false, splits: [],
            transferPairId: nil, isTransferIn: false, tags: [], tripUid: nil, reimbursementStatus: nil, ruleLocalTimestamp: nil
        )
        let snapshot = SharedBackupSnapshot(categories: [], accounts: [], budgets: [], transactions: [tx], goals: nil, loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: midJune))
        let restored = try XCTUnwrap(BackupReader.read(data).get().snapshot().get().transactions.first)
        XCTAssertEqual(restored.transactionHash, "test-hash")
        XCTAssertEqual(restored.reference, "test-ref")
        XCTAssertEqual(restored.balanceAfterMinor?.int64Value, 115_000)
    }

    func testAManualAccountKeepsItsOpeningThroughAFile() throws {
        let manual = SharedBackupAccount(
            bankName: "Test Wallet", accountLast4: "0001", balanceMinor: 89_995, currency: "JOD", accountType: "SAVINGS",
            isCreditCard: false, updatedAtEpochMillis: 1_781_481_600_000, openingBalanceMinor: KotlinLong(value: 100_000),
            lowBalanceThresholdMinor: nil
        )
        let reported = SharedBackupAccount(
            bankName: "Test Bank", accountLast4: "0002", balanceMinor: 5_000, currency: "JOD", accountType: "SAVINGS",
            isCreditCard: false, updatedAtEpochMillis: 1_781_481_600_000, openingBalanceMinor: nil, lowBalanceThresholdMinor: nil
        )
        let snapshot = SharedBackupSnapshot(categories: [], accounts: [manual, reported], budgets: [], transactions: [], goals: nil, loans: nil, trips: nil, extras: nil)
        let data = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: midJune))
        let restored = try BackupReader.read(data).get().snapshot().get().accounts
        XCTAssertEqual(restored.map { $0.openingBalanceMinor?.int64Value }, [100_000, nil])
    }

    func testAnAccountFromAnOlderFileIsRestoredAsAReportedBalance() throws {
        let account = try XCTUnwrap(BackupReader.read(json(version: 2, filled: true)).get().snapshot().get().accounts.first)
        XCTAssertNil(account.openingBalanceMinor)
        XCTAssertEqual(account.balanceMinor, 1000)
    }

    func testAnAccountWithNoTypeKeepsNoType() throws {
        // An SMS-reported card has no type; restoring it as Savings would badge a card as Savings.
        let data = Data("""
        {
          "version": 2,
          "exportDate": "2026-06-15T00:00:00Z",
          "transactions": [],
          "categories": [],
          "budgets": [],
          "accounts": [{"bankName": "Test Bank", "accountLast4": "0001", "balanceMinor": 5000, "currency": "JOD", "isCreditCard": true}]
        }
        """.utf8)
        let account = try XCTUnwrap(BackupReader.read(data).get().snapshot().get().accounts.first)
        XCTAssertNil(account.accountType)
        XCTAssertTrue(account.isCreditCard)
    }

    func testManualExchangeRateArchiveKeepsExactV22ValuesAndLeavesLegacyRatesUnset() throws {
        let legacy = Data(#"""
        {"version":21,"exportDate":"2026-06-15T00:00:00Z","transactions":[],"categories":[],"budgets":[],"accounts":[],"extras":{}}
        """#.utf8)
        XCTAssertNil(try BackupReader.read(legacy).get().snapshot().get().extras?.manualExchangeRates)
        let current = Data(#"""
        {"version":22,"exportDate":"2026-06-15T00:00:00Z","transactions":[],"categories":[],"budgets":[],"accounts":[],
         "extras":{"manualExchangeRates":[
            {"fromCurrency":"USD","toCurrency":"JOD","rateMicros":709125,"updatedAtEpochMillis":1781481600125,"expiresAtEpochMillis":9223372036854775807}
         ]}}
        """#.utf8)
        let original = try BackupReader.read(current).get().snapshot().get()
        let row = try XCTUnwrap(original.extras?.manualExchangeRates?.first)
        XCTAssertEqual(row.fromCurrency, "USD")
        XCTAssertEqual(row.toCurrency, "JOD")
        XCTAssertEqual(row.rateMicros, 709_125)
        XCTAssertEqual(row.updatedAtEpochMillis, 1_781_481_600_125)
        XCTAssertEqual(row.expiresAtEpochMillis, Int64.max)

        let encoded = try JSONEncoder().encode(BackupPayload(exporting: original, exportDate: midJune))
        let restored = try BackupReader.read(encoded).get()
        XCTAssertEqual(restored.version, 22)
        XCTAssertEqual(try restored.snapshot().get().extras?.manualExchangeRates, [row])
        let invalid = Data(String(decoding: current, as: UTF8.self).replacingOccurrences(of: "709125", with: "0").utf8)
        XCTAssertEqual(refusal(invalid), .unreadable)
    }

    @MainActor
    func testAndroidRulePreviewCountsEligibleRulesAndExplainsWhatIsSkipped() throws {
        let archive = #"""
        {"_format":"PennyWise Backup v1.3","database":{"rules":[
          {"id":"fixture-rule-ok","name":"Fixture Rule","description":null,"priority":100,"isActive":true,
           "conditions":"[{\"field\":\"MERCHANT\",\"operator\":\"STARTS_WITH\",\"value\":\"Fixture Store\"}]",
           "actions":"[{\"field\":\"CATEGORY\",\"actionType\":\"SET\",\"value\":\"Food\"}]",
           "createdAt":"2026-06-15T00:00:00","updatedAt":"2026-06-15T01:00:00"},
          {"id":"fixture-rule-template","isSystemTemplate":true}
        ]}}
        """#
        let preview = SharedAndroidBackupReader.shared.parse(text: archive, timeZoneId: "Asia/Amman")
        let pending = ExportImportManager.PendingRestore(snapshot: try XCTUnwrap(preview.snapshot), androidPreview: preview)
        XCTAssertTrue(pending.summary.contains("1 rule"), pending.summary)
        XCTAssertTrue(pending.message.contains("Unsupported Smart Rules (1)"), pending.message)
        XCTAssertTrue(pending.message.contains("first matching rule"), pending.message)
    }

    @MainActor
    func testAReadableBackupWaitsForConfirmationBeforeWriting() async throws {
        let facade = PennyWiseSharedFacade.companion.shared
        let before = try XCTUnwrap(facade.exportBackupSnapshot())
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("readable-\(UUID().uuidString).json")
        try json(version: BackupPayload.currentVersion, filled: true).write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        let manager = ExportImportManager()
        await manager.importBackup(from: url).value

        XCTAssertNil(manager.importRefusal)
        let summary = try XCTUnwrap(manager.pendingRestore?.summary)
        for part in ["1 transaction", "1 category", "1 budget", "1 account"] {
            XCTAssertTrue(summary.contains(part), summary)
        }
        // The fixture's exportDate, 2026-01-01T00:00:00Z.
        XCTAssertEqual(manager.pendingRestore?.madeOn, Date(timeIntervalSince1970: 1_767_225_600))
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), before)
    }

    @MainActor
    func testARestoreThatFailsOnItsLastRowChangesNothing() throws {
        let facade = isolatedRestoreLedger()
        // Every stored row a backup covers, so a same-sized replacement can't pass for no change.
        let before = try XCTUnwrap(facade.exportBackupSnapshot())
        func tx(_ hash: String) -> SharedBackupTransaction {
            SharedBackupTransaction(
                merchantName: "Test Merchant", category: "Food", amountMinor: 1000, currency: "JOD",
                transactionType: "EXPENSE", occurredAtEpochMillis: 1_781_481_600_000, note: nil,
                bankName: nil, accountLast4: nil, transactionHash: hash, reference: nil, balanceAfterMinor: nil,
                isRefund: false, excludedFromAnalytics: false, splits: [],
                transferPairId: nil, isTransferIn: false, tags: [], tripUid: nil, reimbursementStatus: nil, ruleLocalTimestamp: nil
            )
        }
        // Every row is valid on its own; the last repeats a hash, so its insert fails after the rest went in.
        let snapshot = SharedBackupSnapshot(
            categories: [SharedBackupCategory(name: "Test Category", colorHex: "#336699", isIncome: false, isSystem: false, displayOrder: 0, parentName: nil)],
            accounts: [],
            budgets: [],
            transactions: [tx("test-hash-1"), tx("test-hash-2"), tx("test-hash-2")],
            goals: nil, loans: nil, trips: nil, extras: nil
        )

        let result = facade.restoreBackup(snapshot: snapshot)

        XCTAssertNotNil(result.error)
        XCTAssertEqual(result.transactions, 0)
        XCTAssertEqual(try XCTUnwrap(facade.exportBackupSnapshot()), before)
    }

    @MainActor
    private func isolatedRestoreLedger() -> PennyWiseSharedFacade {
        let profiles = PennyWiseSharedFacade.companion
        let previous = profiles.shared.profileId
        let id = UUID().uuidString.lowercased()
        let facade = profiles.facadeForProfile(profileId: id)
        profiles.selectProfile(profileId: id)
        addTeardownBlock {
            profiles.selectProfile(profileId: previous)
            try await facade.clearProfileLedger()
        }
        return facade
    }

    private func refusal(_ data: Data) -> BackupReader.Refusal? {
        if case .failure(let refusal) = BackupReader.read(data) { return refusal }
        return nil
    }
}
