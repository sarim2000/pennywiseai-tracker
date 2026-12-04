import Shared
import UIKit
import UserNotifications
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

    @MainActor
    func testPlanningNotificationsOpenOnlyTheMatchingProfileAndDestination() async throws {
        let suite = "PlanningNotificationFixture.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let personal = LocalLedgerProfile.personalID
        let other = "02a318f8-a32c-49ce-902c-7befd96427cb"

        for (destination, expected, identifier) in [
            (PlanningNotificationLink.Destination.budgets, WidgetSnapshot.Kind.budgets,
             BudgetAlerts.notificationPrefix(personal) + UUID().uuidString),
            (.bills, .bills, SubscriptionReminders.notificationPrefix(profileID: personal) + "22"),
        ] {
            let metadata = PlanningNotificationLink.metadata(for: destination, profileID: personal, defaults: defaults)
            XCTAssertEqual(metadata.count, 2)
            XCTAssertFalse(metadata.values.contains(personal))
            let link = try XCTUnwrap(PlanningNotificationLink(
                actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: metadata
            ))
            let request = try XCTUnwrap(link.navigationRequest(
                identifier: identifier, activeProfileID: personal, erasingProfileID: nil, defaults: defaults
            ))
            XCTAssertEqual(request.destination, .financialWidget(expected))
            XCTAssertEqual(request.destination.tab, .settings)
            let scope = PlanningNotificationLink.currentScope(profileID: personal, defaults: defaults)
            XCTAssertTrue(request.canOpen(profileID: personal, isLocked: false, isForeground: true, currentNotificationScope: scope))
            XCTAssertFalse(request.canOpen(profileID: personal, isLocked: true, isForeground: true, currentNotificationScope: scope))
            XCTAssertFalse(request.canOpen(profileID: personal, isLocked: false, isForeground: false, currentNotificationScope: scope))
            XCTAssertNil(link.navigationRequest(identifier: identifier, activeProfileID: other, erasingProfileID: nil, defaults: defaults))
            XCTAssertNil(link.navigationRequest(identifier: identifier, activeProfileID: personal, erasingProfileID: personal, defaults: defaults))
        }
    }

    func testSummaryPeriodsAndRemindersUseTheLedgerCalendar() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "America/Los_Angeles"))
        calendar.firstWeekday = 2
        let localNoon = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 3, day: 8, hour: 12)))
        let day = LedgerSummaryCadence.daily.period(on: localNoon, calendar: calendar)
        XCTAssertEqual(day.duration, 23 * 60 * 60)
        let priorDay = LedgerSummaryCadence.daily.previousPeriod(before: day, calendar: calendar)
        XCTAssertEqual(priorDay.end, day.start)

        let week = LedgerSummaryCadence.weekly.period(on: localNoon, calendar: calendar)
        XCTAssertEqual(week, AnalyticsReviewCycle.week.latestCompleted(on: localNoon, calendar: calendar))
        XCTAssertLessThan(week.end, localNoon)
        XCTAssertEqual(calendar.component(.weekday, from: week.start), 2)
        XCTAssertEqual(LedgerSummaryCadence.daily.dateComponents(calendar: calendar), DateComponents(hour: 21, minute: 0))
        XCTAssertEqual(LedgerSummaryCadence.weekly.dateComponents(calendar: calendar), DateComponents(hour: 10, minute: 0, weekday: 2))
    }

    @MainActor
    func testSummaryNotificationRequiresItsEnabledCadenceAndCurrentProfileScope() throws {
        let suite = "SummaryNotificationFixture.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let profile = LocalLedgerProfile.personalID
        let other = "02a318f8-a32c-49ce-902c-7befd96427cb"
        for cadence in LedgerSummaryCadence.allCases {
            let token = UUID()
            defaults.set(token.uuidString, forKey: cadence.key(profile))
            let notification = LedgerSummaryReminders.request(for: cadence, profileID: profile, token: token, defaults: defaults)
            XCTAssertEqual(notification.content.userInfo.count, 2)
            XCTAssertNil(notification.content.sound)
            XCTAssertEqual((notification.trigger as? UNCalendarNotificationTrigger)?.repeats, true)
            XCTAssertNotEqual(notification.identifier, cadence.identifier(profileID: other, token: token))
            let link = try XCTUnwrap(PlanningNotificationLink(
                actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: notification.content.userInfo
            ))
            XCTAssertNil(PlanningNotificationLink(
                actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: false, userInfo: notification.content.userInfo
            ))
            XCTAssertNil(PlanningNotificationLink(
                actionIdentifier: BillReminderAction.skip.rawValue, isLocal: true, userInfo: notification.content.userInfo
            ))
            let matched = try XCTUnwrap(link.navigationRequest(
                identifier: notification.identifier, activeProfileID: profile, erasingProfileID: nil, defaults: defaults
            ))
            XCTAssertEqual(matched.destination, .ledgerSummary(cadence, token: token))
            XCTAssertFalse(matched.canOpen(
                profileID: profile, isLocked: true, isForeground: true,
                currentNotificationScope: PlanningNotificationLink.currentScope(profileID: profile, defaults: defaults)
            ))
            XCTAssertNil(link.navigationRequest(
                identifier: notification.identifier, activeProfileID: other, erasingProfileID: nil, defaults: defaults
            ))
            XCTAssertNil(link.navigationRequest(
                identifier: notification.identifier, activeProfileID: profile, erasingProfileID: profile, defaults: defaults
            ))
            defaults.set(UUID().uuidString, forKey: cadence.key(profile))
            XCTAssertNil(link.navigationRequest(
                identifier: notification.identifier, activeProfileID: profile, erasingProfileID: nil, defaults: defaults
            ))
        }
    }

    @MainActor
    func testMalformedPlanningNotificationsAndNonDefaultActionsAreIgnored() async throws {
        let suite = "PlanningNotificationFixture.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let profile = LocalLedgerProfile.personalID
        let metadata = PlanningNotificationLink.metadata(for: .bills, profileID: profile, defaults: defaults)
        for invalid in [
            [:],
            metadata.merging(["pennywisePlanningRoute": "pennywise://widget/budgets"]) { _, invalid in invalid },
            metadata.merging(["pennywisePlanningScope": "invalid-token"]) { _, invalid in invalid },
            metadata.merging(["merchant": "Synthetic"]) { _, invalid in invalid },
        ] {
            XCTAssertNil(PlanningNotificationLink(actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: invalid))
        }
        XCTAssertNil(PlanningNotificationLink(actionIdentifier: UNNotificationDismissActionIdentifier, isLocal: true, userInfo: metadata))
        XCTAssertNil(PlanningNotificationLink(actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: false, userInfo: metadata))
        let bill = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: metadata
        ))
        for identifier in [
            BudgetAlerts.notificationPrefix(profile) + UUID().uuidString,
            SubscriptionReminders.notificationPrefix(profileID: profile) + "02",
            SubscriptionReminders.notificationPrefix(profileID: "other") + "22",
        ] {
            XCTAssertNil(bill.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: defaults))
        }
    }

    @MainActor
    func testRecreatedProfileRejectsEarlierNotificationsAndQueuedRequests() async throws {
        let suite = "PlanningNotificationFixture.\(UUID().uuidString)"
        let before = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { before.removePersistentDomain(forName: suite) }
        let profile = LocalLedgerProfile.personalID
        let identifier = SubscriptionReminders.notificationPrefix(profileID: profile) + "22"
        let original = PlanningNotificationLink.metadata(for: .bills, profileID: profile, defaults: before)
        let old = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: original
        ))
        let reopened = try XCTUnwrap(UserDefaults(suiteName: suite))
        let queued = try XCTUnwrap(old.navigationRequest(
            identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: reopened
        ))
        PlanningNotificationLink.retireScope(profileID: profile, defaults: reopened)
        XCTAssertNil(old.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: reopened))
        let fresh = PlanningNotificationLink.metadata(for: .bills, profileID: profile, defaults: reopened)
        XCTAssertNotEqual(original, fresh)
        let scope = PlanningNotificationLink.currentScope(profileID: profile, defaults: reopened)
        XCTAssertFalse(queued.canOpen(profileID: profile, isLocked: false, isForeground: true, currentNotificationScope: scope))
        XCTAssertNil(old.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: reopened))
        let new = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: fresh
        ))
        XCTAssertNotNil(new.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: reopened))
    }

    @MainActor
    func testSavedBankSmsNotificationUsesAnOpaqueProfileScopedTargetAcrossRelaunch() async throws {
        let suite = "SavedSmsNotificationFixture.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let personal = LocalLedgerProfile.personalID
        let other = "02a318f8-a32c-49ce-902c-7befd96427cb"
        let token = UUID()
        let transactionID: Int64 = 4_321
        let metadata = try XCTUnwrap(SavedTransactionNotificationTargets.register(
            token: token, transactionID: transactionID, profileID: personal, defaults: defaults
        ))
        XCTAssertEqual(metadata.count, 2)
        XCTAssertFalse(metadata.values.contains(String(transactionID)))
        XCTAssertFalse(metadata.values.contains(token.uuidString))
        XCTAssertNil(SavedTransactionNotificationTargets.register(
            token: token, transactionID: 6_543, profileID: personal, defaults: defaults
        ))

        let reopened = try XCTUnwrap(UserDefaults(suiteName: suite))
        let link = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: metadata
        ))
        let identifier = BankSmsImport.notificationPrefix(personal) + token.uuidString
        let request = try XCTUnwrap(link.navigationRequest(
            identifier: identifier, activeProfileID: personal, erasingProfileID: nil, defaults: reopened
        ))
        XCTAssertEqual(request.destination, .savedTransactionNotification(token))
        XCTAssertEqual(request.destination.tab, .transactions)
        XCTAssertEqual(SavedTransactionNotificationTargets.transactionID(for: token, profileID: personal, defaults: reopened), transactionID)
        XCTAssertNil(SavedTransactionNotificationTargets.transactionID(for: token, profileID: other, defaults: reopened))
        XCTAssertNil(link.navigationRequest(identifier: identifier, activeProfileID: other, erasingProfileID: nil, defaults: reopened))
        XCTAssertNil(link.navigationRequest(
            identifier: BudgetAlerts.notificationPrefix(personal) + token.uuidString,
            activeProfileID: personal, erasingProfileID: nil, defaults: reopened
        ))

        SavedTransactionNotificationTargets.clear(profileID: personal, defaults: reopened)
        XCTAssertNil(SavedTransactionNotificationTargets.transactionID(for: token, profileID: personal, defaults: defaults))
    }

    func testOnlySavedTransactionAlertsCarryAnExactTarget() {
        let regular = BankSmsImport.savedOutcome(
            amount: "JD 1.235", merchant: "Synthetic", isIncome: false, readByAI: false, id: 42
        )
        let lowBalance = BankSmsImport.savedOutcome(
            amount: "JD 1.235", merchant: "Synthetic", isIncome: false, readByAI: false, id: 42, crossedLowBalance: true
        )
        XCTAssertEqual(regular.notificationTransactionID, 42)
        XCTAssertNil(lowBalance.notificationTransactionID)
        XCTAssertNil(BankSmsImport.heldOutcome(bankName: "Test Bank", isNew: true).notificationTransactionID)
        let balance = BankSmsImport.Outcome(
            message: "Fixture balance alert", alert: nil, savedTransactionId: nil, status: .balance, crossedLowBalance: true
        )
        XCTAssertNil(balance.notificationTransactionID)
    }

    @MainActor
    func testBillActionsUseOnlyTheOriginalScopedRevisionAndKeepLegacyTaps() async throws {
        let suite = "BillActionFixture.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let profile = LocalLedgerProfile.personalID
        let due = 1_786_060_800_000 as Int64
        let timeZoneID = TimeZone.current.identifier
        func bill(revision: Int64, cadence: String? = "MONTHLY") -> SharedSubscriptionItem {
            SharedSubscriptionItem(
                id: 12, merchantName: "Fixture Bill", amountMinor: 1_235, category: nil,
                currency: "JOD", state: "ACTIVE", nextPaymentEpochMillis: KotlinLong(value: due),
                createdAtEpochMillis: due - 1_000, billingCadence: cadence, billingAnchorDay: nil,
                automaticallyMatch: false, lastPaidAtEpochMillis: nil, updatedAtEpochMillis: revision, direction: "EXPENSE"
            )
        }
        let original = try XCTUnwrap(BillReminderTarget(subscription: bill(revision: due), timeZoneID: timeZoneID))
        XCTAssertNil(BillReminderTarget(subscription: bill(revision: due, cadence: nil), timeZoneID: timeZoneID))
        XCTAssertFalse(original.matches(bill(revision: due + 1), timeZoneID: timeZoneID))
        XCTAssertFalse(original.matches(bill(revision: due), timeZoneID: "Fixture/Different"))
        let identifier = SubscriptionReminders.notificationPrefix(profileID: profile) + "12"
        let legacy = PlanningNotificationLink.metadata(for: .bills, profileID: profile, defaults: defaults)
        XCTAssertNil(PlanningNotificationLink(actionIdentifier: BillReminderAction.skip.rawValue, isLocal: true, userInfo: legacy))
        let defaultTap = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: legacy
        ))
        XCTAssertEqual(defaultTap.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil,
                                                     defaults: defaults)?.destination, .financialWidget(.bills))

        let metadata = try XCTUnwrap(BillReminderTargets.metadata(original, profileID: profile, defaults: defaults))
        XCTAssertEqual(metadata, BillReminderTargets.metadata(original, profileID: profile, defaults: defaults))
        XCTAssertFalse(metadata.values.contains(String(due)))
        XCTAssertFalse(metadata.values.contains(String(original.subscriptionID)))
        let updatedDefault = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: UNNotificationDefaultActionIdentifier, isLocal: true, userInfo: metadata
        ))
        XCTAssertEqual(updatedDefault.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil,
                                                         defaults: defaults)?.destination, .financialWidget(.bills))
        for action in [BillReminderAction.markPaid, .skip] {
            let link = try XCTUnwrap(PlanningNotificationLink(actionIdentifier: action.rawValue, isLocal: true, userInfo: metadata))
            let request = try XCTUnwrap(link.navigationRequest(
                identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: defaults
            ))
            guard case let .billReminderAction(token, receivedAction) = request.destination else {
                return XCTFail("Expected a bill reminder action")
            }
            XCTAssertEqual(receivedAction, action)
            XCTAssertEqual(BillReminderTargets.target(for: token, profileID: profile, defaults: defaults), original)
            XCTAssertNil(link.navigationRequest(identifier: identifier + "0", activeProfileID: profile, erasingProfileID: nil, defaults: defaults))
            XCTAssertNil(link.navigationRequest(identifier: identifier, activeProfileID: "other", erasingProfileID: nil, defaults: defaults))
            XCTAssertNil(link.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: profile, defaults: defaults))
        }
        let revised = try XCTUnwrap(BillReminderTarget(subscription: bill(revision: due + 1), timeZoneID: timeZoneID))
        XCTAssertNotEqual(metadata, BillReminderTargets.metadata(revised, profileID: profile, defaults: defaults))
        let replay = try XCTUnwrap(PlanningNotificationLink(
            actionIdentifier: BillReminderAction.skip.rawValue, isLocal: true, userInfo: metadata
        ))
        XCTAssertNil(replay.navigationRequest(identifier: identifier, activeProfileID: profile, erasingProfileID: nil, defaults: defaults))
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
