import Shared
import SwiftUI

/// What you have minus what you owe, one section per currency: they're never added together.
struct NetWorthScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared
    @State private var sections: [NetWorthSection] = []
    @State private var runway: [CashRunway] = []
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
                            title: "Net Worth",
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
                            subtitle: loan.isLent ? "Owes you" : "You owe",
                            systemImage: loan.isLent ? "arrow.down.left.circle.fill" : "arrow.up.right.circle.fill",
                            tint: loan.isLent ? AppColors.income : AppColors.expense,
                            amountMinor: NetWorth.shared.signedLoanMinor(loan: loan),
                            currency: section.currency
                        )
                    }
                    ForEach(Array(section.cards.enumerated()), id: \.offset) { _, card in
                        NetWorthRow(
                            title: card.bankName,
                            subtitle: "••\(card.last4) · Not counted",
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
        .onAppear(perform: load)
        .refreshable { load() }
        // A balance may have arrived from a Shortcuts SMS import while in the background.
        .onChange(of: scenePhase) { phase in
            if phase == .active { load() }
        }
    }

    private func load() {
        let accounts = facade.getAllAccounts()
        sections = NetWorth.shared.sections(
            accounts: accounts,
            cards: facade.getAllCards(),
            loans: facade.getLoans()
        )
        let previous = CashRunway.previousMonths()
        runway = CashRunway.estimate(accounts: accounts, previous: previous.map { facade.getPeriodTotals(period: $0) })
        loaded = true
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
