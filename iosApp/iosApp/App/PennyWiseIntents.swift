import AppIntents
import Foundation
import Shared
import SwiftUI
import UserNotifications

// The two capture and manual logging entry points run in the background
// (openAppWhenRun = false) and answer with one line built only from what was
// just saved — never balances, totals or other stored data — so app lock does
// not need to gate them. A bank SMS arrives while the phone is locked, and the
// automation must still save it.
//
// While amounts are hidden, what is shown or spoken (the dialog and the
// notification) leaves the figure out. The returned value keeps it: a Shortcut
// may pass it on, like a CSV export.

struct AddBankSmsIntent: AppIntent {
    static var title: LocalizedStringResource = "Add bank SMS to PennyWise"
    static var description = IntentDescription("Reads a bank SMS and saves the transaction in it.")
    static var openAppWhenRun = false

    @Parameter(title: "Message", inputOptions: String.IntentInputOptions(multiline: true))
    var message: String

    @Parameter(title: "Sender", description: "The bank's sender ID, e.g. AX-HDFCBK-S. Optional.")
    var sender: String?

    static var parameterSummary: some ParameterSummary {
        Summary("Add \(\.$message) to PennyWise") {
            \.$sender
        }
    }

    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        let facade = LocalProfilePreferences.shortcutFacade
        let outcome = await BankSmsImport.run(sender: sender, body: message, facade: facade)
        let shouldNotify = await MainActor.run {
            guard facade.isCurrentProfileScope, !LocalProfilePreferences.isErasePending(facade.profileId) else { return false }
            BankSmsAutomationStatus.recordAttempt(outcome.automationStatus, profileID: facade.profileId)
            return true
        }
        if shouldNotify {
            await BankSmsImport.notify(outcome, facade: facade)
            if outcome.automationStatus == .saved { await BudgetAlerts.notifyAfterBankMessage(facade) }
        }
        return .result(value: outcome.message, dialog: IntentDialog(stringLiteral: outcome.dialog))
    }
}

enum BankSmsAutomationStatus: String {
    case saved, duplicate, balance, balanceUnchanged, queued, review, ignored, blocked, retry

    /// Only a time and an outcome leave the import pipeline for diagnostics.
    struct Record: Equatable {
        let date: Date
        let status: BankSmsAutomationStatus
    }

    static let didChange = Notification.Name("pennywise.bankSmsAutomationStatusDidChange")
    private static let attemptKey = "bankSmsAutomationStatus"
    private static let successKey = "bankSmsAutomationLastSuccess"

    var isSuccessful: Bool { self == .saved || self == .balance }

    var title: LocalizedStringKey {
        switch self {
        case .saved: return "Transaction saved"
        case .duplicate: return "Already saved"
        case .balance: return "Balance updated"
        case .balanceUnchanged: return "Current balance unchanged"
        case .queued: return "Waiting for on-device AI"
        case .review: return "Waiting for review"
        case .ignored: return "No transaction found"
        case .blocked: return "Skipped by a smart rule"
        case .retry: return "Couldn't save. Retry the shortcut."
        }
    }

    @MainActor static func recordAttempt(
        _ status: Self, profileID: String, at date: Date = .now, defaults: UserDefaults = .standard
    ) {
        guard valid(date) else { return }
        // Preserve a legacy success before the next attempt replaces that older single record.
        updateSuccess(status, profileID: profileID, at: date, defaults: defaults)
        if latestAttempt(profileID: profileID, defaults: defaults).map({ $0.date <= date }) ?? true {
            save(Record(date: date, status: status), key: attemptKey, profileID: profileID, defaults: defaults)
        }
        NotificationCenter.default.post(name: didChange, object: nil)
    }

    /// A queued bank message can succeed after its originating shortcut has returned.
    @MainActor static func recordDeferredSuccess(
        _ status: Self, profileID: String, at date: Date = .now, defaults: UserDefaults = .standard
    ) {
        guard status.isSuccessful, valid(date) else { return }
        updateSuccess(status, profileID: profileID, at: date, defaults: defaults)
        NotificationCenter.default.post(name: didChange, object: nil)
    }

    @MainActor static func latestAttempt(profileID: String, defaults: UserDefaults = .standard) -> Record? {
        load(attemptKey, profileID: profileID, defaults: defaults)
    }

