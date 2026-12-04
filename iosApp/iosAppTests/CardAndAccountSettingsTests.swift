import Shared
import XCTest
@testable import iosApp

final class CardAndAccountSettingsTests: XCTestCase {
    func testAccountSuffixUsesTheSameASCIIDigitsAsBankCapture() {
        XCTAssertEqual(AccountSuffixInput.canonical("٠١٢٣"), "0123")
        XCTAssertEqual(AccountSuffixInput.canonical("a٠۱2٣4"), "0123")
        XCTAssertEqual(AccountSuffixInput.canonical("①²¼"), "")
    }

    func testBundledBankLogosUseExactInstitutionAliasesAndLeaveUnknownBanksUnmapped() {
        XCTAssertEqual(BankLogoCatalog.assetName(for: "  STATE-bank of India  "), "ic_brand_sbi")
        XCTAssertEqual(BankLogoCatalog.assetName(for: "Nepal SBI Bank"), "ic_brand_nepal_sbi_bank")
        XCTAssertEqual(BankLogoCatalog.assetName(for: "Kotak Bank"), "ic_brand_kotak_mahindra_bank")
        XCTAssertEqual(BankLogoCatalog.assetName(for: "Banque Misr"), "ic_brand_banque_misr")
        XCTAssertNotNil(BankLogoCatalog.image(for: "HDFC Bank"))
        XCTAssertNil(BankLogoCatalog.assetName(for: "Fixture Bank"))
        XCTAssertNil(BankLogoCatalog.assetName(for: "Fixture SBI Loan"))
        XCTAssertNil(BankLogoCatalog.image(for: "Nabil Bank"))
    }

    func testHomeVisibilityAndMainAccountAreScopedToTheSelectedProfile() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let main = account("Test Main", "0001")
        let hidden = account("Test Hidden", "0002")
        let ordinary = account("Test Other", "0003")
        let original = [ordinary, main, hidden]
        var preferences = HomeAccountPreferences()
        preferences.toggleMain(main)
        preferences.toggleHidden(hidden)
        HomeAccountPreferences.write(preferences, profileId: "test-profile-a", defaults: defaults)

