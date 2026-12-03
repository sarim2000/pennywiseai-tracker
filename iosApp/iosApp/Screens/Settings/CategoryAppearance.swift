import Foundation
import Shared
import SwiftUI

enum CategoryIconPreferences {
    static let storageKey = "categoryEmojiIcons"

    static func normalizedEmoji(_ input: String) -> String? {
        let emoji = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard emoji.count == 1, emoji.utf8.count <= 64 else { return nil }
        let scalars = emoji.unicodeScalars
        // Emoji keyboards can emit a flag, a keycap or a joined sequence. Keep one
        // grapheme and only the scalar types that make up those sequences.
        let hasEmojiBase = scalars.contains { $0.value > 127 && $0.properties.isEmoji }
        let isKeycap = scalars.last?.value == 0x20E3 && scalars.first?.properties.isEmoji == true
        guard hasEmojiBase || isKeycap,
              scalars.allSatisfy({ scalar in
                  scalar.properties.isEmoji || [0x200D, 0xFE0F, 0x20E3].contains(scalar.value) ||
                      (0xE0020...0xE007F).contains(scalar.value)
              }) else { return nil }
        return emoji
    }

    static func read(
        defaults: UserDefaults = .standard,
        profileId: String = PennyWiseSharedFacade.companion.shared.profileId
    ) -> [String: String] {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileId)
        return validated(defaults.dictionary(forKey: key) as? [String: String] ?? [:])
    }

    static func write(
        _ icons: [String: String],
        defaults: UserDefaults = .standard,
        profileId: String = PennyWiseSharedFacade.companion.shared.profileId
    ) {
        defaults.set(validated(icons), forKey: LocalProfilePreferences.key(storageKey, profileId: profileId))
    }

    private static func validated(_ icons: [String: String]) -> [String: String] {
        guard icons.count <= 2_000 else { return [:] }
        return Dictionary(uniqueKeysWithValues: icons.compactMap { name, icon in
            guard !name.isEmpty, name.utf8.count <= 1_024, let emoji = normalizedEmoji(icon) else { return nil }
            return (name, emoji)
        })
    }
}

@MainActor
final class CategoryIconStore: ObservableObject {
    static let shared = CategoryIconStore()
    @Published private(set) var icons = CategoryIconPreferences.read()

    func reload() {
        icons = CategoryIconPreferences.read()
    }

    func set(_ icon: String?, for name: String, replacingName previous: String? = nil) {
        var current = icons
        if let previous, previous != name { current.removeValue(forKey: previous) }
        current[name] = icon
        CategoryIconPreferences.write(current)
        reload()
    }
}

/// Icons are decorative alongside the existing category label. Built-in
/// SF Symbols retain their light/dark palette whenever there is no override.
struct CategoryGlyph: View {
    let category: String?
    let fallback: CategoryIconInfo
    @ObservedObject private var iconStore = CategoryIconStore.shared

    var body: some View {
        Group {
            if let category, let emoji = iconStore.icons[category] {
                Text(emoji)
            } else {
                Image(systemName: fallback.systemName)
                    .foregroundStyle(fallback.color)
            }
        }
        .accessibilityHidden(true)
    }
}

struct CategoryOptionLabel: View {
    let category: String
    var title: String? = nil

    var body: some View {
        Label {
            Text(title ?? category)
        } icon: {
            CategoryGlyph(category: category, fallback: AppColors.categoryIcon(for: category))
        }
    }
}

struct CategoryTree {
    let items: [SharedCategoryItem]
    let parents: [String: String]

    init(_ items: [SharedCategoryItem] = []) {
        self.items = items
        parents = CategoryHierarchy.shared.parents(categories: items)
    }

    /// Keep each parent next to its children while preserving their configured order.
    var ordered: [SharedCategoryItem] {
        let children = Dictionary(grouping: items.filter { parents[$0.name] != nil }) { parents[$0.name] ?? "" }
        return items.filter { parents[$0.name] == nil }.flatMap { [$0] + (children[$0.name] ?? []) }
    }

    func title(for name: String) -> String {
        parents[name].map { "\($0) › \(name)" } ?? name
    }

    func eligibleParents(for id: Int64?, isIncome: Bool) -> [SharedCategoryItem] {
        items.filter { $0.parentId == nil && $0.id != id && $0.isIncome == isIncome }
    }

    func hasChildren(_ id: Int64) -> Bool {
        items.contains { $0.parentId?.int64Value == id }
    }
}
