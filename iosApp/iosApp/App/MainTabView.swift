import Shared
import SwiftUI

enum AppTab: String, CaseIterable {
    case home = "Home"
    case transactions = "Transactions"
    case analytics = "Analytics"
    case chat = "Chat"
    case settings = "Settings"

    var title: LocalizedStringKey { LocalizedStringKey(rawValue) }

    var icon: String {
        switch self {
        case .home: "house.fill"
        case .transactions: "list.bullet"
        case .analytics: "chart.bar.fill"
        case .chat: "sparkles"
        case .settings: "gearshape.fill"
        }
    }
}

struct AppNavigationRequest: Equatable {
    let id = UUID()
    let destination: AppDestination
    let profileID: String
    var notificationScope: UUID?

    func canOpen(profileID: String, isLocked: Bool, isForeground: Bool, currentNotificationScope: UUID? = nil) -> Bool {
        self.profileID == profileID && !isLocked && isForeground &&
            (notificationScope == nil || notificationScope == currentNotificationScope)
    }
}

enum AppDestination: Hashable {
    case financialWidget(WidgetSnapshot.Kind)
    case bankSmsCheckup
    case savedTransactionNotification(UUID)
    case billReminderAction(token: UUID, action: BillReminderAction)
    case ledgerSummary(LedgerSummaryCadence, token: UUID)

    var tab: AppTab {
        switch self {
        case .financialWidget(.recent), .savedTransactionNotification: .transactions
        case .financialWidget(.spending): .analytics
        default: .settings
        }
    }
}

struct MainTabView: View {
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Binding var showQuickAdd: Bool
    @Binding var navigationRequest: AppNavigationRequest?
    let profile: LocalLedgerProfile
    let facade: PennyWiseSharedFacade

