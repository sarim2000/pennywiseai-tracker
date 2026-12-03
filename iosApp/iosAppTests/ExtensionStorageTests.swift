import Shared
import UIKit
import XCTest
@testable import iosApp

final class ExtensionStorageTests: XCTestCase {
    func testProfileCatalogKeepsShortcutTargetIndependentFromActiveProfile() throws {
        let suite = "TestLedgerProfiles.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let named = LocalLedgerProfile(id: "02a318f8-a32c-49ce-902c-7befd96427cb", name: "Test Work")
        let original = LocalProfileCatalog(
            profiles: [.personal, named], activeID: named.id, shortcutID: LocalLedgerProfile.personalID
        )
        try LocalProfilePreferences.save(original, defaults: defaults)
        let restored = LocalProfilePreferences.catalog(defaults: defaults)
        XCTAssertEqual(restored.active.id, named.id)
        XCTAssertEqual(restored.shortcut.id, LocalLedgerProfile.personalID)
        XCTAssertEqual(LocalProfilePreferences.key("balanceHistory", profileId: LocalLedgerProfile.personalID), "balanceHistory")
        XCTAssertNotEqual(LocalProfilePreferences.key("balanceHistory", profileId: named.id), "balanceHistory")
        XCTAssertNotEqual(PendingAiSms.fileURL(profileID: named.id), PendingAiSms.fileURL(profileID: LocalLedgerProfile.personalID))
        XCTAssertNotEqual(FolderBackupStore.appStorage(profileID: named.id).directory, FolderBackupStore.appStorage().directory)
        XCTAssertFalse(SubscriptionReminders.notificationPrefix(profileID: named.id).hasPrefix(
            SubscriptionReminders.notificationPrefix(profileID: LocalLedgerProfile.personalID)
        ))
        let pending = PendingLedgerErase(profileID: named.id, removeProfile: true)
        try LocalProfilePreferences.writePendingErase(pending, defaults: defaults)
        XCTAssertEqual(LocalProfilePreferences.pendingErase(defaults: defaults), pending)
        try LocalProfilePreferences.writePendingErase(nil, defaults: defaults)
        XCTAssertNil(LocalProfilePreferences.pendingErase(defaults: defaults))
    }
    func testWidgetSnapshotExpiresAndCanBeRemovedImmediately() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = WidgetSnapshotStore(root: root)
        let time = Date(timeIntervalSince1970: 1_000)
        let expiry = time.addingTimeInterval(60)
        let summary = WidgetSnapshot.Summary(
            rows: [.init(title: "Test Budget", amount: "JOD 1.235")],
            expires: expiry
        )
        let original = WidgetSnapshot(generatedAt: time, summaries: [WidgetSnapshot.Kind.budgets.rawValue: summary])
        try store.write(original)