    @MainActor static func latestSuccess(profileID: String, defaults: UserDefaults = .standard) -> Record? {
        let recorded = load(successKey, profileID: profileID, defaults: defaults)
        let previous = latestAttempt(profileID: profileID, defaults: defaults)
        return [recorded, previous].compactMap { $0 }.filter { $0.status.isSuccessful }.max { $0.date < $1.date }
    }

    @MainActor static func erase(profileID: String, defaults: UserDefaults = .standard) {
        for key in [attemptKey, successKey] {
            defaults.removeObject(forKey: LocalProfilePreferences.key(key, profileId: profileID))
        }
        NotificationCenter.default.post(name: didChange, object: nil)
    }

    @MainActor private static func updateSuccess(_ status: Self, profileID: String, at date: Date, defaults: UserDefaults) {
        var latest = latestSuccess(profileID: profileID, defaults: defaults)
        if status.isSuccessful, latest.map({ $0.date <= date }) ?? true {
            latest = Record(date: date, status: status)
        }
        if let latest, latest != load(successKey, profileID: profileID, defaults: defaults) {
            save(latest, key: successKey, profileID: profileID, defaults: defaults)
        }
    }

    private static func load(_ key: String, profileID: String, defaults: UserDefaults) -> Record? {
        let key = LocalProfilePreferences.key(key, profileId: profileID)
        guard let record = defaults.dictionary(forKey: key),
              let date = record["date"] as? Date, valid(date),
              let value = record["status"] as? String,
              let status = Self(rawValue: value) else { return nil }
        return Record(date: date, status: status)
    }

    private static func save(_ record: Record, key: String, profileID: String, defaults: UserDefaults) {
        let key = LocalProfilePreferences.key(key, profileId: profileID)
        defaults.set(["date": record.date, "status": record.status.rawValue], forKey: key)
    }

    private static func valid(_ date: Date) -> Bool {
        date.timeIntervalSince1970.isFinite && date.timeIntervalSince1970 >= 0
    }
}

@MainActor
final class BankSmsCheckupRequests: ObservableObject {
    struct Request: Equatable {
        let id: UUID
        let profileID: String
    }

    static let shared = BankSmsCheckupRequests()
    @Published private(set) var pending: Request?

    func request(profileID: String) {
        pending = Request(id: UUID(), profileID: profileID)
    }

    func consume(_ request: Request) {
        if pending == request { pending = nil }
    }
}

struct OpenBankSmsCheckupIntent: AppIntent {
    static let title: LocalizedStringResource = "Bank SMS tracking checkup"
    static let description = IntentDescription("Opens bank SMS tracking status and setup in PennyWise.")
    static let openAppWhenRun = true
    #if compiler(>=6.2)
    @available(iOS 26.0, *)
    static var supportedModes: IntentModes { .foreground(.immediate) }
    #endif

    @MainActor
    func perform() async throws -> some IntentResult {
        BankSmsCheckupRequests.shared.request(profileID: LocalProfilePreferences.catalog().active.id)
        return .result()
    }
}

struct LogExpenseIntent: AppIntent {
    static var title: LocalizedStringResource = "Log expense in PennyWise"
    static var description = IntentDescription("Adds an expense in your default currency.")
    static var openAppWhenRun = false
    // Writing an expense from a locked phone (Siri) needs the owner. iOS 16 has no such policy.
    @available(iOS 17.0, *)
    static var authenticationPolicy: IntentAuthenticationPolicy { .requiresAuthentication }

    @Parameter(title: "Amount")
    var amount: Double

    @Parameter(title: "Merchant")
    var merchant: String

    // Free text matched to an existing category. No options list: a provider would read the
    // user's categories before any unlock, and an options provider can't require one.
    @Parameter(title: "Category")
    var category: String?