        let stored = HomeAccountPreferences.read(profileId: "test-profile-a", defaults: defaults)
        XCTAssertEqual(stored.visible(original).map(\.bankName), ["Test Main", "Test Other"])
        let otherProfile = HomeAccountPreferences.read(profileId: "test-profile-b", defaults: defaults)
        XCTAssertEqual(otherProfile.visible(original).map(\.bankName), original.map(\.bankName))
    }

    func testNativeCardSettingsRoundTripAndOlderVersionsStayUnset() throws {
        let archive = Data(#"""
        {
          "version": 15, "exportDate": "2026-06-16T00:00:00Z",
          "categories": [], "budgets": [], "accounts": [], "transactions": [],
          "extras": {
            "cards": [{
              "cardLast4": "0001", "bankName": "Test Bank", "cardType": "CREDIT",
              "isActive": true, "currency": "JOD", "createdAtEpochMillis": 1, "updatedAtEpochMillis": 2,
              "creditLimitMinor": 120000, "statementDay": 31, "dueDay": 7,
              "statementDateEpochMillis": 1780272000000, "statementAmountMinor": 25005
            }]
          }
        }
        """#.utf8)
        let parsed = try BackupReader.read(archive).get().snapshot().get()
        let card = try XCTUnwrap(parsed.extras?.cards?.first)
        XCTAssertEqual(card.creditLimitMinor?.int64Value, 120_000)
        XCTAssertEqual(card.statementAmountMinor?.int64Value, 25_005)
        XCTAssertEqual(card.dueDay?.int32Value, 7)
        XCTAssertEqual(card.statementDateEpochMillis?.int64Value, 1_780_272_000_000)
        XCTAssertFalse(CardBackup(card).row(version: 14).statementSettings.hasSettings)
        XCTAssertNil(card.reportedCredit)
    }

    func testVersionSeventeenRoundTripsDatedAvailableCreditIndependentlyOfManualSettings() throws {
        let archive = """
        {
          "version": 17, "exportDate": "2026-06-16T00:00:00Z",
          "categories": [], "budgets": [], "accounts": [], "transactions": [],
          "extras": {"cards": [{
            "cardLast4":"1111","bankName":"Test Bank","cardType":"CREDIT","isActive":true,"currency":"AED",
            "createdAtEpochMillis":1,"updatedAtEpochMillis":2,"creditLimitMinor":120000,"statementDay":31,"dueDay":7,
            "reportedAvailableCreditMinor":102405,"reportedAvailableCreditAtEpochMillis":1781481600000
          }]}
        }
        """
        let snapshot = try BackupReader.read(Data(archive.utf8)).get().snapshot().get()
        let card = try XCTUnwrap(snapshot.extras?.cards?.first)
        XCTAssertEqual(card.reportedCredit?.availableMinor, 102_405)
        XCTAssertEqual(card.reportedCredit?.currency, "AED")
        XCTAssertEqual(card.reportedCredit?.reportedAtEpochMillis, 1_781_481_600_000)
        XCTAssertEqual(card.creditLimitMinor?.int64Value, 120_000)
        XCTAssertEqual(card.dueDay?.int32Value, 7)
        XCTAssertNil(CardBackup(card).row(version: 16).reportedCredit)

        let encoded = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: Date()))
        XCTAssertEqual(try BackupReader.read(encoded).get().snapshot().get().extras?.cards?.first, card)
        let incompatible = archive.replacingOccurrences(of: "\"cardType\":\"CREDIT\"", with: "\"cardType\":\"DEBIT\"")
        XCTAssertThrowsError(try BackupReader.read(Data(incompatible.utf8)).get().snapshot().get())
        let undated = archive.replacingOccurrences(of: ",\"reportedAvailableCreditAtEpochMillis\":1781481600000", with: "")
        XCTAssertThrowsError(try BackupReader.read(Data(undated.utf8)).get().snapshot().get())
        let future = archive.replacingOccurrences(of: "1781481600000", with: String(Int64.max))
        let futureSnapshot = try BackupReader.read(Data(future.utf8)).get().snapshot().get()
        let preserved = try XCTUnwrap(futureSnapshot.extras?.cards?.first)
        XCTAssertNil(preserved.reportedCredit)
        XCTAssertEqual(preserved.statementSettings, card.statementSettings)
    }

    private func account(_ bankName: String, _ last4: String) -> SharedAccountItem {
        SharedAccountItem(
            bankName: bankName, accountLast4: last4, balanceMinor: 1_000, currency: "JOD",
            accountType: "SAVINGS", isCreditCard: false, lastUpdatedEpochMillis: 0, lowBalanceThresholdMinor: nil
        )
    }

    func testNativeArchiveKeepsCurrencySpecificAccountThreshold() throws {
        let file = """
        {"version":19,"exportDate":"2026-06-15T00:00:00Z","transactions":[],"categories":[],"budgets":[],"accounts":[
            {"bankName":"Sample Bank","accountLast4":"0001","balanceMinor":9450,"currency":"JOD",
             "isCreditCard":false,"lowBalanceThresholdMinor":1255}
        ]}
        """
        let snapshot = try BackupReader.read(Data(file.utf8)).get().snapshot().get()
        XCTAssertEqual(snapshot.accounts.first?.lowBalanceThresholdMinor?.int64Value, 1255)
        XCTAssertEqual(snapshot.accounts.first?.currency, "JOD")
        let encoded = try JSONEncoder().encode(BackupPayload(exporting: snapshot, exportDate: Date()))
        XCTAssertEqual(try BackupReader.read(encoded).get().snapshot().get().accounts, snapshot.accounts)
        let old = file.replacingOccurrences(of: "\"version\":19", with: "\"version\":18")
        XCTAssertNil(try BackupReader.read(Data(old.utf8)).get().snapshot().get().accounts.first?.lowBalanceThresholdMinor)
    }

    func testNativeArchiveKeepsHistoricalStatementPaymentLinksAndOldVersionsIgnoreThem() throws {
        let source = Data(statementPaymentArchive.utf8)
        let restored = try BackupReader.read(source).get().snapshot().get()
        let payment = try XCTUnwrap(restored.extras?.cardStatementPayments?.first)
        XCTAssertEqual(payment.cardBankName, "Test Card Bank")
        XCTAssertEqual(payment.cardLast4, "9001")
        XCTAssertEqual(payment.currency, "JOD")
        XCTAssertEqual(payment.amountMinor, 10_005)
        XCTAssertEqual(payment.statementDateEpochMillis, 1_780_272_000_000)
        XCTAssertEqual(payment.sourceTransactionIndex, 0)
        XCTAssertEqual(payment.counterpartTransactionIndex?.int32Value, 1)
        XCTAssertEqual(restored.transactions.map(\.transactionHash), ["test-card-debit", "test-card-receipt"])
        let encoded = try JSONEncoder().encode(BackupPayload(exporting: restored, exportDate: Date()))
        let roundTrip = try BackupReader.read(encoded).get().snapshot().get()
        XCTAssertEqual(roundTrip.extras?.cardStatementPayments, restored.extras?.cardStatementPayments)
        XCTAssertEqual(roundTrip.extras?.cards, restored.extras?.cards)
        XCTAssertEqual(roundTrip.transactions, restored.transactions)

        let legacy = statementPaymentArchive.replacingOccurrences(of: "\"version\":20", with: "\"version\":19")
        let old = try BackupReader.read(Data(legacy.utf8)).get().snapshot().get()
        XCTAssertNil(old.extras?.cardStatementPayments)
        XCTAssertEqual(old.transactions, restored.transactions)
    }

    func testStatementPaymentPreviewRejectsInvalidLinksRatherThanLeavingASubstitute() throws {
        let replacements = [
            ("\"counterpartTransactionIndex\":1", "\"counterpartTransactionIndex\":0"),
            ("\"sourceTransactionIndex\":0", "\"sourceTransactionIndex\":5"),
            ("\"statementDateEpochMillis\":1780272000000", "\"statementDateEpochMillis\":1780272000001"),
            ("\"amountMinor\":10005,\"sourceTransactionIndex\"", "\"amountMinor\":9,\"sourceTransactionIndex\"")
        ]
        for (valid, invalid) in replacements {
            let broken = statementPaymentArchive.replacingOccurrences(of: valid, with: invalid)
            XCTAssertThrowsError(try BackupReader.read(Data(broken.utf8)).get().snapshot().get())
        }
    }

    private let statementPaymentArchive = """
    {
      "version":20,"exportDate":"2026-07-31T00:00:00Z",
      "categories":[],"budgets":[],"accounts":[],
      "transactions":[
        {"merchantName":"Test Card Payment","category":"Others","amountMinor":10005,"currency":"JOD",
         "transactionType":"EXPENSE","occurredAtEpochMillis":1780488000000,"bankName":"Test Deposit Bank",
         "accountLast4":"8001","transactionHash":"test-card-debit"},
        {"merchantName":"Test Card Receipt","category":"Others","amountMinor":10005,"currency":"JOD",
         "transactionType":"INCOME","occurredAtEpochMillis":1780488300000,"bankName":"Test Card Bank",
         "accountLast4":"9001","transactionHash":"test-card-receipt"}
      ],
      "extras":{
        "cards":[{
          "cardLast4":"9001","cardType":"CREDIT","bankName":"Test Card Bank","isActive":true,"currency":"JOD",
          "statementDateEpochMillis":1782864000000,"statementAmountMinor":20005,"createdAtEpochMillis":1,"updatedAtEpochMillis":2
        }],
        "cardStatementPayments":[{
          "cardBankName":"Test Card Bank","cardLast4":"9001","currency":"JOD","statementDateEpochMillis":1780272000000,
          "amountMinor":10005,"sourceTransactionIndex":0,"counterpartTransactionIndex":1
        }]
      }
    }
    """
}

extension CardAndAccountSettingsTests {
    func testBalanceHistoryUsesOnlySameCurrencyAndTheLatestCheckpointAtEachTime() {
        let history = [
            SharedBalanceCheckpoint(id: 4, balanceMinor: 91_050, currency: "jod", timestampEpochMillis: 2_000),
            SharedBalanceCheckpoint(id: 3, balanceMinor: 77_000, currency: "JOD", timestampEpochMillis: 2_000),
            SharedBalanceCheckpoint(id: 8, balanceMinor: 500, currency: "USD", timestampEpochMillis: 3_000),
            SharedBalanceCheckpoint(id: 1, balanceMinor: -2_005, currency: "JOD", timestampEpochMillis: 1_000),
        ]
        let points = AccountBalanceHistory.points(history, currency: "JOD")
        XCTAssertEqual(points.map(\.id), [1, 4])
        XCTAssertEqual(points.map(\.balanceMinor), [-2_005, 91_050])
        XCTAssertEqual(AccountBalanceHistory.nearest(to: Date(epochMillis: 1_100), in: points)?.id, 1)
        XCTAssertEqual(AccountBalanceHistory.nearest(to: Date(epochMillis: 1_900), in: points)?.id, 4)
        XCTAssertEqual(AccountBalanceHistory.nearest(to: Date(epochMillis: 9_000), in: points)?.id, 4)
        XCTAssertNil(AccountBalanceHistory.nearest(to: Date(), in: []))
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let dates = [1, 2, 86_401, 172_801].map { Date(timeIntervalSince1970: Double($0)) }
        let sameDay = dates.enumerated().map { offset, date in
            AccountBalanceHistory.Point(id: Int64(offset), date: date, balanceMinor: 1)
        }
        XCTAssertEqual(AccountBalanceHistory.axisDates(for: sameDay, calendar: calendar), [dates[0], dates[2], dates[3]])
    }

    func testBalanceSelectionUsesTheAccountCurrencyAndCivilDayAcrossDaylightSaving() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "America/New_York"))
        let formatter = ISO8601DateFormatter()

        func row(
            _ id: Int64, _ time: String, bank: String = "Test Bank", suffix: String? = "0123", currency: String = "JOD"
        ) throws -> SharedRecentTransactionItem {
            let timestamp = try XCTUnwrap(formatter.date(from: time)).epochMillis
            return SharedRecentTransactionItem(
                transactionId: id, merchantName: "Test Merchant", category: "Food", amountMinor: 1_005,
                currency: currency, transactionType: "EXPENSE", occurredAtEpochMillis: timestamp,
                note: nil, bankName: bank, accountLast4: suffix, isRefund: false, excludedFromAnalytics: false,
                splits: [], transferPairId: nil, isTransferIn: false, reimbursementStatus: nil,
                billShareMinor: 0, billRepaymentMinor: 0
            )
        }

        let rows = try [
            row(1, "2026-03-08T04:59:59Z"),
            row(2, "2026-03-08T05:00:00Z"),
            row(3, "2026-03-09T03:59:59Z", currency: "jod"),
            row(4, "2026-03-09T04:00:00Z"),
            row(5, "2026-03-08T16:00:00Z", bank: "Other Test Bank"),
            row(6, "2026-03-08T16:00:00Z", suffix: "0456"),
            row(7, "2026-03-08T16:00:00Z", currency: "USD"),
            row(8, "2026-03-08T16:00:00Z", suffix: nil),
            row(9, "2026-03-09T03:59:59Z"),
        ]
        let date = try XCTUnwrap(formatter.date(from: "2026-03-08T15:00:00Z"))
        let selected = AccountBalanceHistory.transactions(
            rows, bankName: "Test Bank", last4: "0123", currency: "JOD", on: date, calendar: calendar
        )
        XCTAssertEqual(selected.map(\.transactionId), [9, 3, 2])
        let unnumbered = AccountBalanceHistory.transactions(
            rows, bankName: "Test Bank", last4: "", currency: "JOD", on: date, calendar: calendar
        )
        XCTAssertEqual(unnumbered.map(\.transactionId), [8])
    }
}