        let stored = try XCTUnwrap(store.load())
        XCTAssertEqual(stored.summary(for: .budgets, at: time), summary)
        XCTAssertNil(stored.summary(for: .budgets, at: expiry))
        XCTAssertTrue(store.remove())
        XCTAssertNil(store.load())
    }

    func testFinancialWidgetURLsOpenOnlyKnownDestinations() throws {
        let targets: [WidgetSnapshot.Kind: AppTab] = [
            .budgets: .settings, .recent: .transactions, .spending: .analytics,
            .goals: .settings, .bills: .settings, .challenge: .settings,
        ]
        for kind in WidgetSnapshot.Kind.allCases {
            XCTAssertEqual(kind.destinationURL.absoluteString, "pennywise://widget/\(kind.rawValue)")
            XCTAssertEqual(WidgetSnapshot.Kind(destinationURL: kind.destinationURL), kind)
            XCTAssertEqual(AppDestination.financialWidget(kind).tab, targets[kind])
        }
        for text in [
            "pennywise://add", "pennywise://widget", "pennywise://widget/unknown",
            "pennywise://widget/budgets/anything", "pennywise://widget/budgets?profile=anything",
            "pennywise://widget/budgets#goals", "pennywise://widget/%62udgets", "https://widget/budgets",
        ] {
            XCTAssertNil(WidgetSnapshot.Kind(destinationURL: try XCTUnwrap(URL(string: text))), text)
        }
    }

    func testFinancialWidgetNavigationWaitsForForegroundUnlockInItsProfile() {
        let request = AppNavigationRequest(destination: .financialWidget(.budgets), profileID: "fixture-a")
        XCTAssertFalse(request.canOpen(profileID: "fixture-a", isLocked: true, isForeground: true))
        XCTAssertFalse(request.canOpen(profileID: "fixture-a", isLocked: false, isForeground: false))
        XCTAssertFalse(request.canOpen(profileID: "fixture-b", isLocked: false, isForeground: true))
        XCTAssertTrue(request.canOpen(profileID: "fixture-a", isLocked: false, isForeground: true))
    }

    func testWidgetBudgetRowsRequireAnActiveHalfOpenWindowBeforeTheRowCap() {
        func budget(_ id: Int64, from start: Int64, through end: Int64, active: Bool = true) -> SharedBudgetItem {
            SharedBudgetItem(
                id: id, name: "Fixture Budget \(id)", limitMinor: 10_005, spentMinor: 2_005, periodType: "custom",
                groupType: "LIMIT", currency: "JOD", isActive: active, categoryBreakdowns: [],
                startEpochMillis: start, endEpochMillis: end, baseLimitMinor: 10_005, rolloverMinor: 0,
                repeatAnchor: nil, rolloverEnabled: false, weekendRegion: ""
            )
        }
        let budgets = [
            budget(1, from: 60, through: 100), budget(2, from: 101, through: 289),
            budget(3, from: 90, through: 110, active: false),
            budget(4, from: 100, through: 101), budget(5, from: 99, through: 109),
            budget(6, from: 88, through: 101), budget(7, from: 90, through: 102),
        ]
        XCTAssertEqual(WidgetSnapshotPublisher.currentBudgets(from: budgets, at: 100).map(\.id), [4, 5, 6])
        XCTAssertEqual(WidgetSnapshotPublisher.currentBudgets(from: budgets, at: 101).map(\.id), [2, 5, 7])
    }

    func testShareInboxKeepsItemsSeparateAndEnforcesCapacity() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let inbox = ShareInbox(root: root)
        let content = Data("Synthetic message".utf8)
        for _ in 0..<8 { try inbox.enqueue(content, kind: .text) }
        XCTAssertThrowsError(try inbox.enqueue(content, kind: .text)) { error in
            guard case .full = error as? ShareInbox.QueueError else { return XCTFail("Unexpected error") }
        }
        let items = inbox.pending()
        XCTAssertEqual(Set(items.map(\.id)).count, 8)
        XCTAssertEqual(try ShareInbox.read(items[0].url, limit: items[0].kind.maximumBytes), content)
        try inbox.remove(items[0])
        try inbox.enqueue(Data("Another synthetic message".utf8), kind: .text)
        XCTAssertEqual(inbox.pending().count, 8)
        XCTAssertFalse(inbox.pending().contains { $0.id == items[0].id })
    }

    func testOcrDraftUsesTheTotalAndKeepsItsCurrency() throws {
        let draft = try XCTUnwrap(SharedImageRecognition.draft(from: [
            "Test Market",
            "Subtotal 1.00",
            "Tax 0.235",
            "Total JOD 1.235"
        ], currency: "USD"))
        XCTAssertEqual(draft.merchant, "Test Market")
        XCTAssertEqual(draft.currency, "JOD")
        XCTAssertEqual(draft.amountMinor, 1235)
    }

    func testShareImagesOnlyQueueBoundedPixelRepresentations() throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 3_000, height: 60), format: format).image { context in
            context.cgContext.setFillColor(UIColor.white.cgColor)
            context.fill(CGRect(x: 0, y: 0, width: 3_000, height: 60))
        }
        let archive = try NSKeyedArchiver.archivedData(withRootObject: image, requiringSecureCoding: true)
        XCTAssertThrowsError(try SharedImagePayload.normalized(archive))
        let unrelated = try NSKeyedArchiver.archivedData(withRootObject: NSString(string: "Test object"), requiringSecureCoding: true)
        XCTAssertThrowsError(try SharedImagePayload.normalizedProviderArchive(unrelated))

        let png = try XCTUnwrap(image.pngData())
        for jpeg in [
            try SharedImagePayload.normalized(png),
            try SharedImagePayload.normalized(image),
            try SharedImagePayload.normalizedProviderArchive(archive)
        ] {
            XCTAssertEqual(Array(jpeg.prefix(2)), [0xFF, 0xD8])
            let decoded = try XCTUnwrap(UIImage(data: jpeg)?.cgImage)
            XCTAssertEqual(decoded.width, 2_400)
            XCTAssertEqual(decoded.height, 48)
        }
    }

    func testParserReportRequiresAnExplicitSampleAndMasksIdentifiers() {
        let original = "Your card ٢٠٤٧ spent JOD 1.235 at TestName. Ref 938273. example@test.invalid"
        let example = ParserReportDraft.redact(original)
        XCTAssertEqual(ParserReportDraft.redact("1.235"), "1.111")
        XCTAssertEqual(ParserReportDraft.redact("JOD"), "JOD")
        XCTAssertEqual(ParserReportDraft.redact("TestName"), "EXAMPLE")
        XCTAssertTrue(example.contains("spent") && example.contains("JOD") && example.contains(" at "), example)
        for privateValue in ["٢٠٤٧", "1.235", "TestName", "938273", "example@test.invalid"] {
            XCTAssertFalse(example.contains(privateValue), example)
        }
        let markedDigits = ParserReportDraft.redact("Your card 2️⃣0️⃣")
        XCTAssertFalse(markedDigits.contains("2"), markedDigits)
        XCTAssertFalse(markedDigits.contains("0"), markedDigits)
        XCTAssertEqual(ParserReportDraft.redact("you@bank.to paid@upi"), "EXAMPLE EXAMPLE")
        let defaultReport = ParserReportDraft.make(bank: "Sample Bank", region: "JOD", problem: "Wrong amount", approvedSample: nil)
        XCTAssertFalse(defaultReport.contains("Reviewed example message"))
        let approved = ParserReportDraft.make(bank: "Sample Bank", region: "JOD", problem: "Wrong amount", approvedSample: example)
        XCTAssertTrue(approved.contains(example))
    }

    func testParserReportPrivacyUsesTheSameTextForPreviewAndSharing() {
        let unmasked = "Test checkout of JOD 8.125"
        let report = ParserReportPreviewContent(text: unmasked)
        XCTAssertEqual(report.visibleReport(hidingAmounts: false), unmasked)
        XCTAssertEqual(report.visibleReport(hidingAmounts: true), "Test checkout of ••••")
    }

    func testBudgetAlertPersistsHighestThresholdForEachCycle() throws {
        var ledger = BudgetAlertLedger()
        func candidate(spent: Int64, start: Int64 = 10, end: Int64 = 20) -> BudgetAlertLedger.Candidate {
            .init(id: 1, start: start, end: end, spent: spent, limit: 100)
        }

        XCTAssertEqual(ledger.evaluate([candidate(spent: 79)], at: 15), [])
        XCTAssertEqual(ledger.evaluate([candidate(spent: 80)], at: 15), .near)
        let encoded = try JSONEncoder().encode(ledger)
        ledger = try JSONDecoder().decode(BudgetAlertLedger.self, from: encoded)
        XCTAssertEqual(ledger.evaluate([candidate(spent: 92)], at: 15), [])
        XCTAssertEqual(ledger.evaluate([candidate(spent: 100)], at: 15), .reached)
        XCTAssertEqual(ledger.evaluate([candidate(spent: 83)], at: 15), [])
        XCTAssertEqual(ledger.evaluate([candidate(spent: 90, start: 20, end: 30)], at: 22), .near)
    }

    private func temporaryDirectory() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
}