    static var parameterSummary: some ParameterSummary {
        Summary("Log \(\.$amount) at \(\.$merchant)") {
            \.$category
        }
    }

    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        let logged = Self.log(amount: amount, merchant: merchant, category: category, facade: LocalProfilePreferences.shortcutFacade)
        return .result(value: logged.message, dialog: IntentDialog(stringLiteral: logged.dialog))
    }

    /// Goes through the same manual-add path as the add-transaction screen. [message] keeps the
    /// amount; [dialog] leaves it out while amounts are hidden (Siri reads it aloud).
    static func log(
        amount: Double, merchant: String, category: String?, facade: PennyWiseSharedFacade = LocalProfilePreferences.shortcutFacade
    ) -> (message: String, dialog: String) {
        guard facade.isCurrentProfileScope, !LocalProfilePreferences.isErasePending(facade.profileId) else {
            let line = String(localized: "This profile is being erased. Try again once it’s ready.")
            return (line, line)
        }
        let name = merchant.trimmingCharacters(in: .whitespacesAndNewlines)
        let currency = UserDefaults.standard.string(forKey: "displayCurrency") ?? "INR"
        // A Shortcut can pass a calculated value: reject NaN/inf/huge before Int64() traps on it.
        guard let amountMinor = AmountFormatter.minorUnits(amount, currency: currency), amountMinor >= 1, !name.isEmpty else {
            let line = String(localized: "Give an amount above zero and a merchant")
            return (line, line)
        }
        _ = facade.initializeAndLoadHome() // seeds categories if the app has never been opened

        // A spoken category is matched to an existing one; otherwise the merchant picks it, as for SMS.
        let spoken = category?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let known = facade.getAllCategories().first { $0.name.lowercased() == spoken }?.name
        let resolved = known ?? SharedCategoryMapping.shared.determineCategory(merchantName: name, transactionType: "EXPENSE")

        let snapshot = facade.addExpenseAndLoadHome(
            merchantName: name, category: resolved, amountMinor: amountMinor, note: nil, currency: currency
        )
        if let error = snapshot.lastError { return (error, error) }
        return loggedWording(amount: AmountFormatter.format(minorUnits: amountMinor, currency: currency), merchant: name, hidden: AmountPrivacy.isHidden)
    }

    static func loggedWording(amount: String, merchant: String, hidden: Bool) -> (message: String, dialog: String) {
        let message = String(localized: "Logged \(amount) at \(merchant)")
        guard hidden else { return (message, message) }
        // A merchant can carry a figure of its own ("Lunch $12.50"): masked too while hidden.
        let hiddenMerchant = AmountPrivacy.maskAmounts(in: merchant, hidden: true)
        return (message, String(localized: "Logged an expense at \(hiddenMerchant)"))
    }
}

struct PennyWiseShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: AddBankSmsIntent(),
            phrases: ["Add bank SMS to \(.applicationName)", "Save a bank message in \(.applicationName)"]
        )
        AppShortcut(
            intent: LogExpenseIntent(),
            phrases: ["Log an expense in \(.applicationName)", "Add an expense to \(.applicationName)"]
        )
        AppShortcut(
            intent: OpenBankSmsCheckupIntent(),
            phrases: ["Check bank SMS tracking in \(.applicationName)"],
            shortTitle: "Bank SMS tracking",
            systemImageName: "checkmark.circle"
        )
    }
}

enum BankMessagePreferences {
    static let storageKey = "excludedBankMessageAccounts"

    struct Account: Hashable, Codable, Sendable {
        let bank: String
        let last4: String
    }

    static func entries(in data: Data) -> Set<Account> {
        (try? JSONDecoder().decode(Set<Account>.self, from: data)) ?? []
    }

    static func ignoredAccounts(profileID: String) -> [IgnoredSmsAccount] {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        return entries(in: UserDefaults.standard.data(forKey: key) ?? Data()).map {
            IgnoredSmsAccount(bankName: $0.bank, accountLast4: $0.last4)
        }
    }

    static func ignores(bank: String, last4: String, profileID: String = LocalLedgerProfile.personalID, defaults: UserDefaults = .standard) -> Bool {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        return entries(in: defaults.data(forKey: key) ?? Data()).contains {
            $0.bank.caseInsensitiveCompare(bank) == .orderedSame && $0.last4 == last4
        }
    }

    static func preserveIgnoreAfterRename(
        from: String, to: String, last4: String, profileID: String = LocalLedgerProfile.personalID, defaults: UserDefaults = .standard
    ) {
        guard from != to, ignores(bank: from, last4: last4, profileID: profileID, defaults: defaults) else { return }
        let key = LocalProfilePreferences.key(storageKey, profileId: profileID)
        var ignored = entries(in: defaults.data(forKey: key) ?? Data())
        ignored.insert(Account(bank: to, last4: last4))
        if let data = try? JSONEncoder().encode(ignored) { defaults.set(data, forKey: key) }
    }
}

/// Runs the shared ImportBankSmsUseCase and words the result. Used by the intent
/// and by the setup screen's sample test.
enum BankSmsImport {
    struct Outcome {
        /// The Shortcut's result value: always the real figure.
        let message: String
        let savedTransactionId: Int64?
        private let visibleAlert: String?
        private let hiddenAlert: String?
        private let hiddenDialog: String?
        /// The message couldn't be held for review: a retry queue keeps it rather than dropping it.
        var keepForRetry = false
        let automationStatus: BankSmsAutomationStatus
        let crossedLowBalance: Bool