    @State private var selectedTab: AppTab = .home
    @State private var tabRootIDs: [AppTab: UUID] = [:]
    @State private var settingsPath: [AppDestination] = []
    @State private var transactionsPath: [Int64] = []
    @ObservedObject private var themeManager = ThemeManager.shared
    @ObservedObject private var appLockManager = AppLockManager.shared
    @AppStorage("hasCompletedOnboarding") private var hasCompletedOnboarding = false
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.scenePhase) private var scenePhase
    // Re-read on every return to the app: the user may have just turned Apple Intelligence on.
    @State private var aiStatus = OnDeviceAI.status

    /// The Chat tab exists only while the on-device model can run.
    private var showsChat: Bool {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-PennyAIDemo") { return true }
        #endif
        return aiStatus == .available
    }

    private var isAmoled: Bool {
        themeManager.isAmoledActive(for: colorScheme)
    }

    private var isActiveLedger: Bool {
        facade.isCurrentProfileScope && facade.profileId == PennyWiseSharedFacade.companion.shared.profileId
    }

    private var pendingDestination: AppNavigationRequest? {
        guard hasCompletedOnboarding, isActiveLedger,
              let navigationRequest, navigationRequest.canOpen(
                profileID: facade.profileId, isLocked: appLockManager.isLocked, isForeground: scenePhase == .active,
                currentNotificationScope: PlanningNotificationLink.currentScope(profileID: facade.profileId)
              ) else { return nil }
        return navigationRequest
    }

    var body: some View {
        if hasCompletedOnboarding {
            ZStack {
                if isAmoled {
                    AppColors.amoledBackground.ignoresSafeArea()
                }

                TabView(selection: $selectedTab) {
                    NavigationStack {
                        HomeScreen(onSeeAllTransactions: { selectedTab = .transactions })
                            .navigationTitle(profile.id == LocalLedgerProfile.personalID ? "PennyWise" :
                                AmountPrivacy.maskAmounts(in: profile.name, hidden: amountsHidden))
                    }
                    .tabItem {
                        Label(AppTab.home.title, systemImage: AppTab.home.icon)
                    }
                    .tag(AppTab.home)

                    NavigationStack(path: $transactionsPath) {
                        TransactionListView(facade: facade)
                            .navigationDestination(for: Int64.self) { transactionID in
                                if isActiveLedger {
                                    TransactionDetailView(transactionId: transactionID, facade: facade) {
                                        NotificationCenter.default.post(name: .transactionsDidPost, object: nil)
                                    }
                                }
                            }
                    }
                    .id(tabRootIDs[.transactions])
                    .tabItem {
                        Label(AppTab.transactions.title, systemImage: AppTab.transactions.icon)
                    }
                    .tag(AppTab.transactions)

                    NavigationStack {
                        AnalyticsScreen()
                    }
                    .id(tabRootIDs[.analytics])
                    .tabItem {
                        Label(AppTab.analytics.title, systemImage: AppTab.analytics.icon)
                    }
                    .tag(AppTab.analytics)

                    #if canImport(FoundationModels)
                    if #available(iOS 26.0, *), showsChat {
                        NavigationStack {
                            ChatScreen()
                        }
                        .tabItem {
                            Label(AppTab.chat.title, systemImage: AppTab.chat.icon)
                        }
                        .tag(AppTab.chat)
                    }
                    #endif

                    NavigationStack(path: $settingsPath) {
                        SettingsScreen()
                            .navigationDestination(for: AppDestination.self, destination: settingsDestination)
                    }
                    .id(tabRootIDs[.settings])
                    .tabItem {
                        Label(AppTab.settings.title, systemImage: AppTab.settings.icon)
                    }
                    .tag(AppTab.settings)
                }
                .tint(themeManager.accentColor)
                // Quick add from the pennywise://add deep link, so it works
                // whichever tab is showing. Gated on the app lock: a sheet
                // would otherwise draw over the lock screen.
                .sheet(isPresented: Binding(
                    get: { showQuickAdd && !appLockManager.isLocked },
                    set: { showQuickAdd = $0 }
                )) {
                    NavigationStack {
                        AddEditTransactionView(facade: facade, onSave: {
                            NotificationCenter.default.post(name: .transactionsDidPost, object: nil)
                        }, showsCancel: true)
                    }
                    // Sheets don't inherit the TabView's tint.
                    .tint(themeManager.accentColor)
                }

                if appLockManager.isLocked {
                    LockScreenView()
                } else if appLockManager.appLockEnabled && scenePhase != .active {
                    // Privacy cover: keeps balances out of the app-switcher
                    // snapshot while App Lock is on.
                    Rectangle()
                        .fill(.ultraThickMaterial)
                        .ignoresSafeArea()
                }
            }
            .environment(\.isAmoledActive, isAmoled)
            .preferredColorScheme(themeManager.colorScheme)
            .modifier(SpendingNudgeSurface(facade: facade))
            .onChange(of: scenePhase) { phase in
                guard phase == .active else { return }
                aiStatus = OnDeviceAI.status
                if !showsChat && selectedTab == .chat { selectedTab = .home }
                // Bank texts the model couldn't read in the background.
                Task { await PendingAiSms.processAllProfiles() }
            }
            .task(id: pendingDestination) {
                guard !Task.isCancelled, let request = pendingDestination else { return }
                await openDestination(request)
            }
            .task { await PendingAiSms.processAllProfiles() }
            .task(id: scenePhase == .active && !appLockManager.isLocked) {
                guard scenePhase == .active, !appLockManager.isLocked else { return }
                let templates = RecurringTemplates.shared.forLedger(facade: facade)
                if let result = try? await templates.catchUp(), result.written > 0, !Task.isCancelled {
                    NotificationCenter.default.post(name: .transactionsDidPost, object: nil)
                }
                if !Task.isCancelled { await TransactionReceiptStore.forProfile(facade.profileId).purgeDeletedTransactions() }
                if !Task.isCancelled { await SubscriptionReminders.reconcileLedger(facade: facade) }
                if !Task.isCancelled { await LedgerSummaryReminders.reconcile(facade) }
            }
        } else {
            OnboardingScreen {
                hasCompletedOnboarding = true
            }
            .preferredColorScheme(themeManager.colorScheme)
        }
    }

    private func openDestination(_ request: AppNavigationRequest) async {
        switch request.destination {
        case .savedTransactionNotification(let token):
            guard let transactionID = SavedTransactionNotificationTargets.transactionID(for: token, profileID: request.profileID) else {
                navigationRequest = nil
                return
            }
            let facade = facade
            let liveID = await Task.detached(priority: .userInitiated) {
                facade.getTransactionById(transactionId: transactionID)?.transactionId
            }.value
            guard !Task.isCancelled, pendingDestination?.id == request.id else { return }
            guard liveID == transactionID,
                  SavedTransactionNotificationTargets.transactionID(for: token, profileID: request.profileID) == transactionID else {
                navigationRequest = nil
                return
            }
            transactionsPath = [transactionID]
        case .financialWidget(.recent):
            transactionsPath = []
        case let .ledgerSummary(cadence, token):
            guard cadence.token(profileID: request.profileID) == token else {
                navigationRequest = nil
                return
            }
        default:
            break
        }

        let tab = request.destination.tab
        showQuickAdd = false
        if tab == .settings { settingsPath = [request.destination] }
        tabRootIDs[tab] = request.id
        selectedTab = tab
        navigationRequest = nil
    }

    @ViewBuilder
    private func settingsDestination(_ destination: AppDestination) -> some View {
        if isActiveLedger {
            switch destination {
            case .financialWidget(.budgets): BudgetListScreen()
            case .financialWidget(.goals): GoalsScreen()
            case .financialWidget(.bills): SubscriptionsScreen(facade: facade)
            case let .billReminderAction(token, action):
                SubscriptionsScreen(facade: facade, reminder: BillReminderSelection(token: token, action: action))
            case .financialWidget(.challenge): SpendingChallengesScreen(facade: facade)
            case .bankSmsCheckup: BankSmsSetupScreen()
            case let .ledgerSummary(cadence, _):
                AnalyticsPeriodReviewSheet(facade: facade, reminderSummary: cadence)
            case .financialWidget(.recent), .financialWidget(.spending), .savedTransactionNotification: EmptyView()
            }
        }
    }
}

extension Notification.Name {
    static let transactionsDidPost = Notification.Name("pennywise.transactionsDidPost")
}
