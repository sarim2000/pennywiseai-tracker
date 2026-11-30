import SwiftUI

struct CategoryBreakdownList: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    let categories: [CategoryBreakdownItem]
    /// Drill-through to the category's transactions (Android parity).
    var onSelect: ((CategoryBreakdownItem) -> Void)? = nil
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text("Categories")
                .font(AppTypography.headline)

            if categories.isEmpty {
                Text("No categories to show")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, minHeight: 60)
            } else {
                ForEach(categories) { item in
                    categoryRow(item)
                }
            }
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }

    private func categoryRow(_ item: CategoryBreakdownItem) -> some View {
        Button {
            onSelect?(item)
        } label: {
            categoryRowContent(item)
        }
        .buttonStyle(.plain)
    }

    private func categoryRowContent(_ item: CategoryBreakdownItem) -> some View {
        HStack(spacing: AppSpacing.sm) {
            Circle()
                .fill(item.color)
                .frame(width: 12, height: 12)

            VStack(alignment: .leading, spacing: 2) {
                Text(item.name)
                    .font(AppTypography.body)
                    .lineLimit(1)
                Text("^[\(item.count) transaction](inflect: true)")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            VStack(alignment: .trailing, spacing: 2) {
                MoneyText(minorUnits: item.totalMinor, currency: CurrencyManager.shared.displayCurrency)
                    .font(AppTypography.amountSmall)
                if let percent = item.percentLabel {
                    Text(percent)
                        .font(AppTypography.caption2)
                        .foregroundStyle(.secondary)
                        .hiddenWhileAmountsHidden()
                }
            }

            if onSelect != nil {
                Image(systemName: "chevron.right")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
        }
        .padding(.vertical, AppSpacing.xs)
        .contentShape(Rectangle())
    }
}
