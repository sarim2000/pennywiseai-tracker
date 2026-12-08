import Shared
import SwiftUI

/// How a bill's due date reads on Home: relative words near today, the date otherwise.
enum BillDue: Equatable {
    case overdue
    case today
    case tomorrow
    case later

    /// Overdue comes from the shared rule (due before the window's start), so the card and
    /// its total agree; the rest is the device calendar's today and tomorrow.
    static func of(_ bill: UpcomingBill, now: Date = Date(), calendar: Calendar = .current) -> BillDue {
        if bill.isOverdue { return .overdue }
        let due = Date(epochMillis: bill.dueEpochMillis)
        if calendar.isDate(due, inSameDayAs: now) { return .today }
        if let tomorrow = calendar.date(byAdding: .day, value: 1, to: now),
           calendar.isDate(due, inSameDayAs: tomorrow) { return .tomorrow }
        return .later
    }

    func label(for due: Date) -> String {
        let date = due.formatted(.dateTime.day().month(.abbreviated))
        switch self {
        case .overdue: return String(localized: "Overdue since \(date)")
        case .today: return String(localized: "Due today")
        case .tomorrow: return String(localized: "Due tomorrow")
        case .later: return String(localized: "Due \(date)")
        }
    }
}

extension SpendingPeriod {
    /// [start of today, start of the day [days] later) in the device calendar: today and the
    /// days after it, [days] in all.
    static func days(_ days: Int, from date: Date = Date(), calendar: Calendar = .current) -> SpendingPeriod {
        let start = calendar.startOfDay(for: date)
        let end = calendar.date(byAdding: .day, value: days, to: start).map { calendar.startOfDay(for: $0) } ?? start
        return SpendingPeriod(startEpochMillis: start.epochMillis, endEpochMillis: end.epochMillis)
    }
}

/// Home's list of subscription payments due in the next 30 days, overdue ones first.
struct UpcomingBillsCard: View {
    static let windowDays = 30
    private static let maxRows = 5

    let upcoming: UpcomingBills
    @State private var showsAll = false
    @Environment(\.isAmoledActive) private var isAmoled
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    /// Side by side normally; stacked at accessibility sizes, so an amount is never cut short.
    private func rowLayout(_ alignment: VerticalAlignment = .center) -> AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.xs))
            : AnyLayout(HStackLayout(alignment: alignment, spacing: AppSpacing.md))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            HStack {
                Text("Upcoming Bills")
                    .font(AppTypography.headline)
                Spacer()
                NavigationLink("See All") {
                    SubscriptionsScreen()
                }
                .font(AppTypography.caption)
            }

            VStack(spacing: AppSpacing.sm) {
                ForEach(upcoming.bills.prefix(showsAll ? upcoming.bills.count : Self.maxRows), id: \.subscriptionId) { bill in
                    row(bill)
                }
                // Overdue rows come first, so the rest of the list opens here rather than
                // on Subscriptions, which isn't in due order.
                let more = upcoming.bills.count - Self.maxRows
                if more > 0 {
                    Button(showsAll ? "Show less" : "Show \(more) more") {
                        withAnimation { showsAll.toggle() }
                    }
                    .font(AppTypography.caption)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }

                // One total line per currency, never one cross-currency sum.
                if upcoming.bills.count > 1 {
                    Divider()
                    let totalLayout = rowLayout(.firstTextBaseline)
                    totalLayout {
                        Text("Total")
                            .font(AppTypography.body)
                        Spacer(minLength: 0)
                        totalLines
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(AppSpacing.md)
            .background(RoundedRectangle(cornerRadius: 12).fill(AppColors.surface(isAmoled: isAmoled)))

            if upcoming.undatedCount > 0 {
                Text(upcoming.undatedCount == 1
                     ? "1 subscription has no next payment date."
                     : "\(upcoming.undatedCount) subscriptions have no next payment date.")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var totalLines: some View {
        VStack(alignment: dynamicTypeSize.isAccessibilitySize ? .leading : .trailing, spacing: 2) {
            ForEach(upcoming.totals, id: \.currency) { total in
                MoneyText(minorUnits: total.amountMinor, currency: total.currency)
                    .font(AppTypography.amountSmall)
                    .fixedSize()
            }
        }
    }

    private func row(_ bill: UpcomingBill) -> some View {
        let dueDate = Date(epochMillis: bill.dueEpochMillis)
        let due = BillDue.of(bill)
        let layout = rowLayout()
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                Text(bill.merchantName)
                    .font(AppTypography.body)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? 2 : 1)
                HStack(spacing: AppSpacing.xs) {
                    if due == .overdue {
                        Image(systemName: "exclamationmark.circle.fill")
                            .accessibilityHidden(true)
                    }
                    Text(due.label(for: dueDate))
                }
                .font(AppTypography.caption)
                .foregroundStyle(due == .overdue ? Color.red : .secondary)
            }
            Spacer(minLength: 0)
            // The merchant truncates first; the amount always shows whole.
            MoneyText(minorUnits: bill.amountMinor, currency: bill.currency)
                .font(AppTypography.amountMedium)
                .fixedSize()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}
