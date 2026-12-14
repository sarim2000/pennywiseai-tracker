import Shared
import SwiftUI

/// What you have minus what you owe, one section per currency: they're never added together.
struct NetWorthScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared
    @State private var sections: [NetWorthSection] = []
    @State private var runway: [CashRunway] = []
    @State private var outlook = CashOutlook(rows: [], cardsWithoutStatement: 0)
    @State private var loaded = false
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        List {
            if loaded && sections.isEmpty {
                EmptyStateView(
                    title: "Nothing to Count Yet",
                    systemImage: "scalemass",
                    message: "Add an account or a loan to see what you have minus what you owe."
                )
                .listRowBackground(Color.clear)
            }

            if !outlook.rows.isEmpty {
                Section {
                    ForEach(outlook.rows) { row in
                        VStack(alignment: .leading, spacing: AppSpacing.sm) {
                            Text(row.currency).font(.headline)
                            LabeledContent("Recorded liquid balance") {
                                MoneyText(minorUnits: row.balance, currency: row.currency)
                            }
                            LabeledContent("Bills and card statements due") {
                                MoneyText(minorUnits: row.commitments, currency: row.currency)
                            }
                            LabeledContent("Safe to Spend Estimate") {
                                MoneyText(minorUnits: row.available, currency: row.currency)
                            }
                            if let cap = row.budgetCap {
                                LabeledContent("Overall budget left") {
                                    MoneyText(minorUnits: cap, currency: row.currency)
                                }
                            }
                            if let projection = row.projected {
                                LabeledContent("Projected monthly spending") {
                                    MoneyText(minorUnits: projection, currency: row.currency)
                                }
                            }
                        }
                    }
                } header: {
                    Text("Month-end Outlook")
                } footer: {
                    if outlook.cardsWithoutStatement > 0 {
                        Text("\(outlook.cardsWithoutStatement) credit cards need a statement amount, statement date and due day before their bills can count.")
                    }
                    Text("Available cash uses recorded balances and payments due through month-end. The spending projection extends this month’s recorded pace.")
                }
                .hiddenWhileAmountsHidden()
            }

            Section {
                if runway.isEmpty {
                    Text("Runway needs a liquid account and three complete months of activity in its currency.")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(runway) { estimate in
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            LabeledContent(estimate.currency) {
                                Text(estimate.months, format: .number.precision(.fractionLength(1)))
                                    .font(.body.monospacedDigit())
                                    .accessibilityLabel(Text("\(estimate.months, format: .number.precision(.fractionLength(1))) months"))
                            }
                            HStack {
                                Text("Monthly spending")
                                Spacer()
                                MoneyText(minorUnits: estimate.monthlySpending, currency: estimate.currency)
                            }
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        }
                        .hiddenWhileAmountsHidden()
                    }
                }
            } header: {
                Text("Cash Runway")
            } footer: {
                if !runway.isEmpty {
                    Text("Months your current savings, checking and cash balances could cover at your recent spending rate.")
                }
            }
            .hiddenWhileAmountsHidden()

            ForEach(sections, id: \.currency) { section in
                Section {
                    if section.hasTotal {
                        NetWorthRow(
                            title: String(localized: "Net Worth"),
                            subtitle: nil,
                            systemImage: "equal.circle.fill",
                            tint: .accentColor,
                            amountMinor: section.totalMinor,
                            currency: section.currency,
                            isTotal: true
                        )
                    }
                    ForEach(section.accounts, id: \.accountKey) { account in
                        NetWorthRow(
                            title: account.bankName,
                            subtitle: "••\(account.accountLast4)",
                            systemImage: "building.columns.fill",
                            tint: .blue,
                            amountMinor: account.balanceMinor,
                            currency: section.currency
                        )
                    }
                    ForEach(section.loans) { loan in
                        NetWorthRow(
                            title: loan.personName,
                            subtitle: loan.isLent ? String(localized: "Owes you") : String(localized: "You owe"),
                            systemImage: loan.isLent ? "arrow.down.left.circle.fill" : "arrow.up.right.circle.fill",
                            tint: loan.isLent ? AppColors.income : AppColors.expense,
                            amountMinor: NetWorth.shared.signedLoanMinor(loan: loan),
                            currency: section.currency
                        )
                    }
                    ForEach(Array(section.cards.enumerated()), id: \.offset) { _, card in
                        NetWorthRow(
                            title: card.bankName,
                            subtitle: String(localized: "••\(card.last4) · Not counted"),
                            systemImage: "creditcard.fill",
                            tint: .orange,
                            amountMinor: card.balanceMinor,
                            currency: section.currency,
                            isMuted: true
                        )
                    }
                } header: {
                    Text(section.currency)
                } footer: {
                    if !section.cards.isEmpty {
                        Text("Card balances aren't counted: a bank message may give what you owe or the limit still available.")
                    }
                }
            }
        }
        .navigationTitle("Net Worth")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
        // A balance may have arrived from a Shortcuts SMS import while in the background.
        .onChange(of: scenePhase) { phase in
            if phase == .active { Task { await load() } }
        }
    }

    private func load() async {
        let facade = facade
        let result = await Task.detached(priority: .userInitiated) {
            let accounts = facade.getAllAccounts()
            let cards = facade.getAllCards()
            let sections = NetWorth.shared.sections(accounts: accounts, cards: cards, loans: facade.getLoans())
            let previous = CashRunway.previousMonths().map { facade.getPeriodTotals(period: $0) }
            let runway = CashRunway.estimate(accounts: accounts, previous: previous)
            return (sections, runway, CashOutlook.read(facade: facade, accounts: accounts, cards: cards))
        }.value
        guard !Task.isCancelled, facade.isCurrentProfileScope,
              facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else { return }
        (sections, runway, outlook) = result
        loaded = true
    }
}

