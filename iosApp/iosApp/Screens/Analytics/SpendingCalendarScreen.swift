import Shared
import SwiftUI

/// A month of days with a marker on each day that has spending. The selected day's spend shows
/// below, one figure per currency, and opens that day's transactions.
struct SpendingCalendarScreen: View {
    @StateObject private var viewModel = SpendingCalendarViewModel()
    @ObservedObject private var themeManager = ThemeManager.shared
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var heatmapCurrency: String?
    private let calendar = Calendar.current

    private static let monthTitle: DateFormatter = {
        let formatter = DateFormatter()
        formatter.setLocalizedDateFormatFromTemplate("MMMMyyyy")
        return formatter
    }()

    private static let dayTitle: DateFormatter = {
        let formatter = DateFormatter()
        formatter.setLocalizedDateFormatFromTemplate("EEEEdMMMM")
        return formatter
    }()

    var body: some View {
        List {
            Section {
                // One row: no separator between the month and its days.
                VStack(spacing: AppSpacing.xs) {
                    monthHeader
                    grid
                }
            } footer: {
                if activeHeatmapCurrency != nil {
                    Text("Darker days had higher spending in the selected currency.")
                } else {
                    Text("A dot marks a day with spending.")
                }
            }

            if !amountsHidden, !viewModel.month.heatmapCurrencies.isEmpty {
                Picker("Heatmap", selection: Binding(get: { activeHeatmapCurrency }, set: { heatmapCurrency = $0 })) {
                    Text("Off").tag(nil as String?)
                    ForEach(viewModel.month.heatmapCurrencies, id: \.self) { currency in
                        Text(verbatim: currency).tag(Optional(currency))
                    }
                }
            }

            if let day = viewModel.selectedDay {
                selectedDaySection(day)
            } else {
                Section {
                    Text("Pick a day to see what you spent.")
                        .foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("Spending Calendar")
        .navigationBarTitleDisplayMode(.inline)
        // Also on the way back from the day's transactions, which may have changed.
        .onAppear { viewModel.load() }
        // And back from the background, where a Shortcut may have added some.
        .onChange(of: scenePhase) { phase in
            if phase == .active { viewModel.load() }
        }
    }

    // MARK: - Month

    private var monthHeader: some View {
        HStack {
            Button {
                viewModel.showMonth(offset: -1)
            } label: {
                Image(systemName: "chevron.left")
                    .frame(minWidth: 44, minHeight: 44)
            }
            .accessibilityLabel("Previous Month")

            Spacer()
            Text(Self.monthTitle.string(from: viewModel.month.period.start))
                .font(AppTypography.headline)
                .multilineTextAlignment(.center)
                .accessibilityAddTraits(.isHeader)
            Spacer()

            Button {
                viewModel.showMonth(offset: 1)
            } label: {
                Image(systemName: "chevron.right")
                    .frame(minWidth: 44, minHeight: 44)
            }
            .disabled(!viewModel.canShowNextMonth)
            .accessibilityLabel("Next Month")
        }
        // Each button taps on its own, not the whole row.
        .buttonStyle(.borderless)
    }

    private var columns: [GridItem] {
        Array(repeating: GridItem(.flexible(), spacing: 0), count: 7)
    }

    private var activeHeatmapCurrency: String? {
        guard !amountsHidden, let heatmapCurrency,
              viewModel.month.heatmapCurrencies.contains(heatmapCurrency) else { return nil }
        return heatmapCurrency
    }

    private var grid: some View {
        let heatmap = activeHeatmapCurrency.map { viewModel.month.heatmap(for: $0) } ?? [:]
        return LazyVGrid(columns: columns, spacing: AppSpacing.xs) {
            ForEach(Array(SpendingCalendarMonth.weekdaySymbols(calendar).enumerated()), id: \.offset) { _, symbol in
                Text(symbol)
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            ForEach(0 ..< viewModel.month.leadingBlanks, id: \.self) { _ in
                Color.clear.frame(height: 1)
                    .accessibilityHidden(true)
            }
            ForEach(viewModel.month.days) { day in
                dayCell(day, heat: heatmap[day.id])
            }
        }
        .padding(.vertical, AppSpacing.xs)
        // Seven columns fit two digits up to here; the figures below grow without limit.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    private func dayCell(_ day: SpendingCalendarDay, heat: Double?) -> some View {
        let isSelected = viewModel.selectedDayStart == day.id
        let isToday = calendar.isDateInToday(day.start)
        let background = heat.map { themeManager.accentColor.opacity(0.10 + $0 * 0.42) } ?? .clear
        return Button {
            viewModel.select(day)
        } label: {
            VStack(spacing: 3) {
                Text("\(day.dayOfMonth)")
                    .font(AppTypography.body.monospacedDigit())
                    .fontWeight(isToday || isSelected ? .semibold : .regular)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                    .foregroundStyle(isSelected ? themeManager.onAccentColor : (isToday ? themeManager.accentColor : Color.primary))
                    .frame(width: 36, height: 36)
                    .background(Circle().fill(isSelected ? themeManager.accentColor : background))
                Circle()
                    .fill(day.hasSpending ? AppColors.expense : Color.clear)
                    .frame(width: 6, height: 6)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Self.dayTitle.string(from: day.start) + (day.hasSpending ? String(localized: ", spending") : ""))
        .accessibilityAddTraits(isSelected ? [.isSelected] : [])
    }

    // MARK: - Selected day

    @ViewBuilder
    private func selectedDaySection(_ day: SpendingCalendarDay) -> some View {
        let spent = viewModel.month.totals(on: day).spent
        let count = viewModel.month.rowCount(on: day)
        Section {
            if spent.isEmpty {
                Text("No spending")
                    .foregroundStyle(.secondary)
            } else {
                // One line per currency, never added together.
                ForEach(spent, id: \.currency) { line in
                    // Stacked at accessibility sizes, so an amount is never cut short.
                    let layout = dynamicTypeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.xs))
                        : AnyLayout(HStackLayout())
                    layout {
                        Text(spent.count > 1 ? line.currency : String(localized: "Spent"))
                            .foregroundStyle(.secondary)
                        Spacer(minLength: 0)
                        MoneyText(minorUnits: line.amountMinor, currency: line.currency)
                            .font(AppTypography.amountMedium)
                    }
                    .accessibilityElement(children: .combine)
                }
            }

            if count > 0 {
                NavigationLink {
                    TransactionListView(facade: PennyWiseSharedFacade.companion.shared, day: day.start)
                } label: {
                    Text(count == 1 ? "See 1 Transaction" : "See \(count) Transactions")
                }
            }
        } header: {
            Text(Self.dayTitle.string(from: day.start))
        }
    }
}
