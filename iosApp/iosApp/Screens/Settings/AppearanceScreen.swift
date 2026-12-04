import SwiftUI

struct AppearanceScreen: View {
    @ObservedObject private var themeManager = ThemeManager.shared
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        List {
            Section {
                themeModePicker
            } header: {
                Text("Theme Mode")
            } footer: {
                Text("System follows your device settings.")
            }

            Section("Accent Color") {
                accentColorPicker
            }

            Section {
                NavigationLink("Home Sections") { HomeSectionsScreen() }
            }

            if themeManager.themeMode != "light" {
                Section {
                    Toggle(isOn: $themeManager.isAmoledDark) {
                        Label {
                            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                                Text("AMOLED Dark")
                                    .font(AppTypography.body)
                                Text("Pure black background for OLED displays")
                                    .font(AppTypography.caption)
                                    .foregroundStyle(.secondary)
                            }
                        } icon: {
                            Image(systemName: "moon.circle.fill")
                                .foregroundStyle(.indigo)
                        }
                    }
                }
            }
        }
        .scrollContentBackground(isAmoled ? .hidden : .visible)
        .background(isAmoled ? AppColors.amoledBackground : Color.clear)
        .navigationTitle("Appearance")
        .navigationBarTitleDisplayMode(.inline)
    }

    // MARK: - Theme Mode Picker

    private var themeModePicker: some View {
        Picker("Theme", selection: $themeManager.themeMode) {
            Label("System", systemImage: "gear")
                .tag("system")
            Label("Light", systemImage: "sun.max.fill")
                .tag("light")
            Label("Dark", systemImage: "moon.fill")
                .tag("dark")
        }
        .pickerStyle(.segmented)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: AppSpacing.sm, leading: 0, bottom: AppSpacing.sm, trailing: 0))
    }

    // MARK: - Accent Color Picker

    private var accentColorPicker: some View {
        // A wrapping grid: a horizontal strip cut the last swatch in half on SE.
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 56), spacing: AppSpacing.sm)], spacing: AppSpacing.sm) {
            ForEach(AccentColorOption.all) { option in
                accentColorCircle(option)
            }
        }
        .padding(.vertical, AppSpacing.sm)
        .listRowInsets(EdgeInsets(top: 0, leading: AppSpacing.md, bottom: 0, trailing: AppSpacing.md))
    }

    private func accentColorCircle(_ option: AccentColorOption) -> some View {
        Button {
            themeManager.accentColorKey = option.key
        } label: {
            VStack(spacing: AppSpacing.xs) {
                ZStack {
                    Circle()
                        .fill(option.color)
                        .frame(width: 44, height: 44)

                    if themeManager.accentColorKey == option.key {
                        Image(systemName: "checkmark")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(.white)
                    }

                    if themeManager.accentColorKey == option.key {
                        Circle()
                            .strokeBorder(option.color, lineWidth: 3)
                            .frame(width: 52, height: 52)
                    }
                }
                .frame(width: 52, height: 52)

                Text(option.name)
                    .font(AppTypography.caption2)
                    .foregroundStyle(themeManager.accentColorKey == option.key ? .primary : .secondary)
            }
        }
        .buttonStyle(.plain)
    }
}

enum HomeSectionOrder: String, CaseIterable, Identifiable {
    case spending, safeToSpend, budgets, accounts, subscriptions, upcomingBills, goals, transactions

    static let storageKey = "homeSectionOrder"
    var id: String { rawValue }

    var title: LocalizedStringKey {
        switch self {
        case .spending: return "Spending Summary"
        case .safeToSpend: return "Safe to Spend"
        case .budgets: return "Budgets"
        case .accounts: return "Accounts"
        case .subscriptions: return "Subscriptions"
        case .upcomingBills: return "Upcoming Bills"
        case .goals: return "Savings Goals"
        case .transactions: return "Recent Transactions"
        }
    }

    static func sections(from saved: String) -> [Self] {
        var seen = Set<Self>()
        let custom = saved.split(separator: ",").compactMap { Self(rawValue: String($0)) }
        return (custom + allCases).filter { seen.insert($0).inserted }
    }
}

private struct HomeSectionsScreen: View {
    @AppStorage(HomeSectionOrder.storageKey) private var sectionOrder = ""

    var body: some View {
        List {
            Section {
                ForEach(HomeSectionOrder.sections(from: sectionOrder)) { section in
                    Text(section.title)
                }
                .onMove { source, destination in
                    var order = HomeSectionOrder.sections(from: sectionOrder)
                    order.move(fromOffsets: source, toOffset: destination)
                    sectionOrder = order.map(\.rawValue).joined(separator: ",")
                }
            } footer: {
                Text("Empty sections appear once they have data.")
            }
            if !sectionOrder.isEmpty {
                Button("Reset section order") { sectionOrder = "" }
            }
        }
        .navigationTitle("Home Sections")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { EditButton() }
    }
}

struct AppearanceScreen_Previews: PreviewProvider {
    static var previews: some View {
        NavigationView {
            AppearanceScreen()
        }
    }
}
