import SwiftUI

struct CategoryPieChart: View {
    let categories: [CategoryBreakdownItem]
    @Environment(\.isAmoledActive) private var isAmoled

    /// Slices are the categories above zero: one that refunds took to zero or below has no
    /// share to draw (the Categories list still shows its signed figure).
    private var topCategories: [CategoryBreakdownItem] {
        let slices = categories.filter { $0.totalMinor > 0 }
        let top = Array(slices.prefix(7))
        let otherTotal = slices.dropFirst(7).reduce(Int64(0)) { $0 + $1.totalMinor }
        let otherCount = slices.dropFirst(7).reduce(0) { $0 + $1.count }
        if otherTotal > 0 {
            let totalAll = slices.reduce(Int64(0)) { $0 + $1.totalMinor }
            let pct = Double(otherTotal) / Double(max(totalAll, 1)) * 100.0
            return top + [CategoryBreakdownItem(
                name: "Others",
                totalMinor: otherTotal,
                count: otherCount,
                percentage: pct,
                color: .gray
            )]
        }
        return top
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text("Category Breakdown")
                .font(AppTypography.headline)

            if topCategories.isEmpty {
                emptyState
            } else {
                HStack(alignment: .top, spacing: AppSpacing.md) {
                    pieChart
                        .frame(width: 160, height: 160)

                    legend
                }
            }
        }
        // Full width like the cards around it, whatever the legend's width.
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }

    private var emptyState: some View {
        // Categories that refunds took to zero or below still have rows, just nothing to draw.
        Text(categories.isEmpty ? "No category data available" : "No category spending above zero to chart")
            .font(AppTypography.caption)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, minHeight: 120)
            .multilineTextAlignment(.center)
    }

    private var pieChart: some View {
        Canvas { context, size in
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            let radius = min(size.width, size.height) / 2 - 4
            let innerRadius = radius * 0.55
            let total = topCategories.reduce(Int64(0)) { $0 + $1.totalMinor }
            guard total > 0 else { return }

            var startAngle = Angle.degrees(-90)

            for item in topCategories {
                let fraction = Double(item.totalMinor) / Double(total)
                let sweepAngle = Angle.degrees(fraction * 360)
                let endAngle = startAngle + sweepAngle

                var path = Path()
                path.addArc(center: center, radius: radius, startAngle: startAngle, endAngle: endAngle, clockwise: false)
                path.addArc(center: center, radius: innerRadius, startAngle: endAngle, endAngle: startAngle, clockwise: true)
                path.closeSubpath()

                context.fill(path, with: .color(item.color))
                startAngle = endAngle
            }
        }
    }

    private var legend: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            ForEach(topCategories) { item in
                HStack(spacing: AppSpacing.sm) {
                    Circle()
                        .fill(item.color)
                        .frame(width: 10, height: 10)

                    VStack(alignment: .leading, spacing: 0) {
                        Text(item.name)
                            .font(AppTypography.caption)
                            .lineLimit(1)
                        if let percent = item.percentLabel {
                            Text(percent)
                                .font(AppTypography.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
    }
}

extension CategoryBreakdownItem {
    /// Whole percent, or "<1%" for a slice too small to round to 1. Nil for a category at or
    /// below zero (refunds beat its spend): it has no share.
    var percentLabel: String? {
        guard totalMinor > 0 else { return nil }
        return percentage > 0 && percentage < 1 ? "<1%" : "\(Int(percentage.rounded()))%"
    }
}