        var hasAlert: Bool { crossedLowBalance || visibleAlert != nil }
        var notificationTransactionID: Int64? {
            guard automationStatus == .saved, !crossedLowBalance, visibleAlert != nil,
                  let savedTransactionId, savedTransactionId > 0 else { return nil }
            return savedTransactionId
        }

        var alert: String? {
            if crossedLowBalance { return String(localized: "An account reached its low balance threshold. Open PennyWise to review it.") }
            return AmountPrivacy.isHidden ? hiddenAlert ?? visibleAlert : visibleAlert
        }
        var dialog: String { AmountPrivacy.isHidden ? hiddenDialog ?? message : message }

        init(
            message: String, alert: String?, savedTransactionId: Int64?, hiddenAlert: String? = nil,
            hiddenDialog: String? = nil, status: BankSmsAutomationStatus = .ignored, crossedLowBalance: Bool = false
        ) {
            self.message = message
            self.visibleAlert = alert
            self.savedTransactionId = savedTransactionId
            self.hiddenAlert = hiddenAlert
            self.hiddenDialog = hiddenDialog
            self.automationStatus = savedTransactionId == nil ? status : .saved
            self.crossedLowBalance = crossedLowBalance
        }
    }

    /// A known bank's text no parser read, now waiting in Settings. Only a newly held one alerts.
    static func heldOutcome(bankName: String, isNew: Bool) -> Outcome {
        let line = String(localized: "Couldn't read this \(bankName) message. Add it from Settings › Unrecognized bank messages in PennyWise.")
        return Outcome(message: line, alert: isNew ? line : nil, savedTransactionId: nil, status: .review)
    }

    /// The wording for a newly saved transaction. [amount] is the formatted real figure.
    static func savedOutcome(
        amount: String, merchant: String, isIncome: Bool, readByAI: Bool, id: Int64, crossedLowBalance: Bool = false
    ) -> Outcome {
        // A merchant can carry a figure of its own ("Taxi $25"): masked too while hidden.
        let hiddenMerchant = AmountPrivacy.maskAmounts(in: merchant, hidden: true)
        if readByAI {
            let line = isIncome
                ? String(localized: "Read by AI: \(amount) from \(merchant) – check it")
                : String(localized: "Read by AI: \(amount) at \(merchant) – check it")
            let neutral = isIncome
                ? String(localized: "Read by AI: income from \(hiddenMerchant) – check it")
                : String(localized: "Read by AI: an expense at \(hiddenMerchant) – check it")
            return Outcome(message: line, alert: line, savedTransactionId: id, hiddenAlert: neutral, hiddenDialog: neutral,
                           crossedLowBalance: crossedLowBalance)
        }
        if isIncome {
            return Outcome(
                message: String(localized: "Saved \(amount) from \(merchant)"),
                alert: String(localized: "Received \(amount) from \(merchant)"),
                savedTransactionId: id,
                hiddenAlert: String(localized: "New income from \(hiddenMerchant)"),
                hiddenDialog: String(localized: "Saved income from \(hiddenMerchant)"), crossedLowBalance: crossedLowBalance
            )
        }
        return Outcome(
            message: String(localized: "Saved \(amount) at \(merchant)"),
            alert: String(localized: "Spent \(amount) at \(merchant)"),
            savedTransactionId: id,
            hiddenAlert: String(localized: "New expense at \(hiddenMerchant)"),
            hiddenDialog: String(localized: "Saved an expense at \(hiddenMerchant)"), crossedLowBalance: crossedLowBalance
        )
    }

