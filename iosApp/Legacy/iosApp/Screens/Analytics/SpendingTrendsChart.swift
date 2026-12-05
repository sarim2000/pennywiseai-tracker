import SwiftUI
import Shared
import Charts

struct SpendingTrendsChart: View {
    let data: [DailySpendingItem]
    /// .day, .weekOfYear or .month: one bar per bucket.
    var bucket: Calendar.Component = .day
    let onOpenTransactions: (Date, String) -> Void
    @State private var selectedDate: Date?
    @Environment(\.isAmoledActive) private var isAmoled

    /// The bars are in the display currency's minor units (× 1000 for JOD, × 100 for most).
    private var unitFactor: Double {
        Double(MinorUnits.shared.factor(currency: CurrencyManager.shared.displayCurrency))
    }

    /// The tallest bar either way: a day of refunds is a bar below zero.
    private var maxAmount: UInt64 {
        data.map { $0.totalMinor.magnitude }.max() ?? 0
    }

    private var selection: DailySpendingItem? { data.first { $0.date == selectedDate } }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text("Spending Trends")
                .font(AppTypography.headline)

            if data.isEmpty || maxAmount == 0 {
                emptyState
            } else {
                chartView
                if let selection { selectedPeriod(selection) }
            }
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }

    private var chartView: some View {
        Chart(data) { item in
            BarMark(
                x: .value("Date", item.date, unit: bucket),
                y: .value("Amount", Double(item.totalMinor) / unitFactor)
            )
            .foregroundStyle(Color.accentColor.gradient)
            .opacity(selection == nil || selection?.date == item.date ? 1 : 0.38)
            .cornerRadius(2)
        }
        .chartOverlay { proxy in
            GeometryReader { geometry in
                Rectangle()
                    .fill(.clear)
                    .contentShape(Rectangle())
                    .gesture(SpatialTapGesture().onEnded { value in
                        selectBar(at: value.location, proxy: proxy, geometry: geometry, toggle: true)
                    })
                    .simultaneousGesture(DragGesture(minimumDistance: AppSpacing.sm).onChanged { value in
                        if abs(value.translation.width) > abs(value.translation.height) {
                            selectBar(at: value.location, proxy: proxy, geometry: geometry, toggle: false)
                        }
                    })
                    .accessibilityHidden(true)
            }
        }
        .chartXAxis {
            AxisMarks(values: .stride(by: bucket, count: axisStride)) { _ in
                AxisGridLine()
                AxisValueLabel(format: axisDateFormat, centered: true)
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading) { value in
                AxisGridLine()
                AxisValueLabel {
                    if let doubleValue = value.as(Double.self) {
                        Text(formatCompact(doubleValue))
                            .font(.caption2)
                    }
                }
            }
        }
        .frame(height: 200)
        .accessibilityAdjustableAction { direction in
            guard !data.isEmpty else { return }
            let current = data.firstIndex { $0.date == selectedDate }
            switch direction {
            case .increment: selectedDate = data[min((current ?? -1) + 1, data.count - 1)].date
            case .decrement: selectedDate = data[max((current ?? data.count) - 1, 0)].date
            @unknown default: break
            }
        }
    }

    private func selectBar(at point: CGPoint, proxy: ChartProxy, geometry: GeometryProxy, toggle: Bool) {
        let plot: CGRect
        if #available(iOS 17, *) {
            guard let anchor = proxy.plotFrame else { return }
            plot = geometry[anchor]
        } else {
            plot = geometry[proxy.plotAreaFrame]
        }
        guard plot.contains(point), let date: Date = proxy.value(atX: point.x - plot.minX),
              let interval = Calendar.current.dateInterval(of: bucket, for: date),
              data.contains(where: { $0.date == interval.start }) else { return }
        selectedDate = toggle && selectedDate == interval.start ? nil : interval.start
    }

    private func selectedPeriod(_ item: DailySpendingItem) -> some View {
        let date = item.date.formatted(.dateTime.month(.abbreviated).day().year())
        let title: String
        switch bucket {
        case .month: title = item.date.formatted(.dateTime.month(.wide).year())
        case .weekOfYear: title = String(localized: "Week of \(date)")
        default: title = date
        }
        return VStack(alignment: .leading, spacing: AppSpacing.sm) {
            HStack {
                Text(title).font(AppTypography.caption)
                Spacer()
                MoneyText(minorUnits: item.totalMinor, currency: CurrencyManager.shared.displayCurrency)
                    .font(AppTypography.amountSmall)
            }
            if item.hasTransactions {
                Button("View Transactions") { onOpenTransactions(item.date, title) }
                    .font(AppTypography.caption.weight(.semibold))
            }
        }
    }

    private var emptyState: some View {
        Text("No spending data for this period")
            .font(AppTypography.caption)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, minHeight: 120)
            .multilineTextAlignment(.center)
    }

    /// Aim for at most ~7 labels whatever the bucket.
    private var axisStride: Int {
        max(1, Int((Double(data.count) / 7).rounded(.up)))
    }

    private var axisDateFormat: Date.FormatStyle {
        switch bucket {
        case .day: return .dateTime.day()
        case .month: return data.count > 12 ? .dateTime.month(.abbreviated).year(.twoDigits) : .dateTime.month(.abbreviated)
        default: return .dateTime.month(.abbreviated).day()
        }
    }

    /// One unit for the whole axis, picked from the tallest bar, with up to one
    /// decimal: the 1.5L gridline reads "1.5L" (not a rounded "2L") and the
    /// 0.5L one reads "0.5L" (not "50K") next to it.
    private func formatCompact(_ value: Double) -> String {
        let top = Double(maxAmount) / unitFactor
        let units: [(size: Double, suffix: String)] = CurrencyManager.shared.displayCurrency == "INR"
            ? [(1e7, "Cr"), (1e5, "L"), (1e3, "K")]
            : [(1e9, "B"), (1e6, "M"), (1e3, "K")]
        guard let unit = units.first(where: { top >= $0.size }) else {
            return value.formatted(.number.precision(.fractionLength(0)))
        }
        return (value / unit.size).formatted(.number.precision(.fractionLength(0...1))) + unit.suffix
    }
}
