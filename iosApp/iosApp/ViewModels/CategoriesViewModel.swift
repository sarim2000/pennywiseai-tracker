import Foundation
import Shared

@MainActor
class CategoriesViewModel: ObservableObject {
    let facade: PennyWiseSharedFacade

    @Published var categories: [SharedCategoryItem] = []
    @Published var errorMessage: String?

    init(facade: PennyWiseSharedFacade) {
        self.facade = facade
    }

    func loadCategories() {
        categories = facade.getAllCategories()
        AppColors.reloadCategoryColors()
    }

    func createCategory(name: String, colorHex: String, isIncome: Bool, icon: String?, parentId: Int64?) -> Bool {
        let success = facade.createCategoryWithParent(
            name: name, colorHex: colorHex, isIncome: isIncome, parentId: parentId.map { KotlinLong(value: $0) }
        )
        if success {
            CategoryIconStore.shared.set(icon, for: name)
            loadCategories()
        } else {
            errorMessage = String(localized: "Couldn’t create the category. Check whether the name is already in use.")
        }
        return success
    }

    func updateCategory(
        _ category: SharedCategoryItem, name: String, colorHex: String, isIncome: Bool, icon: String?, parentId: Int64?
    ) -> Bool {
        let success = category.isSystem || facade.updateCategoryWithParent(
            id: category.id, name: name, colorHex: colorHex, isIncome: isIncome, parentId: parentId.map { KotlinLong(value: $0) }
        )
        if success {
            CategoryIconStore.shared.set(icon, for: category.isSystem ? category.name : name, replacingName: category.name)
            loadCategories()
        } else {
            errorMessage = String(localized: "Failed to update category")
        }
        return success
    }

    func deleteCategory(id: Int64) -> Bool {
        let category = categories.first { $0.id == id }
        let success = facade.deleteCategory(id: id)
        if success {
            if let category { CategoryIconStore.shared.set(nil, for: category.name) }
            loadCategories()
        } else {
            errorMessage = String(localized: "Cannot delete system category")
        }
        return success
    }

    func reorderCustomCategories(_ categories: [SharedCategoryItem]) {
        let ids = categories.map { KotlinLong(value: $0.id) }
        if !facade.reorderCustomCategories(ids: ids) {
            errorMessage = String(localized: "The categories changed. Try reordering them again.")
        }
        loadCategories()
    }
}
