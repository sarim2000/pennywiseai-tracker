import Shared
import SwiftUI

/// Android-parity summary: spending hero with a trend-vs-previous-period
/// badge, then Income / Expenses / Net, then the secondary stats row.
struct AnalyticsSummaryCard: View {
    let summary: AnalyticsSummaryData
    @Environment(\.isAmoledActive) private var isAmoled
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            // Spending hero + trend vs previous period
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text("Spent this period")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)

                HStack(alignment: .firstTextBaseline, spacing: AppSpacing.sm) {
                    ConvertedAmountText(total: summary.totalSpending, font: AppTypography.amountLarge)
                        .minimumScaleFactor(0.5)

                    if let trend = summary.spendingTrendPct {
                        trendBadge(trend)
                            .hiddenWhileAmountsHidden()
                    }
                }
            }

            Divider()

            // Income / Expenses / Net — mirrors the Android summary row.
            // ViewThatFits measures at full size, so the row stacks (rather
            // than wrapping mid-number or shrinking one figure more than the
            // others) when it doesn't fit: SE, or large Dynamic Type.
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .top, spacing: AppSpacing.md) { totalsColumns }
                VStack(alignment: .leading, spacing: AppSpacing.sm) { totalsColumns }
            }

            Divider()

            ViewThatFits(in: .horizontal) {
                HStack(alignment: .top, spacing: AppSpacing.md) { statsColumns }
                VStack(alignment: .leading, spacing: AppSpacing.sm) { statsColumns }
            }
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }

    @ViewBuilder
    private var totalsColumns: some View {
        statColumn("Income") {
            ConvertedAmountText(total: summary.income, font: AppTypography.amountMedium, color: .green)
        }
        statColumn("Expenses") {
            ConvertedAmountText(total: summary.totalSpending, font: AppTypography.amountMedium, color: .red)
        }
        statColumn("Net") {
            let neutralNet = amountsHidden || summary.net.isTotalUnavailable || !summary.net.unconverted.isEmpty
            ConvertedAmountText(
                total: summary.net,
                font: AppTypography.amountMedium,
                color: neutralNet ? .primary : summary.net.amountMinor >= 0 ? .green : .red
            )
        }
    }

    @ViewBuilder
    private var statsColumns: some View {
        statColumn("Transactions") {
            Text("\(summary.transactionCount)")
                .font(AppTypography.amountMedium)
        }
        statColumn("Daily avg") {
            ConvertedAmountText(total: summary.dailyAverage, font: AppTypography.amountMedium)
        }
        if let topCategory = summary.topCategoryName {
            statColumn("Top category") {
                HStack(spacing: AppSpacing.xs) {
                    Circle()
                        .fill(AppColors.categoryColor(for: topCategory))
                        .frame(width: 8, height: 8)
                    Text(topCategory)
                        .font(AppTypography.caption)
                        .fontWeight(.medium)
                        .lineLimit(1)
                }
            }
        }
    }

    private func statColumn<Value: View>(_ label: LocalizedStringKey, @ViewBuilder value: () -> Value) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            Text(label)
                .font(AppTypography.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            value()
        }
        .fixedSize()
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// "↑ 12%" in red for more spending, "↓ 8%" in green for less.
    private func trendBadge(_ pct: Int) -> some View {
        let up = pct >= 0
        return HStack(spacing: 2) {
            Image(systemName: up ? "arrow.up.right" : "arrow.down.right")
                .font(.caption2.bold())
            Text("\(pct.magnitude)%")
                .font(AppTypography.caption)
                .fontWeight(.semibold)
        }
        .foregroundStyle(up ? .red : .green)
        .padding(.horizontal, AppSpacing.sm)
        .padding(.vertical, 3)
        .background(Capsule().fill((up ? Color.red : Color.green).opacity(0.12)))
        .accessibilityLabel(
            up
                ? Text("\(pct.magnitude) percent more than the previous period")
                : Text("\(pct.magnitude) percent less than the previous period")
        )
    }
}