    /// A message no parser reads goes to the on-device model (iOS 26+, Apple Intelligence on).
    /// If the model can't run right now, the message waits for the next app open
    /// ([allowQueue]) — the background budget is rate-limited. A known bank's text that still
    /// reads like a transaction after all that is held for the user to add ([holdUnread]; off
    /// for the setup screen's sample).
    static func run(
        sender: String?, body: String, receivedAt: Int64? = nil, allowQueue: Bool = true, holdUnread: Bool = true,
        facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared, confirmTaught: Bool = false
    ) async -> Outcome {
        let profileID = facade.profileId
        guard facade.isCurrentProfileScope, !LocalProfilePreferences.isErasePending(profileID) else {
            var outcome = Outcome(message: String(localized: "This profile is being erased. Try again once it’s ready."), alert: nil, savedTransactionId: nil, status: .retry)
            outcome.keepForRetry = true
            return outcome
        }
        let at = receivedAt ?? Int64(Date().timeIntervalSince1970 * 1000)
        var result: BankSmsImportResult
        do {
            let ignored = BankMessagePreferences.ignoredAccounts(profileID: profileID)
            if confirmTaught {
                result = try await facade.confirmTaughtBankSms(
                    catalog: TaughtBankSmsPreferences.raw(profileId: profileID), sender: sender, body: body,
                    receivedAtEpochMillis: at, ignoredAccounts: ignored
                )
            } else {
                result = try await facade.importBankSmsWithAccountPreferences(
                    sender: sender, body: body, receivedAtEpochMillis: at, ignoredAccounts: ignored
                )
            }
        } catch {
            var outcome = Outcome(message: String(localized: "Couldn't save this message. Try again."), alert: nil, savedTransactionId: nil, status: .retry)
            outcome.keepForRetry = true // a retry queue's entry is the only copy
            return outcome
        }

        let knownBank = (result as? BankSmsImportResult.Unparsed)?.bankName
        if confirmTaught, result is BankSmsImportResult.NotATransaction {
            return Outcome(message: String(localized: "This template no longer matches. Preview the message again."), alert: nil, savedTransactionId: nil)
        }
        if holdUnread, result is BankSmsImportResult.NotATransaction || knownBank != nil,
           let taught = TaughtBankSms.shared.preview(
                catalog: TaughtBankSmsPreferences.raw(profileId: profileID), sender: sender, body: body, receivedAt: at
           ) {
            let isNew: Bool
            do {
                isNew = try facade.holdUnrecognizedSms(sender: sender, body: body, receivedAtEpochMillis: at)
            } catch {
                var outcome = Outcome(message: String(localized: "Couldn't save this message. Try again."), alert: nil, savedTransactionId: nil, status: .retry)
                outcome.keepForRetry = true
                return outcome
            }
            return heldOutcome(bankName: taught.bankName, isNew: isNew)
        }
        if result is BankSmsImportResult.NotATransaction || knownBank != nil, OnDeviceAI.isAvailable {
            var modelRead = false
            do {
                let reading = try await AiSmsReader.read(body)
                modelRead = true
                let aiResult = try await facade.importAiReadSmsWithAccountPreferences(
                    body: body, receivedAtEpochMillis: at, reading: reading, knownBank: knownBank,
                    ignoredAccounts: BankMessagePreferences.ignoredAccounts(profileID: profileID)
                )
                if aiResult is BankSmsImportResult.Saved || aiResult is BankSmsImportResult.Duplicate ||
                    aiResult is BankSmsImportResult.IgnoredAccount || aiResult is BankSmsImportResult.BlockedByRule { result = aiResult }
            } catch {
                if allowQueue {
                    if PendingAiSms.enqueue(sender: sender, body: body, receivedAtEpochMillis: at, facade: facade) {
                        return Outcome(message: String(localized: "PennyWise AI will read this message when you next open the app"), alert: nil, savedTransactionId: nil, status: .queued)
                    }
                    // The queue is full or can't be written: a text held for review below isn't lost.
                    let held = holdUnread && (result as? BankSmsImportResult.Unparsed)?.reviewable == true
                    if !held {
                        return Outcome(message: String(localized: "Couldn't read this message right now. Run the shortcut again later."), alert: nil, savedTransactionId: nil, status: .retry)
                    }
                } else if modelRead {
                    // The model read it but saving failed: a retry queue keeps its only copy.
                    var outcome = Outcome(message: String(localized: "Couldn't save this message. Try again."), alert: nil, savedTransactionId: nil, status: .retry)
                    outcome.keepForRetry = true
                    return outcome
                }
            }
        }

        switch result {
        case let saved as BankSmsImportResult.Saved:
            let txn = saved.transaction
            return savedOutcome(
                amount: AmountFormatter.format(minorUnits: txn.amountMinor, currency: txn.currency),
                merchant: txn.merchantName,
                isIncome: txn.transactionType.name == "INCOME",
                readByAI: txn.note == AiSmsValidator.shared.AI_NOTE,
                id: txn.id,
                crossedLowBalance: saved.crossedLowBalance
            )
        case is BankSmsImportResult.Duplicate:
            return Outcome(message: String(localized: "Already saved"), alert: nil, savedTransactionId: nil, status: .duplicate)
        case is BankSmsImportResult.IgnoredAccount:
            return Outcome(message: String(localized: "Bank message skipped for an ignored account"), alert: nil, savedTransactionId: nil)
        case is BankSmsImportResult.BlockedByRule:
            return Outcome(message: String(localized: "Bank message skipped by a smart rule"), alert: nil, savedTransactionId: nil, status: .blocked)
        case is BankSmsImportResult.BalanceOnly, is BankSmsImportResult.LowBalanceOnly:
            return Outcome(message: String(localized: "Balance updated, no transaction in this message"), alert: nil, savedTransactionId: nil,
                           status: .balance, crossedLowBalance: result is BankSmsImportResult.LowBalanceOnly)
        case is BankSmsImportResult.BalanceUnchanged:
            return Outcome(message: String(localized: "Current balance unchanged"), alert: nil, savedTransactionId: nil, status: .balanceUnchanged)
        case let unparsed as BankSmsImportResult.Unparsed where unparsed.reviewable && holdUnread:
            do {
                let isNew = try facade.holdUnrecognizedSms(sender: sender, body: body, receivedAtEpochMillis: at)
                return heldOutcome(bankName: unparsed.bankName, isNew: isNew)
            } catch {
                var outcome = Outcome(message: String(localized: "Couldn't save this message. Try again."), alert: nil, savedTransactionId: nil, status: .retry)
                outcome.keepForRetry = true
                return outcome
            }
        case let unparsed as BankSmsImportResult.Unparsed:
            return Outcome(message: String(localized: "No transaction found in this \(unparsed.bankName) message"), alert: nil, savedTransactionId: nil)
        default:
            return Outcome(message: String(localized: "Not a bank transaction"), alert: nil, savedTransactionId: nil)
        }
    }

