import Shared
import SwiftUI

struct AddEditCategoryScreen: View {
    let facade: PennyWiseSharedFacade
    var editingCategory: SharedCategoryItem?
    var onSave: (() -> Void)?

    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var selectedColorHex: UInt = 0x78909C
    @State private var isIncome = false
    @State private var emojiText = ""
    @State private var tree = CategoryTree()
    @State private var parentId: Int64?
    @State private var errorMessage: String?

    private var isEditing: Bool { editingCategory != nil }
    private var isSystemCategory: Bool { editingCategory?.isSystem == true }
    private var hasChildren: Bool { editingCategory.map { tree.hasChildren($0.id) } ?? false }
    private var eligibleParents: [SharedCategoryItem] { tree.eligibleParents(for: editingCategory?.id, isIncome: isIncome) }

    private var normalizedEmoji: String? { CategoryIconPreferences.normalizedEmoji(emojiText) }
    private var hasInvalidEmoji: Bool {
        !emojiText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && normalizedEmoji == nil
    }

    private var isValid: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !hasInvalidEmoji &&
            (parentId == nil || eligibleParents.contains { $0.id == parentId })
    }

    private static let emojiChoices = ["🍽️", "🛒", "🚗", "🛍️", "🏠", "💡", "🎬", "🩺", "📚", "✈️", "🎁", "💼"]

    private static let presetColors: [(name: String, hex: UInt)] = [
        ("Red", 0xE53935),
        ("Pink", 0xD81B60),
        ("Purple", 0x8E24AA),
        ("Deep Purple", 0x5E35B1),
        ("Indigo", 0x3949AB),
        ("Blue", 0x1E88E5),
        ("Teal", 0x00897B),
        ("Green", 0x43A047),
        ("Lime", 0x7CB342),
        ("Orange", 0xFB8C00),
        ("Deep Orange", 0xF4511E),
        ("Brown", 0x6D4C41),
        ("Blue Grey", 0x546E7A),
        ("Grey", 0x78909C),
    ]

    var body: some View {
        Form {
            Section("Name") {
                if isSystemCategory {
                    Text(name)
                } else {
                    TextField("Category name", text: $name)
                }
            }

            if !isSystemCategory {
                Section("Type") {
                    Toggle("Income category", isOn: $isIncome)
                        .disabled(hasChildren)
                }

                if !hasChildren {
                    Section {
                        Picker("Parent category", selection: $parentId) {
                            Text("None").tag(Int64?.none)
                            ForEach(eligibleParents) { parent in
                                Text(parent.name).tag(Optional(parent.id))
                            }
                        }
                    } footer: {
                        Text("A subcategory uses the same type as its parent.")
                    }
                }

                Section("Color") {
                    colorPicker
                }
            }

            Section("Icon") {
                emojiPicker
                TextField("Enter an emoji", text: $emojiText)
                    .autocorrectionDisabled()
                if hasInvalidEmoji {
                    Text("Enter one emoji or leave the field empty to use the default icon.")
                        .font(AppTypography.caption)
                        .foregroundStyle(.red)
                }
                if !emojiText.isEmpty {
                    Button("Use Default Icon") { emojiText = "" }
                }
            }

            if let error = errorMessage {
                Section {
                    Text(error)
                        .foregroundStyle(.red)
                        .font(AppTypography.caption)
                }
            }
        }
        .navigationTitle(isSystemCategory ? "Category Icon" : isEditing ? "Edit Category" : "New Category")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { save() }
                    .bold()
                    .disabled(!isValid)
            }
        }
        .onAppear {
            tree = CategoryTree(facade.getAllCategories())
            if let category = editingCategory {
                name = category.name
                isIncome = category.isIncome
                parentId = category.parentId?.int64Value
                selectedColorHex = parseHex(category.colorHex)
                emojiText = CategoryIconStore.shared.icons[category.name] ?? ""
            }
        }
        .onChange(of: isIncome) { _ in
            if !eligibleParents.contains(where: { $0.id == parentId }) { parentId = nil }
        }
    }

    private var emojiPicker: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: AppSpacing.xs)], spacing: AppSpacing.xs) {
            ForEach(Self.emojiChoices, id: \.self) { emoji in
                let selected = normalizedEmoji == emoji
                Button {
                    emojiText = emoji
                } label: {
                    Text(emoji)
                        .font(.title3)
                        .frame(minWidth: 44, minHeight: 44)
                        .background(selected ? Color.accentColor.opacity(0.16) : Color.clear, in: RoundedRectangle(cornerRadius: AppCornerRadius.medium))
                        .overlay {
                            if selected {
                                RoundedRectangle(cornerRadius: AppCornerRadius.medium)
                                    .strokeBorder(Color.accentColor, lineWidth: 2)
                            }
                        }
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
    }

    // MARK: - Color Picker

    private var colorPicker: some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: AppSpacing.md), count: 7), spacing: AppSpacing.md) {
            ForEach(Self.presetColors, id: \.hex) { preset in
                ZStack {
                    Circle()
                        .fill(Color(hex: preset.hex))
                        .frame(width: 36, height: 36)

                    if selectedColorHex == preset.hex {
                        Circle()
                            .strokeBorder(.white, lineWidth: 2)
                            .frame(width: 36, height: 36)
                        Image(systemName: "checkmark")
                            .font(.caption.bold())
                            .foregroundStyle(.white)
                    }
                }
                .onTapGesture {
                    selectedColorHex = preset.hex
                }
            }
        }
        .padding(.vertical, AppSpacing.sm)
    }

    // MARK: - Actions

    private func save() {
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isValid else { return }

        let colorString = String(format: "#%06X", selectedColorHex)
        let viewModel = CategoriesViewModel(facade: facade)

        if let category = editingCategory {
            let success = viewModel.updateCategory(
                category,
                name: trimmedName,
                colorHex: colorString,
                isIncome: isIncome,
                icon: normalizedEmoji,
                parentId: parentId
            )
            if !success {
                errorMessage = viewModel.errorMessage ?? String(localized: "Failed to update category")
                return
            }
        } else {
            let success = viewModel.createCategory(
                name: trimmedName,
                colorHex: colorString,
                isIncome: isIncome,
                icon: normalizedEmoji,
                parentId: parentId
            )
            if !success {
                errorMessage = viewModel.errorMessage ?? String(localized: "Couldn’t create the category. Check whether the name is already in use.")
                return
            }
        }

        onSave?()
        dismiss()
    }

    private func parseHex(_ value: String) -> UInt {
        let hex = value
            .replacingOccurrences(of: "#", with: "")
            .replacingOccurrences(of: "0x", with: "")
            .replacingOccurrences(of: "0X", with: "")
        let trimmed = hex.count > 6 ? String(hex.suffix(6)) : hex
        return UInt(trimmed, radix: 16) ?? 0x78909C
    }
}
