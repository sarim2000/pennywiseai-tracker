import Shared
import SwiftUI

extension SharedCategoryItem: @retroactive Identifiable {}

struct CategoriesScreen: View {
    let facade: PennyWiseSharedFacade
    @StateObject private var viewModel: CategoriesViewModel
    @State private var showAddCategory = false
    @State private var editingCategory: SharedCategoryItem?

    init(facade: PennyWiseSharedFacade) {
        self.facade = facade
        _viewModel = StateObject(wrappedValue: CategoriesViewModel(facade: facade))
    }

    private var systemCategories: [SharedCategoryItem] {
        viewModel.categories.filter { $0.isSystem }
    }

    private var customCategories: [SharedCategoryItem] {
        viewModel.categories.filter { !$0.isSystem }
    }
    private var tree: CategoryTree { CategoryTree(viewModel.categories) }

    var body: some View {
        List {
            if !systemCategories.isEmpty {
                Section {
                    ForEach(systemCategories) { category in
                        CategoryRow(category: category, parent: tree.parents[category.name])
                            .swipeActions(edge: .leading) {
                                Button { editingCategory = category } label: {
                                    Label("Change Icon", systemImage: "face.smiling")
                                }
                                .tint(.orange)
                            }
                    }
                } header: {
                    Text("System Categories")
                }
            }

            Section {
                if customCategories.isEmpty {
                    Text("No custom categories yet")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .center)
                        .listRowBackground(Color.clear)
                } else {
                    ForEach(customCategories) { category in
                        CategoryRow(category: category, parent: tree.parents[category.name])
                            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                                Button(role: .destructive) {
                                    _ = viewModel.deleteCategory(id: category.id)
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                            }
                            .swipeActions(edge: .leading) {
                                Button {
                                    editingCategory = category
                                } label: {
                                    Label("Edit", systemImage: "pencil")
                                }
                                .tint(.orange)
                            }
                    }
                    .onMove { offsets, target in
                        var ordered = customCategories
                        ordered.move(fromOffsets: offsets, toOffset: target)
                        viewModel.reorderCustomCategories(ordered)
                    }
                }
            } header: {
                Text("Custom Categories")
            }
        }
        .navigationTitle("Categories")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if customCategories.count > 1 { EditButton() }
                Button {
                    showAddCategory = true
                } label: {
                    Image(systemName: "plus")
                }
            }
        }
        .onAppear {
            viewModel.loadCategories()
        }
        .alert("Categories", isPresented: Binding(
            get: { viewModel.errorMessage != nil },
            set: { if !$0 { viewModel.errorMessage = nil } }
        )) {
            Button("OK") { viewModel.errorMessage = nil }
        } message: {
            Text(viewModel.errorMessage ?? "")
        }
        .sheet(isPresented: $showAddCategory) {
            NavigationStack {
                AddEditCategoryScreen(
                    facade: facade,
                    onSave: { viewModel.loadCategories() }
                )
            }
        }
        .sheet(item: $editingCategory) { category in
            NavigationStack {
                AddEditCategoryScreen(
                    facade: facade,
                    editingCategory: category,
                    onSave: { viewModel.loadCategories() }
                )
            }
        }
    }
}

// MARK: - Category Row

private struct CategoryRow: View {
    let category: SharedCategoryItem
    let parent: String?
    @ObservedObject private var iconStore = CategoryIconStore.shared

    var body: some View {
        HStack(spacing: AppSpacing.md) {
            Group {
                if let emoji = iconStore.icons[category.name] {
                    Text(emoji)
                } else {
                    Circle()
                        .fill(category.isSystem ? AppColors.categoryColor(for: category.name) : Color(hex: AppColors.parseHex(category.colorHex)))
                        .frame(width: 12, height: 12)
                }
            }
            .frame(width: 24)
            .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(category.name)
                    .font(AppTypography.body)
                if let parent {
                    Text("Subcategory of \(parent)")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            if category.isIncome {
                Text("Income")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.green)
                    .padding(.horizontal, AppSpacing.sm)
                    .padding(.vertical, AppSpacing.xs)
                    .background(Color.green.opacity(0.1), in: Capsule())
            }

            if category.isSystem {
                Text("System")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, AppSpacing.sm)
                    .padding(.vertical, AppSpacing.xs)
                    .background(Color.secondary.opacity(0.1), in: Capsule())
            }
        }
        .padding(.vertical, AppSpacing.xs)
    }
}