    /// Mirrors Android's new-transaction alert. Never asks for permission from the background.
    static func notify(_ outcome: Outcome, facade: PennyWiseSharedFacade) async {
        guard outcome.hasAlert, canNotify(facade) else { return }
        let center = UNUserNotificationCenter.current()
        let status = await center.notificationSettings().authorizationStatus
        guard [.authorized, .provisional, .ephemeral].contains(status), canNotify(facade) else { return }
        let token = UUID()
        let profileID = facade.profileId
        let metadata: [String: String]?
        if let transactionID = outcome.notificationTransactionID {
            metadata = await MainActor.run {
                guard canNotify(facade) else { return nil }
                return SavedTransactionNotificationTargets.register(token: token, transactionID: transactionID, profileID: profileID)
            }
        } else {
            metadata = nil
        }

        guard canNotify(facade), let text = outcome.alert else {
            if metadata != nil { await SavedTransactionNotificationTargets.remove(token: token, profileID: profileID) }
            return
        }
        let content = UNMutableNotificationContent()
        content.body = text
        if let metadata { content.userInfo = metadata }
        let id = notificationPrefix(profileID) + token.uuidString
        let added = (try? await center.add(UNNotificationRequest(identifier: id, content: content, trigger: nil))) != nil
        let stillAllowed = canNotify(facade)
        if !stillAllowed {
            center.removePendingNotificationRequests(withIdentifiers: [id])
            center.removeDeliveredNotifications(withIdentifiers: [id])
        }
        if metadata != nil, !added || !stillAllowed {
            await SavedTransactionNotificationTargets.remove(token: token, profileID: profileID)
        }
    }

    static func eraseProfileNotifications(_ profileID: String) async {
        let center = UNUserNotificationCenter.current()
        let prefix = notificationPrefix(profileID)
        let pending = await center.pendingNotificationRequests().map(\.identifier).filter { $0.hasPrefix(prefix) }
        let delivered = await center.deliveredNotifications().map(\.request.identifier).filter { $0.hasPrefix(prefix) }
        center.removePendingNotificationRequests(withIdentifiers: pending)
        center.removeDeliveredNotifications(withIdentifiers: delivered)
    }

    private static func canNotify(_ facade: PennyWiseSharedFacade) -> Bool {
        !Task.isCancelled && facade.isCurrentProfileScope && !LocalProfilePreferences.isErasePending(facade.profileId)
    }

    static func notificationPrefix(_ profileID: String) -> String {
        "pennywise.sms.\(profileID)."
    }
}
