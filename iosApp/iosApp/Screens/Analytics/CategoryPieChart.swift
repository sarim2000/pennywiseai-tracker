import SwiftUI

struct CategoryPieChart: View {
    let categories: [CategoryBreakdownItem]
    let onOpenTransactions: (Set<String>, String) -> Void
    @State private var selectedNames: [String]?
    @Environment(\.isAmoledActive) private var isAmoled
    @Environment(\.dynamicTypeSize) private var textSize

    struct Slice: Identifiable {
        let names: [String]
        let title: String
        let amount: Decimal
        let color: Color
        var id: [String] { names }
    }

    private struct Sector: Identifiable {
        let slice: Slice
        let start: Double
        let end: Double
        var id: [String] { slice.id }
    }

    /// Refund-heavy categories keep their signed breakdown rows but have no donut area.
    static func slices(for categories: [CategoryBreakdownItem]) -> [Slice] {
        let visible = categories.filter { $0.totalMinor > 0 }
        var slices = visible.prefix(7).map {
            Slice(names: [$0.name], title: $0.name, amount: Decimal($0.totalMinor), color: $0.color)
        }
        let remaining = visible.dropFirst(7)
        if !remaining.isEmpty {
            slices.append(Slice(
                names: remaining.map(\.name),
                title: String(localized: "More Categories"),
                amount: remaining.reduce(Decimal.zero) { $0 + Decimal($1.totalMinor) },
                color: .gray
            ))
        }
        return slices
    }

    private var slices: [Slice] { Self.slices(for: categories) }
    private var selection: Slice? { slices.first { $0.id == selectedNames } }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text("Category Breakdown")
                .font(AppTypography.headline)

            if slices.isEmpty {
                emptyState
            } else {
                let layout = textSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.md))
                    : AnyLayout(HStackLayout(alignment: .top, spacing: AppSpacing.md))
                layout {
                    pieChart
                        .frame(width: 160, height: 160)

                    legend
                }
                if let selection {
                    selectionFooter(selection)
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
        GeometryReader { geometry in
            let center = CGPoint(x: geometry.size.width / 2, y: geometry.size.height / 2)
            let radius = min(geometry.size.width, geometry.size.height) / 2 - AppSpacing.xs
            let hole = radius * 0.55
            Canvas { context, _ in
                for sector in sectors {
                    let slice = sector.slice
                    let startAngle = Angle.degrees(sector.start - 90)
                    let endAngle = Angle.degrees(sector.end - 90)
                    var path = Path()
                    path.addArc(center: center, radius: radius, startAngle: startAngle, endAngle: endAngle, clockwise: false)
                    path.addArc(center: center, radius: hole, startAngle: endAngle, endAngle: startAngle, clockwise: true)
                    path.closeSubpath()
                    let opacity = selection == nil || selection?.id == slice.id ? 1.0 : 0.38
                    context.fill(path, with: .color(slice.color.opacity(opacity)))
                }
            }
            .contentShape(Rectangle())
            .gesture(SpatialTapGesture().onEnded { value in
                let dx = value.location.x - center.x
                let dy = value.location.y - center.y
                let distance = hypot(dx, dy)
                guard distance >= hole && distance <= radius else { return }
                let angle = (Double(atan2(dy, dx)) * 180 / .pi + 450).truncatingRemainder(dividingBy: 360)
                if let sector = sectors.first(where: { angle >= $0.start && angle < $0.end }) {
                    toggle(sector.slice)
                }
            })
            .accessibilityHidden(true)
        }
    }

    private var sectors: [Sector] {
        let total = slices.reduce(Decimal.zero) { $0 + $1.amount }
        guard total > .zero else { return [] }
        let whole = NSDecimalNumber(decimal: total).doubleValue
        var start = 0.0
        return slices.map { slice in
            let end = start + NSDecimalNumber(decimal: slice.amount).doubleValue / whole * 360
            defer { start = end }
            return Sector(slice: slice, start: start, end: end)
        }
    }

    private var legend: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            ForEach(sectors) { sector in
                Button {
                    toggle(sector.slice)
                } label: {
                    HStack(spacing: AppSpacing.sm) {
                        Circle()
                            .fill(sector.slice.color)
                            .frame(width: 10, height: 10)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(sector.slice.title)
                                .font(AppTypography.caption)
                            let share = (sector.end - sector.start) / 360
                            Text(share < 0.01 ? "<1%" : share.formatted(.percent.precision(.fractionLength(0))))
                                .font(AppTypography.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 30, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selectedNames == sector.slice.id ? .isSelected : [])
            }
        }
    }

    private func toggle(_ slice: Slice) {
        selectedNames = selectedNames == slice.id ? nil : slice.id
    }

    private func selectionFooter(_ slice: Slice) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            HStack {
                Text(slice.title).font(AppTypography.caption.weight(.semibold))
                Spacer()
                if slice.amount <= Decimal(Int64.max) {
                    MoneyText(minorUnits: NSDecimalNumber(decimal: slice.amount).int64Value,
                              currency: CurrencyManager.shared.displayCurrency)
                        .font(AppTypography.amountSmall)
                } else {
                    Text("Total unavailable").font(AppTypography.caption)
                }
            }
            Button("View Transactions") { onOpenTransactions(Set(slice.names), slice.title) }
                .font(AppTypography.caption.weight(.semibold))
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