struct CashOutlook {
    struct Row: Identifiable {
        let currency: String
        let balance: Int64
        let commitments: Int64
        let available: Int64
        let budgetCap: Int64?
        let projected: Int64?
        var id: String { currency }
    }

    let rows: [Row]
    let cardsWithoutStatement: Int

    static func read(
        facade: PennyWiseSharedFacade, accounts: [SharedAccountItem], cards: [SharedCardItem],
        now: Date = .now, calendar: Calendar = .current
    ) -> Self {
        let month = SpendingPeriod.month(containing: now, calendar: calendar)
        let startOfToday = calendar.startOfDay(for: now)
        let tomorrow = calendar.date(byAdding: .day, value: 1, to: startOfToday) ?? now
        let days = calendar.dateComponents([.day], from: month.start, to: month.end).day ?? 30
        let elapsed = calendar.dateComponents([.day], from: month.start, to: tomorrow).day ?? 1
        let balances = accounts.filter {
            let type = $0.accountType?.uppercased() ?? ""
            return !$0.isCreditCard && type != "LOAN" && !(type == "CASH" && $0.balanceMinor < 0) &&
                !($0.accountLast4 == "WALLET" && $0.balanceMinor < 0)
        }.map { CurrencyTotal(currency: $0.currency, amountMinor: $0.balanceMinor) }
        let caps = facade.getAllBudgets().filter {
            $0.isActive && $0.groupType == "LIMIT" && $0.categoryBreakdowns.isEmpty &&
                $0.startEpochMillis <= now.epochMillis && now.epochMillis < $0.endEpochMillis
        }.compactMap { budget in
            minor(max(0, Decimal(budget.limitMinor) - Decimal(budget.spentMinor))).map {
                CurrencyTotal(currency: budget.currency, amountMinor: $0)
            }
        }
        var due = facade.getAllSubscriptions().filter {
            $0.state.uppercased() == "ACTIVE" && $0.amountMinor > 0 &&
                $0.nextPaymentEpochMillis.map { startOfToday.epochMillis <= $0.int64Value && $0.int64Value < month.endEpochMillis } == true
        }.map { CurrencyTotal(currency: $0.currency, amountMinor: $0.amountMinor) }
        var missing = 0
        for card in cards where card.isActive && card.cardType == "CREDIT" {
            let statement = card.statementSettings
            guard let amount = statement.statementAmountMinor?.int64Value,
                  let date = statement.statementDateEpochMillis?.int64Value,
                  let day = statement.dueDay?.int32Value,
                  let dueDate = CardStatements.shared.dueAfter(statementDate: date, dueDay: day)?.int64Value else {
                missing += 1
                continue
            }
            if amount > 0, CardStatementDate.local(dueDate) < month.end {
                due.append(CurrencyTotal(currency: card.currency, amountMinor: amount))
            }
        }
        let covered = SpendingPeriod(startEpochMillis: month.startEpochMillis, endEpochMillis: min(tomorrow, month.end).epochMillis)
        let recordedSpending = originalSpendingTotals(facade.getPeriodTotals(period: covered).spendRows)
        return estimate(balances: balances, commitments: due, caps: caps, spending: recordedSpending,
                        monthDays: days, elapsedDays: elapsed, cardsWithoutStatement: missing)
    }

