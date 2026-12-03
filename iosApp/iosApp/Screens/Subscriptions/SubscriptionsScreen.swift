import Shared
import SwiftUI
import UIKit

extension SharedSubscriptionItem: @retroactive Identifiable {}

struct SubscriptionsScreen: View {
    @StateObject private var viewModel: SubscriptionsViewModel
    @State private var showAddSubscription = false
    @State private var editingSubscription: SharedSubscriptionItem?
    @State private var completingBill: SharedSubscriptionItem?
    @State private var insight: BillingInsight?
    @AppStorage private var remindersEnabled: Bool
    @Environment(\.scenePhase) private var scenePhase
    @State private var requestingReminders = false
    @State private var permissionDenied = false

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        _viewModel = StateObject(wrappedValue: SubscriptionsViewModel(facade: facade))
        _remindersEnabled = AppStorage(
            wrappedValue: false, LocalProfilePreferences.key(SubscriptionReminders.storageKey, profileId: facade.profileId)
        )
    }

    var body: some View {
        List {
            Section {
                NavigationLink {
                    BillCalendarScreen(subscriptions: viewModel.subscriptions)
                } label: {
                    Label("Bill Calendar", systemImage: "calendar")
                }
                NavigationLink {
                    RecurringTemplatesScreen(facade: viewModel.facade)
                } label: {
                    Label("Recurring Transactions", systemImage: "arrow.clockwise")
                }
                Toggle(isOn: Binding(get: { remindersEnabled }, set: setReminderEnabled)) {
                    Label("Due-date Reminders", systemImage: "bell")
                }
                .disabled(requestingReminders)
                if remindersEnabled {
                    reminderStatus
                }
            } footer: {
                Text("Reminders for bills with a due date appear at 9 AM and leave out amounts and merchant names.")
            }

            billingInsights
            if viewModel.subscriptions.isEmpty && viewModel.incomeSchedules.isEmpty {
                emptyState
            } else {
                subscriptionsList
            }
        }
        .refreshable {
            await viewModel.refresh()
        }
        .navigationTitle("Subscriptions")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showAddSubscription = true
                } label: {
                    Image(systemName: "plus")
                }
            }
        }
        .onAppear {
            viewModel.loadSubscriptions()
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { viewModel.loadSubscriptions() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .subscriptionScheduleDidChange)) { event in
            if event.object as? String == viewModel.facade.profileId { viewModel.loadSubscriptions() }
        }
        .alert("Notifications Are Off", isPresented: $permissionDenied) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Allow PennyWise notifications in Settings to use due-date reminders.")
        }
        .sheet(isPresented: $showAddSubscription) {
            NavigationStack {
                AddEditSubscriptionScreen(
                    viewModel: viewModel,
                    onSave: { viewModel.loadSubscriptions() }
                )
            }
        }
        .sheet(item: $editingSubscription) { subscription in
            NavigationStack {
                AddEditSubscriptionScreen(
                    viewModel: viewModel,
                    editingSubscription: subscription,
                    onSave: { viewModel.loadSubscriptions() }
                )
            }
        }
        .sheet(item: $completingBill) { subscription in
            BillPaymentSheet(
                subscription: subscription, facade: viewModel.facade, onSave: viewModel.loadSubscriptions
            )
        }
        .sheet(item: $insight) { selected in
            BillingInsightsSheet(insight: selected, viewModel: viewModel)
        }
    }

    private func setReminderEnabled(_ enabled: Bool) {
        guard enabled else {
            remindersEnabled = false
            SubscriptionReminders.refresh(facade: viewModel.facade)
            Task { await viewModel.updateReminderStatus() }
            return
        }
        requestingReminders = true
        Task {
            remindersEnabled = await SubscriptionReminders.requestPermission()
            permissionDenied = !remindersEnabled
            requestingReminders = false
            SubscriptionReminders.refresh(facade: viewModel.facade)
            await viewModel.updateReminderStatus()
        }
    }

    @ViewBuilder
    private var reminderStatus: some View {
        switch viewModel.reminderStatus {
        case .off:
            EmptyView()
        case .permissionRequired:
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) {
                    UIApplication.shared.open(url)
                }
            } label: {
                Label("Allow Notifications in Settings", systemImage: "bell.slash")
            }
        case .queued(let count):
            Text(count == 0 ? "No reminders queued." : "^[\(count) reminder](inflect: true) queued")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private var billingInsights: some View {
        if viewModel.insightsUnavailable {
            Section {
                Text("Couldn’t review posted charges.")
                    .foregroundStyle(.secondary)
            }
        }
        if !viewModel.reviews.isEmpty {
            Section("Review Payments") {
                ForEach(viewModel.reviews, id: \.subscriptionId) { review in
                    Button {
                        insight = .payment(review)
                    } label: {
                        insightLabel(
                            merchant: review.merchantName,
                            subtitle: review.priceChanged ? "New price" : "Payment found",
                            amount: review.charge.amountMinor, currency: review.charge.currency
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        if !viewModel.suggestions.isEmpty {
            Section("Recurring Charge Suggestions") {
                ForEach(viewModel.suggestions, id: \.key) { suggestion in
                    Button {
                        insight = .suggestion(suggestion)
                    } label: {
                        insightLabel(
                            merchant: suggestion.latest.merchantName,
                            subtitle: BillingCycleOption(rawValue: suggestion.cadence)?.label ?? "Recurring",
                            amount: suggestion.latest.amountMinor, currency: suggestion.latest.currency
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func insightLabel(
        merchant: String, subtitle: LocalizedStringKey, amount: Int64, currency: String
    ) -> some View {
        HStack(spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(merchant).font(AppTypography.body)
                Text(subtitle).font(AppTypography.caption).foregroundStyle(.secondary)
            }
            Spacer()
            MoneyText(minorUnits: amount, currency: currency)
                .font(AppTypography.amountSmall)
            Image(systemName: "chevron.right")
                .font(.caption2)
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
        }
        .contentShape(Rectangle())
    }

    // MARK: - Subscriptions List

    @ViewBuilder private var subscriptionsList: some View {
        if !viewModel.subscriptions.isEmpty {
            Section {
                subscriptionRows(viewModel.subscriptions)
            } header: {
                Text("^[\(viewModel.subscriptions.count) subscription](inflect: true)")
            }
        }
        if !viewModel.incomeSchedules.isEmpty {
            Section("Scheduled Income") {
                subscriptionRows(viewModel.incomeSchedules)
            }
        }
    }

    private func subscriptionRows(_ rows: [SharedSubscriptionItem]) -> some View {
        ForEach(rows) { subscription in
            SubscriptionRow(subscription: subscription, currencyCode: subscription.currency)
            .contentShape(Rectangle())
            .onTapGesture {
                editingSubscription = subscription
            }
            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                Button(role: .destructive) {
                    _ = viewModel.deleteSubscription(id: subscription.id)
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
            .swipeActions(edge: .leading, allowsFullSwipe: false) {
                if subscription.direction == "EXPENSE", subscription.nextPaymentEpochMillis != nil,
                   MoneyTotals.shared.isActiveSubscription(state: subscription.state),
                   SubscriptionAutomation.shared.canMarkPaidNow(subscription: subscription) {
                    Button {
                        completingBill = subscription
                    } label: {
                        Label("Mark Paid", systemImage: "checkmark.circle")
                    }
                    .tint(.green)
                }
                Button {
                    editingSubscription = subscription
                } label: {
                    Label("Edit", systemImage: "pencil")
                }
                .tint(.orange)
            }
        }
    }

    // MARK: - Empty State

    private var emptyState: some View {
        Section {
            VStack(spacing: AppSpacing.md) {
                Image(systemName: "repeat.circle")
                    .font(.system(size: 48))
                    .foregroundStyle(.secondary)
                Text("No subscriptions yet")
                    .font(AppTypography.headline)
                Text("Tap + to add a subscription")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, AppSpacing.xl)
            .listRowBackground(Color.clear)
        }
    }
}

private struct BillPaymentSheet: View {
    let subscription: SharedSubscriptionItem
    let onSave: () -> Void
    private let scopedPayments: ScopedBillPayments
    @Environment(\.dismiss) private var dismiss
    @State private var nextDate: Date
    @State private var scheduleNext = true
    @State private var logExpense = false
    @State private var saving = false
    @State private var failed = false

    init(subscription: SharedSubscriptionItem, facade: PennyWiseSharedFacade, onSave: @escaping () -> Void) {
        self.subscription = subscription
        self.onSave = onSave
        scopedPayments = BillPayments.shared.forLedger(facade: facade)
        let due = Date(epochMillis: subscription.nextPaymentEpochMillis?.int64Value ?? Date().epochMillis)
        let calendar = Calendar.current
        let next = SubscriptionAutomation.shared.nextDueAfterPayment(subscription: subscription).map { Date(epochMillis: $0.int64Value) }
            ?? calendar.date(byAdding: .month, value: 1, to: due) ?? due
        _nextDate = State(initialValue: calendar.startOfDay(for: next))
    }

    private var firstAllowedDate: Date {
        let due = Date(epochMillis: subscription.nextPaymentEpochMillis?.int64Value ?? Date().epochMillis)
        return SpendingPeriod.day(containing: due).end
    }

    var body: some View {
        NavigationStack {
            Form {
                LabeledContent {
                    MoneyText(minorUnits: subscription.amountMinor, currency: subscription.currency)
                } label: {
                    MaskedText(subscription.merchantName)
                }
                Section {
                    Toggle("Schedule Next Bill", isOn: $scheduleNext)
                    if scheduleNext {
                        DatePicker("Next Due", selection: $nextDate, in: firstAllowedDate..., displayedComponents: .date)
                    }
                }
                Section {
                    Toggle("Also Log an Expense", isOn: $logExpense)
                } footer: {
                    Text("Leave this off if this payment is already in Transactions.")
                }
            }
            .navigationTitle("Mark Bill Paid")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Confirm") { complete() }
                        .disabled(saving)
                }
            }
            .alert("Couldn’t update the bill", isPresented: $failed) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("If the subscription changed, reopen it and try again.")
            }
        }
    }

    private func complete() {
        let next = scheduleNext ? Calendar.current.startOfDay(for: nextDate) : nil
        let recordExpense = logExpense
        saving = true
        Task {
            let success = try? await scopedPayments.complete(
                subscription: subscription,
                nextDueEpochMillis: next.map { KotlinLong(value: $0.epochMillis) },
                logExpense: recordExpense
            )
            saving = false
            if success?.boolValue == true {
                onSave()
                dismiss()
            } else {
                failed = true
            }
        }
    }
}

private struct BillCalendarScreen: View {
    let subscriptions: [SharedSubscriptionItem]
    @State private var month = Date()

    var body: some View {
        let period = SpendingPeriod.month(containing: month)
        let upcoming = UpcomingBills.companion.from(subscriptions: subscriptions, window: period)
        let days = Dictionary(grouping: upcoming.bills.filter { $0.dueEpochMillis >= period.startEpochMillis }) {
            Calendar.current.startOfDay(for: Date(epochMillis: $0.dueEpochMillis))
        }
        List {
            HStack {
                Button {
                    changeMonth(by: -1)
                } label: {
                    Image(systemName: "chevron.backward")
                }
                .accessibilityLabel("Previous month")
                Spacer()
                Text(month.formatted(.dateTime.month(.wide).year()))
                    .font(AppTypography.headline)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button {
                    changeMonth(by: 1)
                } label: {
                    Image(systemName: "chevron.forward")
                }
                .accessibilityLabel("Next month")
            }
            .buttonStyle(.borderless)

            if days.isEmpty {
                Text("No bills are scheduled this month.")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(days.keys.sorted(), id: \.self) { day in
                    Section(day.formatted(date: .complete, time: .omitted)) {
                        ForEach(days[day] ?? [], id: \.subscriptionId) { bill in
                            HStack {
                                MaskedText(bill.merchantName)
                                Spacer()
                                MoneyText(minorUnits: bill.amountMinor, currency: bill.currency)
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle("Bill Calendar")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func changeMonth(by value: Int) {
        let firstDay = SpendingPeriod.month(containing: month).start
        month = Calendar.current.date(byAdding: .month, value: value, to: firstDay) ?? month
    }
}

// MARK: - Subscription Row

private struct SubscriptionRow: View {
    let subscription: SharedSubscriptionItem
    let currencyCode: String

    private var isIncome: Bool { subscription.direction == "INCOME" }
    private var nextDate: Int64? {
        let next = isIncome ? SubscriptionAutomation.shared.nextExpectedIncome(subscription: subscription) : subscription.nextPaymentEpochMillis
        return next?.int64Value
    }

    var body: some View {
        HStack(spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(subscription.merchantName)
                    .font(AppTypography.body)
                    .lineLimit(1)

                HStack(spacing: AppSpacing.sm) {
                    if let category = subscription.category {
                        Text(category)
                            .font(AppTypography.caption2)
                            .foregroundStyle(AppColors.categoryColor(for: category))
                            .padding(.horizontal, AppSpacing.sm)
                            .padding(.vertical, 2)
                            .background(
                                AppColors.categoryColor(for: category).opacity(0.1),
                                in: Capsule()
                            )
                    }

                    stateBadge

                    if let millis = nextDate {
                        Text("Next \(Date(epochMillis: millis).formatted(date: .abbreviated, time: .omitted))")
                            .font(AppTypography.caption2)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                if !isIncome, let paid = subscription.lastPaidAtEpochMillis {
                    Text("Last paid \(Date(epochMillis: paid.int64Value).formatted(date: .abbreviated, time: .omitted))")
                        .font(AppTypography.caption2)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            MoneyText(minorUnits: subscription.amountMinor, currency: currencyCode)
                .font(AppTypography.amountMedium)
                .foregroundStyle(isIncome ? AppColors.income : AppColors.expense)
        }
        .padding(.vertical, AppSpacing.xs)
    }

    private var stateLabel: String? {
        switch subscription.state.uppercased() {
        case "ACTIVE": return nil
        case "PAUSED": return String(localized: "Paused")
        case "HIDDEN": return String(localized: "Hidden")
        case "CANCELLED": return String(localized: "Cancelled")
        case "ENDED": return String(localized: "Ended")
        default: return nil
        }
    }

    @ViewBuilder
    private var stateBadge: some View {
        if let stateLabel {
            Text(stateLabel)
                .font(AppTypography.caption2)
                .foregroundStyle(.secondary)
                .padding(.horizontal, AppSpacing.sm)
                .padding(.vertical, 2)
                .background(Color.secondary.opacity(0.1), in: Capsule())
        }
    }
}