    static func estimate(
        balances: [CurrencyTotal], commitments: [CurrencyTotal], caps: [CurrencyTotal], spending: [CurrencyTotal],
        monthDays: Int, elapsedDays: Int, cardsWithoutStatement: Int = 0
    ) -> Self {
        let held = sums(balances)
        let dues = sums(commitments)
        let monthSpend = sums(spending)
        let budgetLimits = Dictionary(grouping: caps, by: \.currency).compactMapValues { group in group.map(\.amountMinor).min() }
        let currencies = Set(held.keys).union(dues.keys).sorted()
        let rows = currencies.compactMap { currency -> Row? in
            let balance = held[currency] ?? 0
            let due = dues[currency] ?? 0
            let net = balance - due
            let cap = budgetLimits[currency]
            let available = cap.map { min(Decimal(max(0, $0)), net) } ?? net
            let projection = monthSpend[currency].flatMap { total -> Int64? in
                guard elapsedDays > 0, monthDays >= elapsedDays, total >= 0 else { return nil }
                var projected = total * Decimal(monthDays) / Decimal(elapsedDays)
                var rounded = Decimal.zero
                NSDecimalRound(&rounded, &projected, 0, .plain)
                return minor(rounded)
            }
            guard let balance = minor(balance), let due = minor(due), let available = minor(available) else { return nil }
            return Row(currency: currency, balance: balance, commitments: due, available: available, budgetCap: cap, projected: projection)
        }
        return Self(rows: rows, cardsWithoutStatement: cardsWithoutStatement)
    }

    private static func sums(_ amounts: [CurrencyTotal]) -> [String: Decimal] {
        Dictionary(grouping: amounts, by: \.currency).mapValues { $0.reduce(Decimal.zero) { $0 + Decimal($1.amountMinor) } }
    }

    private static func minor(_ decimal: Decimal) -> Int64? {
        guard decimal >= Decimal(Int64.min), decimal <= Decimal(Int64.max) else { return nil }
        return NSDecimalNumber(decimal: decimal).int64Value
    }
}

struct CashRunway: Identifiable {
    let currency: String
    let monthlySpending: Int64
    let months: Decimal

    var id: String { currency }

    static func previousMonths(now: Date = Date(), calendar: Calendar = .current) -> [SpendingPeriod] {
        let current = SpendingPeriod.month(containing: now, calendar: calendar)
        return (1...3).compactMap { offset in
            calendar.date(byAdding: .month, value: -offset, to: current.start)
                .map { .month(containing: $0, calendar: calendar) }
        }
    }

    static func estimate(accounts: [SharedAccountItem], previous: [PeriodTotals]) -> [Self] {
        guard previous.count == 3 else { return [] }
        let liquid = accounts.filter {
            !$0.isCreditCard && ["SAVINGS", "CURRENT", "CASH", "CHECKING"].contains($0.accountType?.uppercased() ?? "")
        }
        let cycles = previous.map { period in
            let active = Set(period.rows.map(\.currency))
            let spent = Dictionary(uniqueKeysWithValues: originalSpendingTotals(period.spendRows).map { ($0.currency, $0.amountMinor) })
            let currenciesWithSpend = Set(period.spendRows.map(\.currency))
            return (active, spent, currenciesWithSpend)
        }
        return Dictionary(grouping: liquid, by: \.currency).compactMap { currency, accounts in
            let spending = cycles.compactMap { active, spent, currenciesWithSpend -> Int64? in
                guard active.contains(currency) else { return nil }
                return currenciesWithSpend.contains(currency) ? spent[currency] : 0
            }
            guard spending.count == 3 else { return nil }
            let mean = spending.reduce(Decimal.zero) { $0 + Decimal($1) } / 3
            guard mean > 0 else { return nil }
            var roundedMean = Decimal.zero
            var meanToRound = mean
            NSDecimalRound(&roundedMean, &meanToRound, 0, .plain)
            let balance = accounts.reduce(Decimal.zero) { $0 + Decimal($1.balanceMinor) }
            var ratio = max(Decimal.zero, balance) / mean
            var months = Decimal.zero
            NSDecimalRound(&months, &ratio, 1, .down)
            return Self(currency: currency, monthlySpending: NSDecimalNumber(decimal: roundedMean).int64Value, months: months)
        }.sorted { $0.currency < $1.currency }
    }
}

/// A line of a net-worth section; at accessibility sizes the amount goes under the title.
private struct NetWorthRow: View {
    let title: String
    let subtitle: String?
    let systemImage: String
    let tint: Color
    let amountMinor: Int64
    let currency: String
    var isTotal = false
    var isMuted = false
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let large = dynamicTypeSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.xs))
            : AnyLayout(HStackLayout(alignment: .center, spacing: AppSpacing.md))
        layout {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(isTotal ? AppTypography.headline : AppTypography.body)
                        .lineLimit(large ? 3 : 1)
                    if let subtitle {
                        Text(subtitle)
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            } icon: {
                Image(systemName: systemImage)
                    .foregroundStyle(tint)
            }
            if !large { Spacer(minLength: AppSpacing.sm) }
            MoneyText(minorUnits: amountMinor, currency: currency)
                .font(isTotal ? AppTypography.amountMedium : AppTypography.amountSmall)
                .foregroundStyle(isMuted ? .secondary : .primary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        }
        .padding(.vertical, isTotal ? AppSpacing.xs : 0)
        .accessibilityElement(children: .combine)
    }
}
